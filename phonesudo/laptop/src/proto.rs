// SPDX-FileCopyrightText: 2026 Lebi
// SPDX-License-Identifier: GPL-2.0-only OR GPL-3.0-only OR LicenseRef-KDE-Accepted-GPL
//! Wire protocol, shared shape with the Android app (Protocol.kt).
//!
//! phone -> laptop : 16 random bytes ("hello"), fresh per connection
//! then frames     : u32 BE length || 12 byte IV || AES-256-GCM(json)
//! AAD             : "phonesudo/1/" + direction + frame index + hello
//!
//! The hello in the AAD stops recorded frames from being replayed at the phone.
//! An approval is an ECDSA P-256 signature over SIGN_PREFIX + the exact request
//! bytes, which contain a fresh nonce, so it is valid for one request only.
use aes_gcm::{aead::{Aead, Payload}, Aes256Gcm, KeyInit, Nonce};
use p256::ecdsa::{signature::Verifier, Signature, VerifyingKey};
use std::io::{self, Read, Write};
use std::net::{Shutdown, TcpStream};
use std::os::unix::net::UnixStream;
use std::time::Duration;

pub const SIGN_PREFIX: &[u8] = b"phonesudo-approve-v1\0";
const MAX_FRAME: usize = 64 * 1024;

pub fn random<const N: usize>() -> [u8; N] {
    let mut b = [0u8; N];
    getrandom::getrandom(&mut b).expect("no system randomness");
    b
}

fn bad(msg: &str) -> io::Error {
    io::Error::new(io::ErrorKind::InvalidData, msg)
}

/// How the phone is reached. Neither route is trusted: see the module comment.
pub enum Link {
    /// Straight to the phone over the local network or a cable.
    Direct(TcpStream),
    /// Through kdeconnectd, which has a Wi-Fi or Bluetooth link to the phone.
    Daemon(UnixStream),
}

impl Link {
    pub fn set_timeouts(&self, read: Duration, write: Duration) -> io::Result<()> {
        match self {
            Link::Direct(s) => s.set_read_timeout(Some(read)).and_then(|_| s.set_write_timeout(Some(write))),
            Link::Daemon(s) => s.set_read_timeout(Some(read)).and_then(|_| s.set_write_timeout(Some(write))),
        }
    }
    pub fn try_clone(&self) -> io::Result<Link> {
        Ok(match self {
            Link::Direct(s) => Link::Direct(s.try_clone()?),
            Link::Daemon(s) => Link::Daemon(s.try_clone()?),
        })
    }
    pub fn hang_up(&self) {
        let _ = match self {
            Link::Direct(s) => s.shutdown(Shutdown::Both),
            Link::Daemon(s) => s.shutdown(Shutdown::Both),
        };
    }
    fn read_exact(&mut self, b: &mut [u8]) -> io::Result<()> {
        match self {
            Link::Direct(s) => s.read_exact(b),
            Link::Daemon(s) => s.read_exact(b),
        }
    }
    fn write_all(&mut self, b: &[u8]) -> io::Result<()> {
        match self {
            Link::Direct(s) => s.write_all(b),
            Link::Daemon(s) => s.write_all(b),
        }
    }
}

pub struct Channel {
    pub stream: Link,
    cipher: Aes256Gcm,
    hello: [u8; 16],
    sent: u32,
    received: u32,
    out_dir: u8,
    in_dir: u8,
}

impl Channel {
    /// Laptop side: read the phone's hello.
    pub fn connect(mut stream: Link, key: &[u8; 32]) -> io::Result<Self> {
        let mut hello = [0u8; 16];
        stream.read_exact(&mut hello)?;
        Ok(Self::new(stream, key, hello, b'L', b'P'))
    }

    pub fn new(stream: Link, key: &[u8; 32], hello: [u8; 16], out_dir: u8, in_dir: u8) -> Self {
        Channel { stream, cipher: Aes256Gcm::new(key.into()), hello, sent: 0, received: 0, out_dir, in_dir }
    }

    fn aad(&self, dir: u8, index: u32) -> Vec<u8> {
        let mut a = b"phonesudo/1/".to_vec();
        a.push(dir);
        a.extend(index.to_be_bytes());
        a.extend(self.hello);
        a
    }

    pub fn send(&mut self, plain: &[u8]) -> io::Result<()> {
        let iv: [u8; 12] = random();
        let aad = self.aad(self.out_dir, self.sent);
        let ct = self.cipher.encrypt(Nonce::from_slice(&iv), Payload { msg: plain, aad: &aad })
            .map_err(|_| bad("encrypt"))?;
        self.sent += 1;
        let mut frame = ((iv.len() + ct.len()) as u32).to_be_bytes().to_vec();
        frame.extend(iv);
        frame.extend(ct);
        self.stream.write_all(&frame)
    }

    pub fn recv(&mut self) -> io::Result<Vec<u8>> {
        let mut len = [0u8; 4];
        self.stream.read_exact(&mut len)?;
        let len = u32::from_be_bytes(len) as usize;
        if !(28..=MAX_FRAME).contains(&len) {
            return Err(bad("frame length"));
        }
        let mut body = vec![0u8; len];
        self.stream.read_exact(&mut body)?;
        let aad = self.aad(self.in_dir, self.received);
        let plain = self.cipher.decrypt(Nonce::from_slice(&body[..12]), Payload { msg: &body[12..], aad: &aad })
            .map_err(|_| bad("not our phone"))?;
        self.received += 1;
        Ok(plain)
    }
}

pub fn verify_approval(key: &VerifyingKey, request: &[u8], der_sig: &[u8]) -> bool {
    let Ok(sig) = Signature::from_der(der_sig) else { return false };
    key.verify(&[SIGN_PREFIX, request].concat(), &sig).is_ok()
}
