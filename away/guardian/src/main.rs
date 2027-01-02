// SPDX-FileCopyrightText: 2027 Lebi
// SPDX-License-Identifier: GPL-2.0-only OR GPL-3.0-only OR LicenseRef-KDE-Accepted-GPL
mod door;
mod journal;
mod nm;
mod plan;

use door::{Change, Door};
use journal::Journal;
use nm::Nm;
use plan::{Action, Event, Plan, Reason, Wifi};
use serde::Deserialize;
use std::{future::pending, io, process::ExitCode, time::Duration};
use tokio::{
    signal::unix::{signal, SignalKind},
    sync::mpsc,
    task::JoinSet,
    time::{sleep_until, timeout, Instant},
};

const CONFIG: &str = "/etc/remote-it-up/guardian.json";
const GRACE: Duration = Duration::from_secs(120);

#[derive(Deserialize)]
struct Config {
    uid: u32,
    network: String,
}

#[derive(Default)]
struct Carrier {
    owner: Option<u64>,
    expires: Option<Instant>,
}

impl Carrier {
    fn active(&self) -> bool {
        self.owner.is_some() || self.expires.is_some()
    }

    fn change(&mut self, change: Change) -> Option<bool> {
        let was_active = self.active();
        match change {
            Change::Away { peer, on: true } => {
                self.owner = Some(peer);
                self.expires = None;
            }
            Change::Away { on: false, .. } => *self = Self::default(),
            Change::Closed(peer, closed_at) if self.owner == Some(peer) => {
                self.owner = None;
                self.expires = Some(closed_at + GRACE);
            }
            _ => {}
        }
        (was_active != self.active()).then(|| self.active())
    }
}

async fn wait(until: Option<Instant>) {
    match until {
        Some(until) => sleep_until(until).await,
        None => pending().await,
    }
}

async fn refresh(nm: &mut Nm, uuid: &str, reason: Reason) -> Vec<Event> {
    let mut updated = nm.clone();
    match timeout(Duration::from_secs(4), updated.snapshot(uuid, reason)).await {
        Ok(Ok(events)) => {
            *nm = updated;
            events
        }
        _ if reason == Reason::Rejected => vec![Event::Wifi(Wifi::Gone { reason })],
        _ => Vec::new(),
    }
}

async fn run(config: Config) -> Result<(), Box<dyn std::error::Error>> {
    let journal = Journal::open()?;
    let (mut nm, mut signals, mut owners) = Nm::open().await?;
    let (send, mut receive) = mpsc::channel(64);
    let door = Door::bind()?.run(config.uid, send, journal.clone());
    tokio::pin!(door);
    let mut stop = signal(SignalKind::terminate())?;
    let mut interrupt = signal(SignalKind::interrupt())?;
    let start = Instant::now();
    let mut carrier = Carrier::default();
    let mut plan = Plan::new();
    let mut checks = JoinSet::new();
    let mut recovery = JoinSet::new();

    let result = loop {
        let wake = if recovery.is_empty() { plan.next_wake().map(|wake| start + wake) } else { None };
        let mut events = Vec::new();
        let mut actions = Vec::new();
        tokio::select! {
            result = &mut door => break result.map_err(Into::into),
            _ = stop.recv() => break Ok(()),
            _ = interrupt.recv() => break Ok(()),
            Some(change) = receive.recv() => {
                match carrier.change(change) {
                    Some(true) => {
                        events = refresh(&mut nm, &config.network, Reason::Other).await;
                        events.push(Event::AwayOn { network: config.network.clone() });
                    }
                    Some(false) => events.push(Event::AwayOff),
                    None => {
                        if let Change::Relay(relay) = change {
                            if carrier.active() {
                                events.push(Event::Relay(relay));
                            }
                        }
                    }
                }
            }
            _ = wait(carrier.expires) => {
                carrier = Carrier::default();
                events.push(Event::AwayOff);
            }
            message = nm::signal(&mut owners) => {
                let message = match message {
                    Ok(message) => message,
                    Err(err) => break Err(err.into()),
                };
                if nm.owner_changed(&message) && carrier.active() {
                    events = refresh(&mut nm, &config.network, Reason::Other).await;
                }
            }
            message = nm::signal(&mut signals) => {
                let message = match message {
                    Ok(message) => message,
                    Err(err) => break Err(err.into()),
                };
                if carrier.active() && nm.is_from_nm(&message) {
                    if nm.profile_updated(&message) {
                        plan.profile_updated(start.elapsed());
                    }
                    if let Some(reason) = nm.observe(&message) {
                        events = refresh(&mut nm, &config.network, reason).await;
                    }
                }
            }
            Some(result) = checks.join_next(), if !checks.is_empty() => {
                if matches!(result, Ok(Err(_))) && carrier.active() {
                    journal.note("N1", "NetworkManager could not check the internet.");
                }
            }
            Some(result) = recovery.join_next(), if !recovery.is_empty() => {
                if let Ok(Err(code)) = result {
                    journal.note(code, "Network recovery could not complete its last step.");
                }
            }
            _ = wait(wake) => {
                if carrier.expires.is_none_or(|expires| Instant::now() < expires) {
                    actions = plan.on_time(start.elapsed());
                }
            }
        }
        if !carrier.active() {
            checks.abort_all();
        }
        for event in events {
            actions.extend(plan.on(start.elapsed(), event));
        }
        for action in actions {
            match action {
                Action::Note(code, text) => journal.note(code, text),
                Action::CheckInternet if checks.is_empty() => {
                    journal.note("N1", "Asking NetworkManager to check the internet.");
                    let nm = nm.clone();
                    checks.spawn(async move { nm.check_internet().await });
                }
                Action::CheckInternet => {}
                action => {
                    let nm = nm.clone();
                    let network = config.network.clone();
                    let code = if action == Action::Connect { "N2" } else { "L8" };
                    recovery.spawn(async move { nm.recovery(action, &network).await.map_err(|_| code) });
                }
            }
        }
    };

    // Finish re-enabling the radio or reloading a module before stopping.
    while recovery.join_next().await.is_some() {}
    result
}

#[tokio::main(flavor = "current_thread")]
async fn main() -> ExitCode {
    let config = match std::fs::read(CONFIG) {
        Ok(data) => serde_json::from_slice::<Config>(&data).map_err(io::Error::from),
        Err(err) if err.kind() == io::ErrorKind::NotFound => {
            eprintln!("guardian: missing {CONFIG}, so Wi-Fi recovery is off");
            return ExitCode::SUCCESS;
        }
        Err(err) => Err(err),
    };
    let Ok(config) = config else {
        eprintln!("guardian: cannot read a valid {CONFIG}");
        return ExitCode::FAILURE;
    };
    match run(config).await {
        Ok(()) => ExitCode::SUCCESS,
        Err(_) => {
            eprintln!("guardian: cannot start or keep running the socket and system bus connection");
            ExitCode::FAILURE
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn only_the_current_away_owner_starts_grace() {
        let now = Instant::now();
        let mut carrier = Carrier::default();
        assert_eq!(carrier.change(Change::Away { peer: 1, on: true }), Some(true));
        assert_eq!(carrier.change(Change::Away { peer: 2, on: true }), None);
        assert_eq!(carrier.change(Change::Closed(1, now)), None);
        assert_eq!(carrier.expires, None);
        assert_eq!(carrier.change(Change::Closed(2, now)), None);
        assert_eq!(carrier.expires, Some(now + Duration::from_secs(120)));
        assert!(carrier.active());
        assert_eq!(carrier.change(Change::Away { peer: 3, on: true }), None);
        assert_eq!(carrier.expires, None);
        assert_eq!(carrier.change(Change::Away { peer: 3, on: false }), Some(false));
        assert!(!carrier.active());
    }
}
