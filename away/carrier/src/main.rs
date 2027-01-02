// SPDX-FileCopyrightText: 2027 Lebi
// SPDX-License-Identifier: GPL-2.0-only OR GPL-3.0-only OR LicenseRef-KDE-Accepted-GPL
//! The laptop's carrier: keeps its seat at the relay while Away is on. See docs/away/.
mod config;
mod desk;
mod frame;
mod guardian;
mod mux;
mod relay;
mod seal;
#[cfg(test)]
mod tests;

use config::{Config, Folder};
use desk::Desk;
use mux::{Meter, Side};
use relay::{News, Trouble};
use std::io::{Error, ErrorKind, Result};
use std::sync::Arc;
use std::time::Duration;
use tokio::sync::mpsc;
use tokio::task::JoinHandle;
use tokio::time::{sleep, timeout};
use tokio_rustls::TlsAcceptor;

fn main() {
    let words: Vec<String> = std::env::args().skip(1).collect();
    let words: Vec<&str> = words.iter().map(String::as_str).collect();
    let end = Folder::find().and_then(|folder| match words[..] {
        ["setup", host] => setup(&folder, host),
        ["import", laptop, phone] => import(&folder, laptop, phone),
        ["fingerprints"] => fingerprints(&folder),
        ["run"] => tokio::runtime::Builder::new_current_thread().enable_all().build()?.block_on(run(folder)),
        _ => Err(Error::new(ErrorKind::InvalidInput, "usage: remote-it-up-away setup <subdomain> | import <laptop.pem> <phone.pem> | fingerprints | run")),
    });
    if let Err(e) = end {
        eprintln!("remote-it-up-away: {e}");
        std::process::exit(1);
    }
}

/// Makes this laptop's key for the relay's door and the request that Lebi signs at Cloudflare.
fn setup(folder: &Folder, host: &str) -> Result<()> {
    let fine = host.len() <= 253
        && host.contains('.')
        && host.split('.').all(|part| !part.is_empty() && part.chars().all(|c| c.is_ascii_lowercase() || c.is_ascii_digit() || c == '-'));
    if !fine {
        return Err(Error::new(ErrorKind::InvalidInput, "the subdomain looks like link.example.com, without https://"));
    }
    folder.create()?;
    let device = folder.config().map(|c| c.device).unwrap_or_default();
    if folder.key().is_err() {
        let key = rcgen::KeyPair::generate().map_err(other)?;
        let mut params = rcgen::CertificateParams::new(vec![]).map_err(other)?;
        params.distinguished_name = rcgen::DistinguishedName::new();
        params.distinguished_name.push(rcgen::DnType::CommonName, "remote-it-up laptop");
        let request = params.serialize_request(&key).map_err(other)?.pem().map_err(other)?;
        folder.write("laptop.csr", request.as_bytes())?;
        folder.write("laptop.key", key.serialize_pem().as_bytes())?;
    }
    folder.save(&Config { host: host.into(), device })?;
    println!("Request to sign: {}", folder.away.join("laptop.csr").display());
    Ok(())
}

/// Takes the two certificates that Cloudflare made.
fn import(folder: &Folder, laptop: &str, phone: &str) -> Result<()> {
    let (ours, theirs) = (config::read_certificate(laptop.as_ref())?, config::read_certificate(phone.as_ref())?);
    let key = rustls::crypto::aws_lc_rs::sign::any_supported_type(&folder.key()?).map_err(other)?;
    rustls::sign::CertifiedKey::new(vec![ours.clone()], key)
        .keys_match()
        .map_err(|_| Error::new(ErrorKind::InvalidInput, "the first certificate does not belong to this laptop's key"))?;
    if ours == theirs {
        return Err(Error::new(ErrorKind::InvalidInput, "both certificates are the same"));
    }
    folder.write("laptop.pem", &std::fs::read(laptop)?)?;
    folder.write("phone.pem", &std::fs::read(phone)?)?;
    println!("Done. Bring the phone near, it fetches its own.");
    Ok(())
}

/// What the relay needs to know both by. Goes straight into `wrangler secret put`, see docs/away/setup.md.
fn fingerprints(folder: &Folder) -> Result<()> {
    for (name, file) in [("PHONE_CERT", "phone.pem"), ("LAPTOP_CERT", "laptop.pem")] {
        let hash = aws_lc_rs::digest::digest(&aws_lc_rs::digest::SHA256, &folder.certificate(file)?);
        println!("{name} {}", hash.as_ref().iter().map(|b| format!("{b:02x}")).collect::<String>());
    }
    Ok(())
}

fn other(e: impl std::fmt::Display) -> Error {
    Error::new(ErrorKind::Other, e.to_string())
}

async fn run(folder: Folder) -> Result<()> {
    let config = folder.config()?;
    if config.device.is_empty() {
        return Err(other("no phone was accepted yet"));
    }
    let (own, key) = folder.own_pairing()?;
    let own_id = common_name(&folder)?;
    let tls = seal::server(own, key, folder.certificate("pairing.pem")?).map_err(other)?;
    let socket = desk::socket().ok_or_else(|| other("no XDG_RUNTIME_DIR"))?;
    let desk = Desk::new(socket, config.device.clone());
    tokio::spawn(desk.clone().talk());
    tokio::spawn(guardian::inform(desk.state.subscribe()));
    tokio::select! {
        end = keep_seat(&folder, &config, &own_id, tls, &desk) => end,
        _ = desk.stop.notified() => Ok(()),
        _ = tokio::signal::ctrl_c() => Ok(()),
    }
}

/// kdeconnectd wrote it beside the pairing certificate when the phone was accepted.
fn common_name(folder: &Folder) -> Result<String> {
    let id = std::fs::read_to_string(folder.away.join("own-id"))?.trim().to_string();
    if id.is_empty() { Err(other("own-id is empty")) } else { Ok(id) }
}

async fn keep_seat(folder: &Folder, config: &Config, own_id: &str, tls: Arc<rustls::ServerConfig>, desk: &Arc<Desk>) -> Result<()> {
    let mut wait = 1u64;
    loop {
        let pause = match relay::sit(folder, config).await {
            Ok(seat) => {
                desk.state.send_replace("waiting");
                let (news, heard) = mpsc::channel(2);
                let began = tokio::time::Instant::now();
                let end = tokio::select! {
                    end = relay::serve(seat, news, desk.retry.clone()) => end,
                    _ = receive(heard, config, own_id, tls.clone(), desk) => Ok(false),
                };
                desk.end();
                if let Err(e) = &end {
                    eprintln!("line lost: {e}");
                }
                if began.elapsed() > Duration::from_secs(60) {
                    wait = 1;
                }
                // Two carriers that push each other out would do so for ever
                let pause = if let Ok(true) = end { wait.max(30) } else { wait };
                desk.state.send_replace("connecting");
                pause
            }
            Err(Trouble::Refused) => {
                desk.state.send_replace("refused");
                600
            }
            Err(Trouble::Limit) => {
                desk.state.send_replace("limit");
                1800
            }
            Err(Trouble::Io(e)) => {
                eprintln!("no line: {e}");
                desk.state.send_replace("offline");
                wait
            }
        };
        wait = (wait * 2).min(60);
        let jitter = getrandom::u32().unwrap_or(0) % 500;
        tokio::select! {
            _ = sleep(Duration::from_millis(pause * 1000 + jitter as u64)) => {}
            _ = desk.retry.notified() => wait = 1,
        }
    }
}

/// One connection with the phone at a time. A newer link ends the one before.
async fn receive(mut news: mpsc::Receiver<News>, config: &Config, own_id: &str, tls: Arc<rustls::ServerConfig>, desk: &Arc<Desk>) {
    let mut running: Option<Running> = None;
    while let Some(event) = news.recv().await {
        if let Some(mut old) = running.take() {
            // The relay tells at once that the phone is gone. Its goodbye may still be on the way through the seal.
            let _ = timeout(LAST_WORDS, &mut old.0).await;
        }
        desk.end();
        desk.state.send_replace("waiting");
        if let News::Linked(line) = event {
            let (own_id, device, tls, desk) = (own_id.to_string(), config.device.clone(), tls.clone(), desk.clone());
            running = Some(Running(tokio::spawn(async move {
                let end = async {
                    let sealed = timeout(Duration::from_secs(15), TlsAcceptor::from(tls).accept(line)).await.map_err(|_| other("the phone said nothing"))??;
                    if sealed.get_ref().1.alpn_protocol() != Some(seal::PROTOCOL) {
                        return Err(other("another protocol"));
                    }
                    let (asks, asked) = mpsc::channel(16);
                    let meter = Arc::new(Meter::default());
                    desk.begin(asks, meter.clone());
                    mux::run(sealed, Side::Laptop, &own_id, &device, desk.clone(), asked, meter, || {
                        desk.state.send_replace("connected");
                    })
                    .await
                }
                .await;
                desk.end();
                desk.state.send_replace("waiting");
                match end {
                    Ok(Some(_)) => desk.left.notify_one(),
                    Ok(None) => {}
                    Err(e) => eprintln!("connection ended: {e}"),
                }
            })));
        }
    }
}

/// To read what had arrived before the phone went
const LAST_WORDS: Duration = Duration::from_millis(500);

struct Running(JoinHandle<()>);

impl Drop for Running {
    fn drop(&mut self) {
        self.0.abort();
    }
}
