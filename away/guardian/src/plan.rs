// SPDX-FileCopyrightText: 2027 Lebi
// SPDX-License-Identifier: GPL-2.0-only OR GPL-3.0-only OR LicenseRef-KDE-Accepted-GPL
use serde::Deserialize;
use std::time::Duration;

const RETRIES: [u64; 4] = [5, 10, 20, 40];
const MINUTE: Duration = Duration::from_secs(60);
const HOUR: Duration = Duration::from_secs(3600);

#[derive(Clone, Copy, Debug, Deserialize, PartialEq, Eq)]
#[serde(rename_all = "lowercase")]
pub enum Relay {
    Answers,
    Silent,
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum Internet {
    Full,
    Limited,
    Portal,
    None,
    Unknown,
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum Reason {
    Rejected,
    Other,
}

#[derive(Clone, Debug, PartialEq, Eq)]
pub enum Wifi {
    Joined { uuid: String },
    Gone { reason: Reason },
}

pub enum Event {
    AwayOn { network: String },
    AwayOff,
    Relay(Relay),
    Internet(Internet),
    Wifi(Wifi),
    Visible(bool),
}

#[derive(Debug, PartialEq, Eq)]
pub enum Action {
    CheckInternet,
    Connect,
    WifiOffOn,
    RestartNetworkManager,
    ReloadDriver,
    Note(&'static str, &'static str),
}

struct Outage {
    since: Duration,
    connect: Duration,
    last_attempt: Duration,
    tries: usize,
    rejected: bool,
    toggled: bool,
    reload: Option<Duration>,
}

impl Outage {
    fn retry_delay(&self, visible: Option<bool>) -> Duration {
        if self.rejected && self.tries >= 3 {
            return 6 * HOUR;
        }
        if visible == Some(false) {
            return MINUTE;
        }
        Duration::from_secs(RETRIES.get(self.tries).copied().unwrap_or(60))
    }
}

pub struct Plan {
    network: Option<String>,
    wifi: Option<Wifi>,
    internet: Internet,
    relay: Option<Relay>,
    visible: Option<bool>,
    outage: Option<Outage>,
    last_restart: Option<Duration>,
}

impl Plan {
    pub fn new() -> Self {
        Self {
            network: None,
            wifi: None,
            internet: Internet::Unknown,
            relay: None,
            visible: None,
            outage: None,
            last_restart: None,
        }
    }

    pub fn on(&mut self, now: Duration, event: Event) -> Vec<Action> {
        let mut actions = Vec::new();
        let was_portal = self.online_portal();
        let was_relay_only = self.relay_only();
        let check_internet = match event {
            Event::AwayOff => {
                let last_restart = self.last_restart;
                *self = Self::new();
                self.last_restart = last_restart;
                return actions;
            }
            Event::AwayOn { network } if self.network.as_ref() != Some(&network) => {
                self.network = Some(network);
                self.outage = None;
                true
            }
            Event::Relay(relay) => self.relay.replace(relay) != Some(relay) && relay == Relay::Silent,
            Event::Internet(internet) => {
                self.internet = internet;
                false
            }
            Event::Wifi(wifi) => {
                let changed = self.wifi.as_ref() != Some(&wifi);
                self.wifi = Some(wifi);
                changed
            }
            Event::Visible(visible) => {
                if self.visible.replace(visible) != Some(visible) {
                    if let Some(outage) = self.outage.as_mut().filter(|outage| !outage.rejected) {
                        let retry = now + outage.retry_delay(self.visible);
                        outage.connect =
                            if visible { outage.connect.min(retry) } else { outage.last_attempt + MINUTE };
                    }
                }
                false
            }
            Event::AwayOn { .. } => false,
        };
        let Some(network) = &self.network else {
            return actions;
        };
        if self.online_portal() {
            if !was_portal {
                actions.push(Action::Note("N3", "Wi-Fi needs someone to sign in."));
            }
            if matches!(&self.wifi, Some(Wifi::Joined { uuid }) if uuid == network) {
                self.outage = None;
            }
            return actions;
        }
        if check_internet {
            actions.push(Action::CheckInternet);
        }
        if self.relay_only() && !was_relay_only {
            actions.push(Action::Note("S1", "The internet works. Waiting for the relay to answer."));
        }
        let rejected = match &self.wifi {
            Some(Wifi::Gone { reason }) => *reason == Reason::Rejected,
            Some(Wifi::Joined { uuid }) if uuid != network && self.internet != Internet::Full => false,
            _ => {
                self.outage = None;
                return actions;
            }
        };
        let new_outage = self.outage.is_none();
        let outage = self.outage.get_or_insert(Outage {
            since: now,
            connect: now,
            last_attempt: now,
            tries: 0,
            rejected: false,
            toggled: false,
            reload: None,
        });
        let newly_rejected = rejected && !outage.rejected;
        if newly_rejected {
            outage.rejected = true;
            outage.reload = None;
            outage.tries = 0;
            actions.push(Action::Note(
                "N5",
                "Wi-Fi needs valid credentials. Reconnect attempts will slow down.",
            ));
        } else if new_outage {
            actions.push(Action::Note("N1", "The saved Wi-Fi is disconnected."));
        }
        if new_outage || newly_rejected {
            outage.connect = now + outage.retry_delay(self.visible);
        }
        actions
    }

    fn online_portal(&self) -> bool {
        self.network.is_some() && self.internet == Internet::Portal
    }

    fn relay_only(&self) -> bool {
        self.network.is_some()
            && self.internet == Internet::Full
            && self.relay == Some(Relay::Silent)
            && matches!(self.wifi, Some(Wifi::Joined { .. }))
    }

    pub fn profile_updated(&mut self, now: Duration) {
        if let Some(outage) = self.outage.as_mut().filter(|outage| outage.rejected) {
            outage.tries = 0;
            outage.connect = now;
        }
    }

    pub fn next_wake(&self) -> Option<Duration> {
        self.next_recovery().map(|(when, _)| when)
    }

    fn next_recovery(&self) -> Option<(Duration, Action)> {
        if self.online_portal() {
            return None;
        }
        let outage = self.outage.as_ref()?;
        let mut next = (outage.connect, Action::Connect);
        if self.visible == Some(true) && !outage.rejected {
            let restart =
                (outage.since + 10 * MINUTE).max(self.last_restart.map_or(Duration::ZERO, |t| t + HOUR));
            let escalation = match outage.reload {
                Some(reload) => (reload, Action::ReloadDriver),
                None => (restart, Action::RestartNetworkManager),
            };
            if escalation.0 <= next.0 {
                next = escalation;
            }
            let toggle = outage.since + 3 * MINUTE;
            if !outage.toggled && toggle <= next.0 {
                next = (toggle, Action::WifiOffOn);
            }
        }
        Some(next)
    }

    pub fn on_time(&mut self, now: Duration) -> Vec<Action> {
        let Some((_, action)) = self.next_recovery().filter(|(when, _)| *when <= now) else {
            return Vec::new();
        };
        let outage = self.outage.as_mut().unwrap();
        let note = match action {
            Action::WifiOffOn => {
                outage.toggled = true;
                Action::Note("L8", "Switching Wi-Fi off and on.")
            }
            Action::ReloadDriver => {
                outage.reload = None;
                Action::Note("L8", "Reloading the Wi-Fi driver.")
            }
            Action::RestartNetworkManager => {
                self.last_restart = Some(now);
                outage.reload = Some(now + 2 * MINUTE);
                Action::Note("L8", "Restarting NetworkManager.")
            }
            Action::Connect => {
                outage.tries = outage.tries.saturating_add(1);
                outage.last_attempt = now;
                outage.connect = now + outage.retry_delay(self.visible);
                if outage.rejected {
                    Action::Note("N5", "Trying the saved Wi-Fi credentials again.")
                } else {
                    Action::Note("N2", "Trying to reconnect to the saved Wi-Fi.")
                }
            }
            Action::CheckInternet | Action::Note(..) => unreachable!(),
        };
        vec![note, action]
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    const NETWORK: &str = "saved";

    fn s(seconds: u64) -> Duration {
        Duration::from_secs(seconds)
    }

    fn on() -> Event {
        Event::AwayOn { network: NETWORK.into() }
    }

    fn gone(reason: Reason) -> Event {
        Event::Wifi(Wifi::Gone { reason })
    }

    fn joined() -> Event {
        Event::Wifi(Wifi::Joined { uuid: NETWORK.into() })
    }

    fn outage(visible: bool, reason: Reason) -> Plan {
        let mut plan = Plan::new();
        plan.on(s(0), Event::Visible(visible));
        assert_eq!(plan.on(s(0), on()), [Action::CheckInternet]);
        assert!(plan.on(s(0), gone(reason)).contains(&Action::CheckInternet));
        plan
    }

    fn run_for(plan: &mut Plan, until: Duration) -> Vec<(Duration, Action)> {
        let mut result = Vec::new();
        while let Some(t) = plan.next_wake().filter(|t| *t <= until) {
            let actions = plan.on_time(t);
            assert!(!actions.is_empty());
            result.extend(actions.into_iter().filter(|a| !matches!(a, Action::Note(..))).map(|a| (t, a)));
        }
        result
    }

    #[test]
    fn full_internet_with_silent_relay_only_checks_once() {
        let mut plan = Plan::new();
        plan.on(s(0), joined());
        plan.on(s(0), Event::Internet(Internet::Full));
        plan.on(s(0), on());
        assert_eq!(
            plan.on(s(1), Event::Relay(Relay::Silent)),
            [
                Action::CheckInternet,
                Action::Note("S1", "The internet works. Waiting for the relay to answer.")
            ]
        );
        assert!(plan.on(s(2), Event::Relay(Relay::Silent)).is_empty());
        assert!(plan.on(s(3), Event::Relay(Relay::Answers)).is_empty());
        assert_eq!(plan.next_wake(), None);
    }

    #[test]
    fn connects_with_backoff_and_keeps_trying() {
        let mut plan = outage(true, Reason::Other);
        assert!(plan.on_time(s(4)).is_empty());
        assert_eq!(run_for(&mut plan, s(179)), [5, 15, 35, 75, 135].map(|t| (s(t), Action::Connect)));
        assert_eq!(run_for(&mut plan, s(195)), [(s(180), Action::WifiOffOn), (s(195), Action::Connect)]);
    }

    #[test]
    fn visible_outage_escalates_at_three_ten_and_twelve_minutes() {
        let mut plan = outage(true, Reason::Other);
        let escalations: Vec<_> =
            run_for(&mut plan, s(720)).into_iter().filter(|(_, a)| *a != Action::Connect).collect();
        assert_eq!(
            escalations,
            [
                (s(180), Action::WifiOffOn),
                (s(600), Action::RestartNetworkManager),
                (s(720), Action::ReloadDriver)
            ]
        );
    }

    #[test]
    fn joining_after_restart_cancels_reload_and_retries() {
        let mut plan = outage(true, Reason::Other);
        assert!(run_for(&mut plan, s(600)).contains(&(s(600), Action::RestartNetworkManager)));
        assert_eq!(plan.on(s(719), joined()), [Action::CheckInternet]);
        assert_eq!(plan.next_wake(), None);
    }

    #[test]
    fn restart_pairs_stay_at_least_an_hour_apart() {
        let mut plan = outage(true, Reason::Other);
        let actions = run_for(&mut plan, 24 * HOUR);
        assert_eq!(actions.iter().filter(|(_, a)| *a == Action::WifiOffOn).count(), 1);
        let restarts: Vec<_> = actions.iter().filter(|(_, a)| *a == Action::RestartNetworkManager).collect();
        assert_eq!(restarts.len(), 24);
        assert!(restarts.windows(2).all(|pair| pair[1].0 - pair[0].0 >= HOUR));
        assert_eq!(actions.iter().filter(|(_, a)| *a == Action::ReloadDriver).count(), 24);
    }

    #[test]
    fn missing_network_only_retries_each_minute() {
        let mut plan = outage(false, Reason::Other);
        let actions = run_for(&mut plan, 24 * HOUR);
        assert_eq!(actions.len(), 24 * 60);
        for (i, action) in actions.into_iter().enumerate() {
            assert_eq!(action, (s(60 * (i as u64 + 1)), Action::Connect));
        }
        plan.on(24 * HOUR, Event::Visible(true));
        assert!(plan.on_time(24 * HOUR).contains(&Action::WifiOffOn));
    }

    #[test]
    fn losing_visibility_blocks_reload() {
        let mut plan = outage(true, Reason::Other);
        run_for(&mut plan, s(600));
        plan.on(s(601), Event::Visible(false));
        assert!(run_for(&mut plan, s(1200)).iter().all(|(_, action)| *action == Action::Connect));
    }

    #[test]
    fn brief_visibility_changes_cannot_postpone_retries() {
        let mut plan = outage(false, Reason::Other);
        for t in (1..59).step_by(2) {
            plan.on(s(t), Event::Visible(true));
            plan.on(s(t + 1), Event::Visible(false));
        }
        assert_eq!(plan.next_wake(), Some(s(60)));
        assert!(plan.on_time(s(60)).contains(&Action::Connect));
    }

    #[test]
    fn rejection_limits_retries_and_stays_in_effect_across_other_reasons() {
        let mut plan = outage(true, Reason::Rejected);
        plan.on(s(2), gone(Reason::Other));
        plan.on(s(3), gone(Reason::Rejected));
        let retries = run_for(&mut plan, 24 * HOUR);
        let expected = [5, 15, 35, 35 + 21600, 35 + 43200, 35 + 64800];
        assert_eq!(retries, expected.map(|t| (s(t), Action::Connect)));
        plan.profile_updated(24 * HOUR);
        assert_eq!(run_for(&mut plan, 24 * HOUR), [(24 * HOUR, Action::Connect)]);
    }

    #[test]
    fn portal_only_notes_and_pauses_recovery() {
        let mut plan = outage(true, Reason::Other);
        assert_eq!(
            plan.on(s(1), Event::Internet(Internet::Portal)),
            [Action::Note("N3", "Wi-Fi needs someone to sign in.")]
        );
        assert!(plan.on(s(2), Event::Relay(Relay::Silent)).is_empty());
        assert!(plan.on(s(3), gone(Reason::Rejected)).is_empty());
        assert_eq!(plan.next_wake(), None);
        assert!(plan.on_time(s(900)).is_empty());
        plan.on(s(901), Event::Internet(Internet::Limited));
        assert_eq!(plan.next_wake(), Some(s(906)));
    }

    #[test]
    fn away_off_clears_the_outage_and_keeps_the_restart_limit() {
        let mut plan = outage(true, Reason::Other);
        run_for(&mut plan, s(600));
        assert!(plan.on(s(601), Event::AwayOff).is_empty());
        assert_eq!(plan.next_wake(), None);
        assert!(plan.on_time(s(602)).is_empty());
        assert!(plan.on(s(603), Event::Relay(Relay::Silent)).is_empty());
        plan.on(s(610), on());
        assert_eq!(plan.next_wake(), None);
        plan.on(s(610), Event::Visible(true));
        plan.on(s(610), gone(Reason::Other));
        assert!(run_for(&mut plan, s(4199))
            .iter()
            .all(|(_, action)| !matches!(action, Action::RestartNetworkManager | Action::ReloadDriver)));
        assert!(run_for(&mut plan, s(4200)).contains(&(s(4200), Action::RestartNetworkManager)));
    }
}
