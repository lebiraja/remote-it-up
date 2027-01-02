// SPDX-FileCopyrightText: 2027 Lebi
// SPDX-License-Identifier: GPL-2.0-only OR GPL-3.0-only OR LicenseRef-KDE-Accepted-GPL
//! Lock 1 and the way to the other seat: a WebSocket to the relay, and the byte stream inside it.
use crate::config::{Config, Folder};
use futures_util::{SinkExt, StreamExt};
use rustls::crypto::aws_lc_rs;
use rustls::{ClientConfig, RootCertStore};
use serde::Deserialize;
use std::io::{Error, ErrorKind, Result};
use std::os::fd::AsRawFd;
use std::sync::Arc;
use std::time::Duration;
use tokio::io::{duplex, split, AsyncReadExt, AsyncWriteExt, DuplexStream};
use tokio::net::TcpStream;
use tokio::sync::mpsc;
use tokio::time::{timeout, Instant};
use tokio_rustls::TlsConnector;
use tokio_tungstenite::tungstenite::client::IntoClientRequest;
use tokio_tungstenite::tungstenite::{self, Message};
use tokio_tungstenite::{client_async, WebSocketStream};

const PATIENCE: Duration = Duration::from_secs(15);
const IDLE_PING: Duration = Duration::from_secs(60);
const SILENCE: Duration = Duration::from_secs(30);
/// Bytes of the inner stream in one message of the relay
const PIECE: usize = 32 * 1024;

pub enum Trouble {
    /// The relay does not know this certificate, or is switched off
    Refused,
    /// The free amount of this day is used up
    Limit,
    Io(Error),
}

impl From<Error> for Trouble {
    fn from(e: Error) -> Self {
        Trouble::Io(e)
    }
}

fn io(e: impl std::error::Error + Send + Sync + 'static) -> Error {
    Error::new(ErrorKind::Other, e)
}

trait Line: tokio::io::AsyncRead + tokio::io::AsyncWrite + Send + Unpin {}
impl<T: tokio::io::AsyncRead + tokio::io::AsyncWrite + Send + Unpin> Line for T {}
pub struct Seat(WebSocketStream<Box<dyn Line>>);

/// Takes the laptop's seat.
pub async fn sit(folder: &Folder, config: &Config) -> std::result::Result<Seat, Trouble> {
    timeout(PATIENCE, call(folder, config)).await.unwrap_or_else(|_| Err(Trouble::Io(ErrorKind::TimedOut.into())))
}

async fn call(folder: &Folder, config: &Config) -> std::result::Result<Seat, Trouble> {
    // Without encryption only to a relay on this very machine, for the lab
    let lab = config.host.starts_with("ws://127.0.0.1:");
    let (url, address) = if lab {
        let address = config.host["ws://".len()..].split('/').next().unwrap_or_default().to_string();
        (config.host.clone(), address)
    } else {
        (format!("wss://{}/v1", config.host), format!("{}:443", config.host))
    };
    let request = url.into_client_request().map_err(io)?;
    let tcp = TcpStream::connect(address).await?;
    tcp.set_nodelay(true)?;
    short_queue(&tcp);
    let line: Box<dyn Line> = if lab {
        Box::new(tcp)
    } else {
        let mut roots = RootCertStore::empty();
        roots.add_parsable_certificates(rustls_native_certs::load_native_certs().certs);
        let tls = ClientConfig::builder_with_provider(Arc::new(aws_lc_rs::default_provider()))
            .with_safe_default_protocol_versions()
            .map_err(io)?
            .with_root_certificates(roots)
            .with_client_auth_cert(vec![folder.certificate("laptop.pem")?], folder.key()?)
            .map_err(io)?;
        let name = config.host.clone().try_into().map_err(io)?;
        Box::new(TlsConnector::from(Arc::new(tls)).connect(name, tcp).await?)
    };
    match client_async(request, line).await {
        Ok((ws, _)) => Ok(Seat(ws)),
        Err(tungstenite::Error::Http(answer)) => Err(match answer.status().as_u16() {
            403 => Trouble::Refused,
            429 => Trouble::Limit,
            // Cloudflare's own page for "over the daily limit"
            _ if answer.body().as_deref().is_some_and(|b| String::from_utf8_lossy(b).contains("1027")) => Trouble::Limit,
            code => Trouble::Io(Error::new(ErrorKind::Other, format!("the relay answered {code}"))),
        }),
        Err(e) => Err(Trouble::Io(io(e))),
    }
}

/// Keeps what waits in the kernel small. Otherwise a click would queue behind a megabyte of a file.
fn short_queue(tcp: &TcpStream) {
    let bytes: libc::c_int = 32 * 1024;
    unsafe {
        libc::setsockopt(tcp.as_raw_fd(), libc::IPPROTO_TCP, libc::TCP_NOTSENT_LOWAT, (&bytes as *const libc::c_int).cast(), size_of::<libc::c_int>() as libc::socklen_t);
    }
}

#[derive(Deserialize)]
struct Note {
    v: u32,
    link: Option<u32>,
    #[serde(default)]
    replaced: bool,
}

pub enum News {
    /// The phone is there. What is written here arrives there.
    Linked(DuplexStream),
    Alone,
}

/// Passes messages until the line breaks. Each link gets its own byte stream, and the old one ends.
/// Returns true if a newer call took this seat.
pub async fn serve(seat: Seat, news: mpsc::Sender<News>, retry: Arc<tokio::sync::Notify>) -> Result<bool> {
    let (mut to, mut from) = seat.0.split();
    let (out, mut outgoing) = mpsc::channel::<Message>(2);
    let mut current: Option<(u32, tokio::io::WriteHalf<DuplexStream>)> = None;
    let mut pump: Option<tokio::task::JoinHandle<()>> = None;
    let mut heard = Instant::now();
    let mut asked = false;
    loop {
        let wait = if asked { SILENCE } else { IDLE_PING };
        tokio::select! {
            message = from.next() => {
                let message = match message { Some(m) => m.map_err(io)?, None => return Ok(false) };
                heard = Instant::now();
                asked = false;
                match message {
                    Message::Text(text) if text.as_str() == "pong" => {}
                    Message::Text(text) => {
                        let note: Note = serde_json::from_str(text.as_str())?;
                        if note.replaced { return Ok(true) }
                        if note.v != 1 { return Err(Error::new(ErrorKind::InvalidData, "another relay version")) }
                        if let Some(old) = pump.take() { old.abort() }
                        current = None;
                        match note.link {
                            Some(link) => {
                                let (near, far) = duplex(64 * 1024);
                                let (mut read, write) = split(near);
                                let out = out.clone();
                                pump = Some(tokio::spawn(async move {
                                    let mut piece = vec![0u8; 4 + PIECE];
                                    piece[..4].copy_from_slice(&link.to_be_bytes());
                                    while let Ok(n @ 1..) = read.read(&mut piece[4..]).await {
                                        if out.send(Message::binary(piece[..4 + n].to_vec())).await.is_err() { return }
                                    }
                                }));
                                current = Some((link, write));
                                news.send(News::Linked(far)).await.map_err(io)?;
                            }
                            None => news.send(News::Alone).await.map_err(io)?,
                        }
                    }
                    Message::Binary(bytes) => if let Some((link, write)) = &mut current {
                        // The credit inside keeps this from waiting long: the other end always reads.
                        if bytes.len() > 4 && bytes[..4] == link.to_be_bytes() && write.write_all(&bytes[4..]).await.is_err() {
                            current = None; // the connection inside is over, the seat stays
                        }
                    },
                    Message::Close(_) => return Ok(false),
                    _ => {}
                }
            }
            Some(message) = outgoing.recv() => {
                timeout(SILENCE, to.send(message)).await.map_err(|_| Error::from(ErrorKind::TimedOut))?.map_err(io)?;
            }
            _ = tokio::time::sleep_until(heard + wait) => {
                if asked { return Err(Error::new(ErrorKind::TimedOut, "the relay is silent")) }
                asked = true;
                heard = Instant::now();
                timeout(SILENCE, to.send(Message::text("ping"))).await.map_err(|_| Error::from(ErrorKind::TimedOut))?.map_err(io)?;
            }
            // The network changed. The line may be dead without knowing it.
            _ = retry.notified() => {
                asked = true;
                heard = Instant::now();
                timeout(SILENCE, to.send(Message::text("ping"))).await.map_err(|_| Error::from(ErrorKind::TimedOut))?.map_err(io)?;
            }
        }
    }
}
