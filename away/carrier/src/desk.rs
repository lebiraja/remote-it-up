// SPDX-FileCopyrightText: 2027 Lebi
// SPDX-License-Identifier: GPL-2.0-only OR GPL-3.0-only OR LicenseRef-KDE-Accepted-GPL
//! The laptop's own side: which ports the phone may reach, and the talk with kdeconnectd.
use crate::frame::Kind;
use crate::mux::{Ask, Doors, Meter, Pipe};
use serde::Deserialize;
use serde_json::json;
use std::collections::HashMap;
use std::io::Result;
use std::path::PathBuf;
use std::sync::atomic::Ordering;
use std::sync::{Arc, Mutex};
use std::time::Duration;
use tokio::io::{AsyncBufReadExt, AsyncReadExt, AsyncWriteExt, BufReader};
use tokio::net::{TcpListener, TcpStream, UnixStream};
use tokio::sync::{mpsc, watch, Notify};
use tokio::time::{sleep, timeout, Instant};

const MAX_LINE: u64 = 4096;
const ONCE: Duration = Duration::from_secs(5);
const LATE: Duration = Duration::from_millis(300);

pub fn socket() -> Option<PathBuf> {
    Some(PathBuf::from(std::env::var_os("XDG_RUNTIME_DIR")?).join("remote-it-up/away.sock"))
}

/// Shared between the connection to the phone and the one to kdeconnectd.
pub struct Desk {
    socket: PathBuf,
    device: String,
    announced: Mutex<HashMap<u16, (Kind, Instant)>>,
    /// To the connection that is open now, if any
    pub asks: Mutex<Option<mpsc::Sender<Ask>>>,
    pub state: watch::Sender<&'static str>,
    pub meter: Mutex<Arc<Meter>>,
    pub retry: Arc<Notify>,
    pub stop: Notify,
    /// The phone hung up. Unlike a broken line, this ends what its fingerprint allowed.
    pub left: Notify,
}

#[derive(Deserialize)]
#[serde(tag = "do", rename_all = "lowercase")]
enum Order {
    Announce { port: u16, kind: String, seconds: u64 },
    Withdraw { port: u16 },
    Connect { id: u64, port: u16, kind: String },
    Bye { why: String },
    Retry,
}

impl Desk {
    pub fn new(socket: PathBuf, device: String) -> Arc<Desk> {
        Arc::new(Desk {
            socket,
            device,
            announced: Mutex::default(),
            asks: Mutex::default(),
            state: watch::channel("connecting").0,
            meter: Mutex::default(),
            retry: Arc::default(),
            stop: Notify::new(),
            left: Notify::new(),
        })
    }

    /// A new link starts without the promises of the last one.
    pub fn begin(&self, asks: mpsc::Sender<Ask>, meter: Arc<Meter>) {
        self.announced.lock().unwrap().clear();
        *self.asks.lock().unwrap() = Some(asks);
        *self.meter.lock().unwrap() = meter;
    }

    pub fn end(&self) {
        *self.asks.lock().unwrap() = None;
        self.announced.lock().unwrap().clear();
    }

    fn announce(&self, port: u16, kind: Kind, seconds: u64) {
        let mut ports = self.announced.lock().unwrap();
        ports.retain(|_, (_, until)| *until > Instant::now());
        // The system's own services stay out of reach, whatever anybody asks for.
        if port >= 1024 && ports.len() < 64 {
            ports.insert(port, (kind, Instant::now() + Duration::from_secs(seconds.min(120))));
        }
    }

    /// Talks to kdeconnectd for as long as Away is on.
    pub async fn talk(self: Arc<Self>) {
        let mut wait = Duration::from_millis(500);
        loop {
            if let Ok(stream) = UnixStream::connect(&self.socket).await {
                wait = Duration::from_millis(500);
                let _ = self.clone().session(stream).await;
                // What it had promised went with it.
                self.announced.lock().unwrap().clear();
            }
            sleep(wait).await;
            wait = (wait * 2).min(Duration::from_secs(30));
        }
    }

    async fn session(self: Arc<Self>, stream: UnixStream) -> Result<()> {
        let (from, mut to) = stream.into_split();
        to.write_all(b"{\"role\":\"control\",\"v\":1}\n").await?;
        let (answers, mut answered) = mpsc::channel::<String>(16);
        let mut lines = BufReader::new(from);
        let mut state = self.state.subscribe();
        state.mark_changed();
        let mut line = Vec::new();
        loop {
            let connected = *state.borrow() == "connected";
            tokio::select! {
                n = read_line(&mut lines, &mut line) => {
                    if n? == 0 { return Ok(()) }
                    if let Ok(order) = serde_json::from_slice::<Order>(&line) {
                        self.obey(order, &answers);
                    }
                    line.clear();
                }
                Some(answer) = answered.recv() => to.write_all(answer.as_bytes()).await?,
                _ = self.left.notified() => to.write_all(b"{\"ev\":\"bye\"}\n").await?,
                _ = state.changed() => { state.borrow_and_update(); to.write_all(self.report().as_bytes()).await? }
                _ = sleep(Duration::from_secs(5)), if connected => to.write_all(self.report().as_bytes()).await?,
            }
        }
    }

    fn report(&self) -> String {
        let state = *self.state.borrow();
        let mut report = json!({"ev": "state", "state": state});
        if state == "connected" {
            let meter = self.meter.lock().unwrap();
            report["delay"] = meter.delay.load(Ordering::Relaxed).into();
            report["in"] = meter.received.load(Ordering::Relaxed).into();
            report["out"] = meter.sent.load(Ordering::Relaxed).into();
        }
        format!("{report}\n")
    }

    fn obey(self: &Arc<Self>, order: Order, answers: &mpsc::Sender<String>) {
        match order {
            Order::Announce { port, kind, seconds } => {
                if let Some(kind) = Kind::named(&kind) {
                    self.announce(port, kind, seconds);
                }
            }
            Order::Withdraw { port } => {
                self.announced.lock().unwrap().remove(&port);
            }
            Order::Connect { id, port, kind } => {
                let (desk, answers) = (self.clone(), answers.clone());
                tokio::spawn(async move {
                    let asks = desk.asks.lock().unwrap().clone();
                    let (Some(kind), Some(asks)) = (Kind::named(&kind), asks) else {
                        return drop(answers.send(answer(id, 0)).await);
                    };
                    let Ok(listener) = TcpListener::bind(("127.0.0.1", 0)).await else {
                        return drop(answers.send(answer(id, 0)).await);
                    };
                    let local = listener.local_addr().map(|a| a.port()).unwrap_or(0);
                    let _ = answers.send(answer(id, local)).await;
                    if let Ok(Ok((stream, _))) = timeout(ONCE, listener.accept()).await {
                        let _ = stream.set_nodelay(true);
                        let _ = asks.send(Ask::Open(port, kind, Box::new(stream))).await;
                    }
                });
            }
            Order::Bye { why } => {
                let asks = self.asks.lock().unwrap().clone();
                let desk = self.clone();
                tokio::spawn(async move {
                    let off = why == "off";
                    if let Some(asks) = asks {
                        let _ = asks.send(Ask::Bye(why)).await;
                        let _ = timeout(Duration::from_secs(2), asks.closed()).await;
                    }
                    if off {
                        desk.stop.notify_one();
                    }
                });
            }
            Order::Retry => self.retry.notify_one(),
        }
    }
}

fn answer(id: u64, local: u16) -> String {
    format!("{}\n", json!({"ev": "port", "id": id, "local": local}))
}

/// Keeps what it has so far in `line`, so it may be interrupted.
async fn read_line<R: tokio::io::AsyncBufRead + Unpin>(from: &mut R, line: &mut Vec<u8>) -> Result<usize> {
    let left = MAX_LINE.saturating_sub(line.len() as u64);
    let n = from.take(left).read_until(b'\n', line).await?;
    if n > 0 && line.last() != Some(&b'\n') {
        return Err(crate::frame::bad("line too long or cut off"));
    }
    Ok(n)
}

impl Doors for Desk {
    async fn enter(&self, port: u16, kind: Kind) -> Option<Box<dyn Pipe>> {
        if kind == Kind::Link {
            let mut stream = UnixStream::connect(&self.socket).await.ok()?;
            let role = format!("{}\n", json!({"role": "link", "device": self.device}));
            stream.write_all(role.as_bytes()).await.ok()?;
            return Some(Box::new(stream));
        }
        // kdeconnectd tells us on one socket and the phone on another, so the phone may be quicker.
        let asked = Instant::now();
        let (promised, until) = loop {
            // Taken out: it works once.
            let promise = self.announced.lock().unwrap().remove(&port);
            match promise {
                Some(promise) => break promise,
                None if asked.elapsed() > LATE => return None,
                None => sleep(Duration::from_millis(20)).await,
            }
        };
        if promised != kind || until <= Instant::now() {
            return None;
        }
        let stream = timeout(ONCE, TcpStream::connect(("127.0.0.1", port))).await.ok()?.ok()?;
        let _ = stream.set_nodelay(true);
        Some(Box::new(stream))
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[tokio::test]
    async fn kdeconnectd_hears_that_the_phone_hung_up() {
        let path = std::env::temp_dir().join(format!("riu-desk-{}.sock", std::process::id()));
        let _ = std::fs::remove_file(&path);
        let listener = tokio::net::UnixListener::bind(&path).unwrap();
        let desk = Desk::new(path.clone(), "phone".into());
        tokio::spawn(desk.clone().talk());
        let (stream, _) = listener.accept().await.unwrap();
        desk.left.notify_one();
        let mut lines = BufReader::new(stream).lines();
        let heard = timeout(ONCE, async {
            while let Some(line) = lines.next_line().await.unwrap() {
                if line == r#"{"ev":"bye"}"# {
                    return true;
                }
            }
            false
        });
        assert!(heard.await.unwrap());
        let _ = std::fs::remove_file(&path);
    }

    #[tokio::test]
    async fn only_announced_ports_open_and_only_once() {
        let listener = TcpListener::bind("127.0.0.1:0").await.unwrap();
        let port = listener.local_addr().unwrap().port();
        let desk = Desk::new("/nonexistent".into(), "phone".into());
        assert!(desk.enter(port, Kind::Bulk).await.is_none(), "not announced");
        desk.announce(port, Kind::Live, 30);
        assert!(desk.enter(port, Kind::Bulk).await.is_none(), "announced for something else");
        desk.announce(port, Kind::Bulk, 30);
        assert!(desk.enter(port, Kind::Bulk).await.is_some());
        assert!(desk.enter(port, Kind::Bulk).await.is_none(), "a second time");
        desk.announce(port, Kind::Bulk, 0);
        assert!(desk.enter(port, Kind::Bulk).await.is_none(), "too late");
        desk.announce(22, Kind::Bulk, 30);
        assert!(desk.announced.lock().unwrap().get(&22).is_none(), "a system port");
        desk.announce(port, Kind::Bulk, 30);
        desk.end();
        assert!(desk.enter(port, Kind::Bulk).await.is_none(), "from the link before");
    }
}
