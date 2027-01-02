// SPDX-FileCopyrightText: 2027 Lebi
// SPDX-License-Identifier: GPL-2.0-only OR GPL-3.0-only OR LicenseRef-KDE-Accepted-GPL
//! Many streams in one connection, with credit for each and the urgent ones first.
use crate::frame::{bad, Frame, Kind, BROKEN, MAX_CONTENT, REFUSED, WINDOW};
use serde::{Deserialize, Serialize};
use std::collections::HashMap;
use std::io::{Error, ErrorKind, Result};
use std::sync::atomic::{AtomicU64, AtomicUsize, Ordering};
use std::sync::{Arc, Mutex};
use std::time::Duration;
use tokio::io::{split, AsyncRead, AsyncReadExt, AsyncWrite, AsyncWriteExt};
use tokio::sync::{mpsc, Notify};
use tokio::task::{AbortHandle, JoinSet};
use tokio::time::{interval, timeout, Instant};

const MAX_STREAMS: usize = 32;
const BULK_BESIDE_LIVE: i64 = 128 * 1024;
const GRANT: u32 = 32 * 1024;
const PING_EVERY: Duration = Duration::from_secs(5);
const DEAD_AFTER: Duration = Duration::from_secs(10);
const PATIENCE: Duration = Duration::from_secs(10);

pub trait Pipe: AsyncRead + AsyncWrite + Send + Unpin + 'static {}
impl<T: AsyncRead + AsyncWrite + Send + Unpin + 'static> Pipe for T {}

#[derive(Clone, Copy, PartialEq, Eq, Debug)]
pub enum Side {
    Phone,
    Laptop,
}

#[derive(Serialize, Deserialize)]
pub struct Hello {
    pub v: u32,
    pub device: String,
}

/// Where a stream from the other side leads. None refuses it.
pub trait Doors: Send + Sync + 'static {
    fn enter(&self, port: u16, kind: Kind) -> impl std::future::Future<Output = Option<Box<dyn Pipe>>> + Send;
}

pub enum Ask {
    Open(u16, Kind, Box<dyn Pipe>),
    Bye(String),
}

/// What is measured while it runs.
#[derive(Default)]
pub struct Meter {
    pub received: AtomicU64,
    pub sent: AtomicU64,
    /// Milliseconds there and back, 0 while unknown
    pub delay: AtomicU64,
}

/// How much may still be sent on one stream.
struct Credit {
    left: Mutex<i64>,
    more: Notify,
}

impl Credit {
    fn new() -> Arc<Credit> {
        Arc::new(Credit { left: Mutex::new(WINDOW as i64), more: Notify::new() })
    }

    /// Waits for room. A file beside a picture keeps little under way, so that the picture does not wait behind it.
    async fn take(&self, kind: Kind, live: &AtomicUsize) -> usize {
        loop {
            let waiting = self.more.notified();
            {
                let mut left = self.left.lock().unwrap();
                let limit = if kind == Kind::Bulk && live.load(Ordering::Relaxed) > 0 { BULK_BESIDE_LIVE } else { WINDOW as i64 };
                let room = (*left).min(limit - (WINDOW as i64 - *left)).min(MAX_CONTENT as i64);
                if room > 0 {
                    *left -= room;
                    return room as usize;
                }
            }
            waiting.await;
        }
    }

    fn give(&self, n: i64) -> bool {
        let mut left = self.left.lock().unwrap();
        *left += n;
        self.more.notify_one();
        *left <= WINDOW as i64
    }
}

/// Queues to the one writer, the most urgent first.
#[derive(Clone)]
struct Out {
    control: mpsc::UnboundedSender<Frame>,
    queued: Arc<AtomicUsize>,
    lanes: [mpsc::Sender<Frame>; 3],
}

impl Out {
    fn say(&self, frame: Frame) -> Result<()> {
        // Nobody needs so many. The other side is flooding or the writer is stuck.
        if self.queued.fetch_add(1, Ordering::Relaxed) > 4096 {
            return Err(bad("too many answers"));
        }
        self.control.send(frame).map_err(|_| closed())
    }

    async fn data(&self, kind: Kind, frame: Frame) -> Result<()> {
        self.lanes[kind as usize].send(frame).await.map_err(|_| closed())
    }
}

fn closed() -> Error {
    Error::new(ErrorKind::ConnectionAborted, "over")
}

struct Stream {
    kind: Kind,
    credit: Arc<Credit>,
    /// Bytes for the local side. None: no more will come.
    inbox: Option<mpsc::UnboundedSender<Vec<u8>>>,
    /// How much the other side may still send
    allowed: Arc<Mutex<i64>>,
    task: AbortHandle,
}

/// Runs one sealed connection until it ends. Returns what the other side said before leaving.
pub async fn run<S: Pipe, D: Doors>(
    line: S,
    side: Side,
    own_id: &str,
    other_id: &str,
    doors: Arc<D>,
    mut asks: mpsc::Receiver<Ask>,
    meter: Arc<Meter>,
    ready: impl FnOnce(),
) -> Result<Option<String>> {
    let (mut from, mut to) = split(line);
    let mut first = vec![];
    Frame::Hello(serde_json::to_vec(&Hello { v: 1, device: own_id.into() })?).write(&mut first);
    to.write_all(&first).await?;
    to.flush().await?;
    let hello = match timeout(PATIENCE, Frame::read(&mut from)).await.map_err(|_| Error::from(ErrorKind::TimedOut))?? {
        Frame::Hello(json) => serde_json::from_slice::<Hello>(&json)?,
        _ => return Err(bad("no hello")),
    };
    if hello.v != 1 || hello.device != other_id {
        return Err(bad("another device or version"));
    }
    ready();

    let (control, mut control_out) = mpsc::unbounded_channel();
    let (link, mut link_out) = mpsc::channel::<Frame>(4);
    let (live, mut live_out) = mpsc::channel::<Frame>(4);
    let (bulk, mut bulk_out) = mpsc::channel::<Frame>(2);
    let queued = Arc::new(AtomicUsize::new(0));
    let out = Out { control, queued: queued.clone(), lanes: [link, live, bulk] };

    let sent = meter.clone();
    let writer = async move {
        let mut buffer = Vec::with_capacity(MAX_CONTENT + 8);
        loop {
            let frame = tokio::select! {
                biased;
                Some(f) = control_out.recv() => { queued.fetch_sub(1, Ordering::Relaxed); f }
                Some(f) = link_out.recv() => f,
                Some(f) = live_out.recv() => f,
                Some(f) = bulk_out.recv() => f,
                else => return Err(closed()),
            };
            let last = matches!(frame, Frame::Bye(_));
            buffer.clear();
            frame.write(&mut buffer);
            to.write_all(&buffer).await?;
            to.flush().await?;
            sent.sent.fetch_add(buffer.len() as u64, Ordering::Relaxed);
            if last {
                to.shutdown().await?;
                return Ok::<(), Error>(());
            }
        }
    };

    // Reading has its own task: a frame that arrived by half must not be lost in a select.
    let (frames, mut incoming) = mpsc::channel::<Result<Frame>>(16);
    let received = meter.clone();
    let mut tasks = JoinSet::new();
    tasks.spawn(async move {
        loop {
            let frame = Frame::read(&mut from).await;
            let over = frame.is_err();
            if let Ok(Frame::Data(_, bytes)) = &frame {
                received.received.fetch_add(bytes.len() as u64 + 8, Ordering::Relaxed);
            }
            if frames.send(frame).await.is_err() || over {
                return None;
            }
        }
    });

    let reader = async {
        let mut streams: HashMap<u32, Stream> = HashMap::new();
        let live = Arc::new(AtomicUsize::new(0));
        let (mut next_own, own_parity) = if side == Side::Phone { (1u32, 1) } else { (2u32, 0) };
        let mut last_theirs = 0u32;
        let mut had_link = false;
        let mut tick = interval(PING_EVERY);
        let started = Instant::now();
        let (mut heard, mut busy) = (started, started);
        let mut asked: Option<Instant> = None;
        let mut asks_open = true;

        loop {
            tokio::select! {
                frame = incoming.recv() => {
                    let frame = match frame {
                        Some(frame) => frame?,
                        None => return Err(closed()),
                    };
                    heard = Instant::now();
                    match frame {
                        Frame::Open(id, port, kind) => {
                            if id % 2 == own_parity || id <= last_theirs {
                                return Err(bad("used stream number"));
                            }
                            last_theirs = id;
                            // Only the phone opens the link, and only one.
                            let allowed = if kind == Kind::Link { side == Side::Laptop && !std::mem::replace(&mut had_link, true) } else { true };
                            if !allowed || streams.len() >= MAX_STREAMS {
                                out.say(Frame::Reset(id, REFUSED))?;
                                continue;
                            }
                            let doors = doors.clone();
                            add(&mut streams, &mut tasks, id, kind, &out, &live, async move { doors.enter(port, kind).await });
                            busy = heard;
                        }
                        Frame::Data(id, bytes) => {
                            if bytes.len() > 1024 { busy = heard; }
                            // Unknown: it was reset here while this was on its way.
                            let Some(stream) = streams.get(&id) else {
                                if known(id, own_parity, next_own, last_theirs) { continue } else { return Err(bad("unknown stream")) }
                            };
                            {
                                let mut allowed = stream.allowed.lock().unwrap();
                                *allowed -= bytes.len() as i64;
                                if *allowed < 0 { return Err(bad("more than the credit")); }
                            }
                            match &stream.inbox {
                                Some(inbox) => { let _ = inbox.send(bytes); }
                                None => return Err(bad("data after the end")),
                            }
                        }
                        Frame::Credit(id, n) => if let Some(stream) = streams.get(&id) {
                            if !stream.credit.give(n as i64) { return Err(bad("too much credit")); }
                        },
                        Frame::Fin(id) => if let Some(stream) = streams.get_mut(&id) { stream.inbox = None },
                        Frame::Reset(id, _) => if let Some(stream) = streams.remove(&id) {
                            stream.task.abort();
                            gone(&stream, &live, &streams);
                        },
                        Frame::Ping(bytes) => out.say(Frame::Pong(bytes))?,
                        Frame::Pong(bytes) => if asked.take().is_some() {
                            let then = u64::from_be_bytes(bytes);
                            let now = started.elapsed().as_millis() as u64;
                            meter.delay.store(now.saturating_sub(then).max(1), Ordering::Relaxed);
                        },
                        Frame::Bye(json) => {
                            #[derive(Deserialize)]
                            struct Bye { why: String }
                            return Ok(Some(serde_json::from_slice::<Bye>(&json).map(|b| b.why).unwrap_or_default()));
                        }
                        Frame::Hello(_) => return Err(bad("second hello")),
                    }
                }
                Some(Ok(done)) = tasks.join_next() => if let Some((id, clean)) = done {
                    if let Some(stream) = streams.remove(&id) {
                        gone(&stream, &live, &streams);
                        if !clean { out.say(Frame::Reset(id, BROKEN))?; }
                    }
                },
                ask = asks.recv(), if asks_open => match ask {
                    Some(Ask::Open(port, kind, pipe)) => {
                        if streams.len() >= MAX_STREAMS { continue } // dropping it closes it
                        let id = next_own;
                        next_own += 2;
                        // First in the queue, so that it is there before any data
                        out.say(Frame::Open(id, port, kind))?;
                        add(&mut streams, &mut tasks, id, kind, &out, &live, async move { Some(pipe) });
                        busy = Instant::now();
                    }
                    Some(Ask::Bye(why)) => out.say(Frame::Bye(serde_json::to_vec(&serde_json::json!({"why": why}))?))?,
                    None => asks_open = false,
                },
                _ = tick.tick() => {
                    let in_use = busy.elapsed() < Duration::from_secs(30) || streams.values().any(|s| s.kind != Kind::Link);
                    match asked {
                        Some(when) if when.elapsed() >= DEAD_AFTER && heard.elapsed() >= DEAD_AFTER => return Err(Error::new(ErrorKind::TimedOut, "silence")),
                        Some(_) => {}
                        None if in_use => {
                            asked = Some(Instant::now());
                            out.say(Frame::Ping((started.elapsed().as_millis() as u64).to_be_bytes()))?;
                        }
                        None => {}
                    }
                }
            }
        }
    };

    tokio::select! {
        end = reader => end,
        end = writer => end.map(|_| None),
    }
}

fn known(id: u32, own_parity: u32, next_own: u32, last_theirs: u32) -> bool {
    if id % 2 == own_parity { id < next_own } else { id <= last_theirs }
}

fn gone(stream: &Stream, live: &AtomicUsize, others: &HashMap<u32, Stream>) {
    if stream.kind == Kind::Live && live.fetch_sub(1, Ordering::Relaxed) == 1 {
        others.values().for_each(|s| s.credit.more.notify_one()); // files may go faster again
    }
}

fn add<F>(streams: &mut HashMap<u32, Stream>, tasks: &mut JoinSet<Option<(u32, bool)>>, id: u32, kind: Kind, out: &Out, live: &Arc<AtomicUsize>, pipe: F)
where
    F: std::future::Future<Output = Option<Box<dyn Pipe>>> + Send + 'static,
{
    let (inbox, letters) = mpsc::unbounded_channel();
    let credit = Credit::new();
    let allowed = Arc::new(Mutex::new(WINDOW as i64));
    if kind == Kind::Live {
        live.fetch_add(1, Ordering::Relaxed);
    }
    let (out, live, c, a) = (out.clone(), live.clone(), credit.clone(), allowed.clone());
    let task = tasks.spawn(async move {
        let Some(pipe) = pipe.await else {
            return Some((id, out.say(Frame::Reset(id, REFUSED)).is_ok()));
        };
        Some((id, carry(id, kind, pipe, out, live, c, a, letters).await.is_ok()))
    });
    streams.insert(id, Stream { kind, credit, inbox: Some(inbox), allowed, task });
}

/// One stream, both directions, until both have ended.
#[allow(clippy::too_many_arguments)]
async fn carry(id: u32, kind: Kind, pipe: Box<dyn Pipe>, out: Out, live: Arc<AtomicUsize>, credit: Arc<Credit>, allowed: Arc<Mutex<i64>>, mut letters: mpsc::UnboundedReceiver<Vec<u8>>) -> Result<()> {
    let (mut from, mut to) = split(pipe);
    let away = async {
        loop {
            let room = credit.take(kind, &live).await;
            let mut bytes = vec![0u8; room];
            let n = from.read(&mut bytes).await?;
            credit.give((room - n) as i64);
            if n == 0 {
                return out.data(kind, Frame::Fin(id)).await;
            }
            bytes.truncate(n);
            out.data(kind, Frame::Data(id, bytes)).await?;
        }
    };
    let home = async {
        let mut owed = 0u32;
        while let Some(bytes) = letters.recv().await {
            to.write_all(&bytes).await?;
            owed += bytes.len() as u32;
            if letters.is_empty() {
                to.flush().await?;
            }
            if owed >= GRANT {
                *allowed.lock().unwrap() += owed as i64;
                out.say(Frame::Credit(id, std::mem::take(&mut owed)))?;
            }
        }
        to.shutdown().await
    };
    tokio::try_join!(away, home).map(|_| ())
}
