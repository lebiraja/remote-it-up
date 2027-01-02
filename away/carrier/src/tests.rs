// SPDX-FileCopyrightText: 2027 Lebi
// SPDX-License-Identifier: GPL-2.0-only OR GPL-3.0-only OR LicenseRef-KDE-Accepted-GPL
//! Both sides of a connection in one process, with TLS between them.
use crate::frame::{Frame, Kind, WINDOW};
use crate::mux::{run, Ask, Doors, Meter, Pipe, Side};
use crate::seal::{server, Pinned, PROTOCOL};
use rustls::pki_types::{CertificateDer, PrivateKeyDer, ServerName};
use rustls::{ClientConfig, RootCertStore};
use std::collections::HashMap;
use std::io::Result;
use std::sync::atomic::Ordering;
use std::sync::{Arc, Mutex};
use std::time::Duration;
use tokio::io::{duplex, AsyncReadExt, AsyncWriteExt, DuplexStream};
use tokio::sync::{mpsc, oneshot};
use tokio::task::JoinHandle;
use tokio::time::{sleep, timeout, Instant};
use tokio_rustls::{TlsAcceptor, TlsConnector};

struct Id(CertificateDer<'static>, rcgen::KeyPair);

impl Id {
    /// As KDE Connect makes them: the laptop P-256, some phones P-384
    fn new(curve: &'static rcgen::SignatureAlgorithm) -> Id {
        let key = rcgen::KeyPair::generate_for(curve).unwrap();
        Id(rcgen::CertificateParams::new(vec![]).unwrap().self_signed(&key).unwrap().der().clone(), key)
    }
    fn key(&self) -> PrivateKeyDer<'static> {
        PrivateKeyDer::try_from(self.1.serialize_der()).unwrap()
    }
}

fn phone_tls(own: &Id, laptop: &Id, versions: &[&'static rustls::SupportedProtocolVersion]) -> TlsConnector {
    let mut config = ClientConfig::builder_with_provider(Arc::new(rustls::crypto::aws_lc_rs::default_provider()))
        .with_protocol_versions(versions)
        .unwrap()
        .with_root_certificates(RootCertStore::empty())
        .with_client_auth_cert(vec![own.0.clone()], own.key())
        .unwrap();
    config.dangerous().set_certificate_verifier(Pinned::new(laptop.0.clone()));
    config.alpn_protocols = vec![PROTOCOL.to_vec()];
    TlsConnector::from(Arc::new(config))
}

/// Doors that are open for a test: what goes in can be picked up with `next`.
#[derive(Default)]
struct Hall(Mutex<HashMap<u16, oneshot::Sender<DuplexStream>>>);

impl Hall {
    fn expect(&self, port: u16) -> oneshot::Receiver<DuplexStream> {
        let (tell, heard) = oneshot::channel();
        self.0.lock().unwrap().insert(port, tell);
        heard
    }
}

impl Doors for Hall {
    async fn enter(&self, port: u16, _: Kind) -> Option<Box<dyn Pipe>> {
        let door = self.0.lock().unwrap().remove(&port)?;
        let (here, there) = duplex(16 * 1024);
        door.send(here).ok()?;
        Some(Box::new(there))
    }
}

struct End {
    asks: mpsc::Sender<Ask>,
    hall: Arc<Hall>,
    meter: Arc<Meter>,
    task: JoinHandle<Result<Option<String>>>,
}

impl End {
    async fn open(&self, port: u16, kind: Kind) -> DuplexStream {
        let (here, there) = duplex(16 * 1024);
        self.asks.send(Ask::Open(port, kind, Box::new(there))).await.unwrap();
        here
    }
}

fn start<S: Pipe>(line: S, side: Side, names: [&'static str; 2]) -> End {
    let (asks, asked) = mpsc::channel(8);
    let (hall, meter) = (Arc::new(Hall::default()), Arc::new(Meter::default()));
    let (h, m) = (hall.clone(), meter.clone());
    let task = tokio::spawn(async move { run(line, side, names[0], names[1], h, asked, m, || {}).await });
    End { asks, hall, meter, task }
}

/// Phone and laptop, sealed, over a line that `rate` slows down to so many bytes per second.
async fn pair(rate: Option<usize>) -> (End, End) {
    let (phone, laptop) = (Id::new(&rcgen::PKCS_ECDSA_P384_SHA384), Id::new(&rcgen::PKCS_ECDSA_P256_SHA256));
    let accept = TlsAcceptor::from(server(laptop.0.clone(), laptop.key(), phone.0.clone()).unwrap());
    let connect = phone_tls(&phone, &laptop, &[&rustls::version::TLS13]);
    let (a, b) = duplex(32 * 1024);
    let (b, far) = match rate {
        None => (b, None),
        Some(rate) => {
            let (c, d) = duplex(32 * 1024);
            (d, Some((b, c, rate)))
        }
    };
    if let Some((near, far, rate)) = far {
        tokio::spawn(slow(near, far, rate));
    }
    let (p, l) = tokio::join!(connect.connect(ServerName::try_from("laptop").unwrap(), a), accept.accept(b));
    (start(p.unwrap(), Side::Phone, ["phone", "laptop"]), start(l.unwrap(), Side::Laptop, ["laptop", "phone"]))
}

async fn slow(a: DuplexStream, b: DuplexStream, rate: usize) {
    async fn one(mut from: impl AsyncReadExt + Unpin, mut to: impl AsyncWriteExt + Unpin, rate: usize) {
        let mut buffer = vec![0; rate / 200];
        while let Ok(n @ 1..) = from.read(&mut buffer).await {
            sleep(Duration::from_secs_f64(n as f64 / rate as f64)).await;
            if to.write_all(&buffer[..n]).await.is_err() {
                return;
            }
        }
    }
    let ((ar, aw), (br, bw)) = (tokio::io::split(a), tokio::io::split(b));
    tokio::join!(one(ar, bw, rate), one(br, aw, rate));
}

fn noise(n: usize) -> Vec<u8> {
    (0..n as u32).map(|i| (i.wrapping_mul(2654435761) >> 24) as u8).collect()
}

#[tokio::test]
async fn link_and_files_in_both_directions() {
    let (phone, laptop) = pair(None).await;
    let link = laptop.hall.expect(0);
    let mut here = phone.open(0, Kind::Link).await;
    let mut there = link.await.unwrap();
    here.write_all(b"{\"a\":1}\n").await.unwrap();
    let mut line = [0; 8];
    there.read_exact(&mut line).await.unwrap();
    there.write_all(&line).await.unwrap();
    here.read_exact(&mut line).await.unwrap();
    assert_eq!(&line, b"{\"a\":1}\n");

    let data = Arc::new(noise(5_000_000));
    let mut moves = vec![];
    for (from, to, port) in [(&phone, &laptop, 2001u16), (&laptop, &phone, 2002), (&laptop, &phone, 2003)] {
        let arrives = to.hall.expect(port);
        let mut send = from.open(port, Kind::Bulk).await;
        let (a, b) = (data.clone(), data.clone());
        moves.push(tokio::spawn(async move {
            send.write_all(&a).await.unwrap();
            send.shutdown().await.unwrap();
            // One direction has ended, the other still works
            let mut word = String::new();
            send.read_to_string(&mut word).await.unwrap();
            assert_eq!(word, "thanks");
        }));
        moves.push(tokio::spawn(async move {
            let mut got = vec![];
            let mut from = arrives.await.unwrap();
            from.read_to_end(&mut got).await.unwrap();
            assert!(got == *b, "the file changed on the way");
            from.write_all(b"thanks").await.unwrap();
        }));
    }
    for m in moves {
        timeout(Duration::from_secs(20), m).await.unwrap().unwrap();
    }
}

#[tokio::test]
async fn a_closed_door_resets_the_stream_and_nothing_else() {
    let (phone, laptop) = pair(None).await;
    let mut refused = phone.open(4000, Kind::Live).await;
    let _ = refused.write_all(b"hello").await;
    assert_eq!(refused.read(&mut [0; 8]).await.unwrap_or(0), 0);
    let link = laptop.hall.expect(0);
    let mut here = phone.open(0, Kind::Link).await;
    here.write_all(b"x").await.unwrap();
    assert_eq!(link.await.unwrap().read_u8().await.unwrap(), b'x');
    // A second link, and one that the laptop opens: no
    let _second = laptop.hall.expect(0);
    assert_eq!(phone.open(0, Kind::Link).await.read(&mut [0; 8]).await.unwrap_or(0), 0);
    let _other = phone.hall.expect(0);
    assert_eq!(laptop.open(0, Kind::Link).await.read(&mut [0; 8]).await.unwrap_or(0), 0);
}

#[tokio::test]
async fn nobody_else_gets_in() {
    let (phone, laptop, stranger) = (Id::new(&rcgen::PKCS_ECDSA_P384_SHA384), Id::new(&rcgen::PKCS_ECDSA_P256_SHA256), Id::new(&rcgen::PKCS_ECDSA_P256_SHA256));
    let accept = TlsAcceptor::from(server(laptop.0.clone(), laptop.key(), phone.0.clone()).unwrap());
    let thirteen = &[&rustls::version::TLS13][..];
    let borrowed = Id(phone.0.clone(), rcgen::KeyPair::generate().unwrap());
    for (what, connect, fine) in [
        ("the phone", phone_tls(&phone, &laptop, thirteen), true),
        ("a stranger", phone_tls(&stranger, &laptop, thirteen), false),
        ("the phone facing another laptop", phone_tls(&phone, &stranger, thirteen), false),
        ("old TLS", phone_tls(&phone, &laptop, &[&rustls::version::TLS12]), false),
    ] {
        let (a, b) = duplex(32 * 1024);
        let name = ServerName::try_from("laptop").unwrap();
        // Dropping the phone's half on an error ends the laptop's waiting.
        let (_, l) = tokio::join!(async { connect.connect(name, a).await.ok() }, accept.accept(b));
        assert_eq!(l.is_ok(), fine, "{what}");
    }
    // The phone's certificate is public. Without its key it is worth nothing: no client can even be built with it.
    let key = borrowed.key();
    assert!(ClientConfig::builder_with_provider(Arc::new(rustls::crypto::aws_lc_rs::default_provider()))
        .with_protocol_versions(thirteen)
        .unwrap()
        .with_root_certificates(RootCertStore::empty())
        .with_client_auth_cert(vec![borrowed.0], key)
        .is_err());
}

#[tokio::test]
async fn a_changed_byte_ends_the_connection() {
    let (phone, laptop) = (Id::new(&rcgen::PKCS_ECDSA_P384_SHA384), Id::new(&rcgen::PKCS_ECDSA_P256_SHA256));
    let accept = TlsAcceptor::from(server(laptop.0.clone(), laptop.key(), phone.0.clone()).unwrap());
    let connect = phone_tls(&phone, &laptop, &[&rustls::version::TLS13]);
    let ((a, relay_a), (mut relay_b, b)) = (duplex(32 * 1024), duplex(32 * 1024));
    let (change, mut changed) = oneshot::channel::<()>();
    tokio::spawn(async move {
        let (mut from_phone, mut to_phone) = tokio::io::split(relay_a);
        let (mut from_laptop, mut to_laptop) = relay_b.split_ends();
        let up = async {
            let mut buffer = vec![0; 4096];
            while let Ok(n @ 1..) = from_phone.read(&mut buffer).await {
                if changed.try_recv().is_ok() {
                    buffer[n - 1] ^= 1;
                }
                if to_laptop.write_all(&buffer[..n]).await.is_err() { break }
            }
        };
        tokio::join!(up, async { let _ = tokio::io::copy(&mut from_laptop, &mut to_phone).await; });
    });
    let (p, l) = tokio::join!(connect.connect(ServerName::try_from("laptop").unwrap(), a), accept.accept(b));
    let phone = start(p.unwrap(), Side::Phone, ["phone", "laptop"]);
    let laptop = start(l.unwrap(), Side::Laptop, ["laptop", "phone"]);
    let link = laptop.hall.expect(0);
    let mut here = phone.open(0, Kind::Link).await;
    here.write_all(b"fine").await.unwrap();
    let mut there = link.await.unwrap();
    there.read_exact(&mut [0; 4]).await.unwrap();
    change.send(()).unwrap();
    here.write_all(b"evil").await.unwrap();
    assert!(timeout(Duration::from_secs(5), laptop.task).await.unwrap().unwrap().is_err());
    assert_eq!(there.read(&mut [0; 4]).await.unwrap_or(0), 0, "nothing of it may arrive");
}

trait Ends: Sized {
    fn split_ends(&mut self) -> (tokio::io::ReadHalf<&mut Self>, tokio::io::WriteHalf<&mut Self>);
}
impl Ends for DuplexStream {
    fn split_ends(&mut self) -> (tokio::io::ReadHalf<&mut Self>, tokio::io::WriteHalf<&mut Self>) {
        tokio::io::split(self)
    }
}

#[tokio::test]
async fn a_reader_that_stops_holds_back_only_its_own_stream() {
    let (phone, laptop) = pair(None).await;
    let stuck = laptop.hall.expect(2001);
    let mut send = phone.open(2001, Kind::Bulk).await;
    let _not_read = stuck.await.unwrap();
    let pushed = Arc::new(std::sync::atomic::AtomicUsize::new(0));
    let count = pushed.clone();
    tokio::spawn(async move {
        while send.write_all(&[0; 4096]).await.is_ok() {
            count.fetch_add(4096, Ordering::Relaxed);
        }
    });
    sleep(Duration::from_millis(500)).await;
    let n = pushed.load(Ordering::Relaxed);
    assert!(n >= WINDOW as usize && n < WINDOW as usize + 200_000, "{n} bytes under way");
    let link = laptop.hall.expect(0);
    let mut here = phone.open(0, Kind::Link).await;
    here.write_all(b"x").await.unwrap();
    assert_eq!(timeout(Duration::from_secs(1), link).await.unwrap().unwrap().read_u8().await.unwrap(), b'x');
}

/// At 500 kB/s a full window of a file would hold up a click for two seconds.
#[tokio::test]
async fn a_download_does_not_freeze_the_picture() {
    let (phone, laptop) = pair(Some(500_000)).await;
    let picture = phone.hall.expect(3001);
    let mut screen = laptop.open(3001, Kind::Live).await;
    let mut shown = picture.await.unwrap();
    let file = phone.hall.expect(3002);
    let mut send = laptop.open(3002, Kind::Bulk).await;
    let mut get = file.await.unwrap();
    tokio::spawn(async move { while send.write_all(&[1; 8192]).await.is_ok() {} });
    let got = Arc::new(std::sync::atomic::AtomicUsize::new(0));
    let count = got.clone();
    tokio::spawn(async move {
        let mut b = vec![0; 65536];
        while let Ok(n @ 1..) = get.read(&mut b).await { count.fetch_add(n, Ordering::Relaxed); }
    });
    sleep(Duration::from_millis(1500)).await;
    let mut worst = Duration::ZERO;
    for _ in 0..10 {
        let then = Instant::now();
        screen.write_all(&[2; 2000]).await.unwrap();
        shown.read_exact(&mut [0; 2000]).await.unwrap();
        worst = worst.max(then.elapsed());
        sleep(Duration::from_millis(50)).await;
    }
    assert!(worst < Duration::from_millis(600), "a picture took {worst:?}");
    assert!(got.load(Ordering::Relaxed) > 400_000, "the file must still move");
}

#[tokio::test]
async fn goodbye_and_delay() {
    let (phone, laptop) = pair(None).await;
    let _door = laptop.hall.expect(2001);
    let _open = phone.open(2001, Kind::Live).await;
    sleep(Duration::from_millis(5500)).await;
    assert!(phone.meter.delay.load(Ordering::Relaxed) > 0);
    laptop.asks.send(Ask::Bye("sleep".into())).await.unwrap();
    assert_eq!(timeout(Duration::from_secs(2), phone.task).await.unwrap().unwrap().unwrap().as_deref(), Some("sleep"));
}

#[tokio::test]
async fn broken_rules_end_it() {
    for bad in [
        vec![Frame::Data(9, vec![1])],                                            // never opened
        vec![Frame::Open(2, 2001, Kind::Bulk)],                                   // the laptop's numbers
        vec![Frame::Open(3, 2001, Kind::Bulk), Frame::Open(3, 2001, Kind::Bulk)], // twice
        vec![Frame::Credit(1, 1), Frame::Open(1, 2001, Kind::Bulk), Frame::Credit(1, u32::MAX)],
        std::iter::once(Frame::Open(1, 2001, Kind::Bulk)).chain((0..70).map(|_| Frame::Data(1, vec![0; 16384]))).collect(), // more than the window
    ] {
        let (mut line, b) = duplex(4 << 20);
        let laptop = start(b, Side::Laptop, ["laptop", "phone"]);
        let _never_read = laptop.hall.expect(2001);
        let mut bytes = vec![];
        Frame::Hello(br#"{"v":1,"device":"phone"}"#.to_vec()).write(&mut bytes);
        bad.iter().for_each(|f| f.write(&mut bytes));
        line.write_all(&bytes).await.unwrap();
        assert!(timeout(Duration::from_secs(2), laptop.task).await.expect("still open").unwrap().is_err());
    }
    // Another device inside a good TLS connection cannot happen, and is still refused
    let (mut line, b) = duplex(4096);
    let laptop = start(b, Side::Laptop, ["laptop", "phone"]);
    let mut bytes = vec![];
    Frame::Hello(br#"{"v":1,"device":"other"}"#.to_vec()).write(&mut bytes);
    line.write_all(&bytes).await.unwrap();
    assert!(laptop.task.await.unwrap().is_err());
}

/// The relay says that the phone is gone right behind its goodbye, which ends the permission.
#[tokio::test]
async fn a_goodbye_is_heard_even_if_the_phone_is_gone_at_once() {
    for _ in 0..20 {
        let (phone, laptop) = (Id::new(&rcgen::PKCS_ECDSA_P256_SHA256), Id::new(&rcgen::PKCS_ECDSA_P256_SHA256));
        let tls = server(laptop.0.clone(), laptop.key(), phone.0.clone()).unwrap();
        let desk = crate::desk::Desk::new("/nonexistent".into(), "phone".into());
        let config = crate::config::Config { host: String::new(), device: "phone".into() };
        let (news, heard) = mpsc::channel(2);
        let (near, far) = duplex(64 * 1024);
        let at = desk.clone();
        let carrier = tokio::spawn(async move { crate::receive(heard, &config, "laptop", tls, &at).await });
        news.send(crate::relay::News::Linked(far)).await.ok().unwrap();
        let connect = phone_tls(&phone, &laptop, &[&rustls::version::TLS13]);
        let line = connect.connect(ServerName::try_from("laptop").unwrap(), near).await.unwrap();
        let phone = start(line, Side::Phone, ["phone", "laptop"]);
        let mut state = desk.state.subscribe();
        timeout(Duration::from_secs(5), state.wait_for(|s| *s == "connected")).await.unwrap().unwrap();
        phone.asks.send(Ask::Bye("hung-up".into())).await.unwrap();
        let _ = phone.task.await;
        news.send(crate::relay::News::Alone).await.ok().unwrap();
        timeout(Duration::from_secs(2), desk.left.notified()).await.expect("the goodbye was lost");
        carrier.abort();
    }
}
