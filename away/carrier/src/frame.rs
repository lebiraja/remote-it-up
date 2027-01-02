// SPDX-FileCopyrightText: 2027 Lebi
// SPDX-License-Identifier: GPL-2.0-only OR GPL-3.0-only OR LicenseRef-KDE-Accepted-GPL
//! The frames inside the sealed connection. See docs/away/protocol.md, section 1.
use std::io::{Error, ErrorKind, Result};
use tokio::io::{AsyncRead, AsyncReadExt};

pub const MAX_CONTENT: usize = 16 * 1024;
pub const WINDOW: u32 = 1024 * 1024;

pub const REFUSED: u8 = 1;
pub const BROKEN: u8 = 2;

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum Kind {
    Link,
    Live,
    Bulk,
}

impl Kind {
    pub fn named(name: &str) -> Option<Kind> {
        match name {
            "live" => Some(Kind::Live),
            "bulk" => Some(Kind::Bulk),
            _ => None,
        }
    }
}

#[derive(Debug, PartialEq, Eq)]
pub enum Frame {
    Hello(Vec<u8>),
    Open(u32, u16, Kind),
    Data(u32, Vec<u8>),
    Credit(u32, u32),
    Fin(u32),
    Reset(u32, u8),
    Ping([u8; 8]),
    Pong([u8; 8]),
    Bye(Vec<u8>),
}

pub fn bad(what: &'static str) -> Error {
    Error::new(ErrorKind::InvalidData, what)
}

impl Frame {
    pub fn write(&self, out: &mut Vec<u8>) {
        let (kind, stream, content): (u8, u32, Vec<u8>) = match self {
            Frame::Hello(json) => (1, 0, json.clone()),
            Frame::Open(s, port, kind) => (2, *s, [&port.to_be_bytes()[..], &[*kind as u8]].concat()),
            Frame::Data(s, bytes) => {
                head(out, 3, *s, bytes.len());
                out.extend_from_slice(bytes);
                return;
            }
            Frame::Credit(s, n) => (4, *s, n.to_be_bytes().to_vec()),
            Frame::Fin(s) => (5, *s, vec![]),
            Frame::Reset(s, why) => (6, *s, vec![*why]),
            Frame::Ping(b) => (7, 0, b.to_vec()),
            Frame::Pong(b) => (8, 0, b.to_vec()),
            Frame::Bye(json) => (9, 0, json.clone()),
        };
        head(out, kind, stream, content.len());
        out.extend_from_slice(&content);
    }

    pub async fn read<R: AsyncRead + Unpin>(from: &mut R) -> Result<Frame> {
        let mut h = [0u8; 8];
        from.read_exact(&mut h).await?;
        let length = u16::from_be_bytes([h[2], h[3]]) as usize;
        let stream = u32::from_be_bytes([h[4], h[5], h[6], h[7]]);
        if length > MAX_CONTENT || h[1] != 0 {
            return Err(bad("frame header"));
        }
        let mut content = vec![0u8; length];
        from.read_exact(&mut content).await?;
        Frame::parse(h[0], stream, content)
    }

    fn parse(kind: u8, stream: u32, content: Vec<u8>) -> Result<Frame> {
        let own = matches!(kind, 1 | 7 | 8 | 9); // about the connection itself
        if own != (stream == 0) {
            return Err(bad("stream number"));
        }
        let eight = |c: &[u8]| <[u8; 8]>::try_from(c).map_err(|_| bad("ping length"));
        Ok(match (kind, content.len()) {
            (1, _) => Frame::Hello(content),
            (2, 3) => {
                let port = u16::from_be_bytes([content[0], content[1]]);
                let kind = match content[2] {
                    0 => Kind::Link,
                    1 => Kind::Live,
                    2 => Kind::Bulk,
                    _ => return Err(bad("stream kind")),
                };
                if (kind == Kind::Link) != (port == 0) {
                    return Err(bad("port"));
                }
                Frame::Open(stream, port, kind)
            }
            (3, 1..) => Frame::Data(stream, content),
            (4, 4) => Frame::Credit(stream, u32::from_be_bytes([content[0], content[1], content[2], content[3]])),
            (5, 0) => Frame::Fin(stream),
            (6, 1) => Frame::Reset(stream, content[0]),
            (7, 8) => Frame::Ping(eight(&content)?),
            (8, 8) => Frame::Pong(eight(&content)?),
            (9, _) => Frame::Bye(content),
            _ => return Err(bad("frame type or length")),
        })
    }
}

fn head(out: &mut Vec<u8>, kind: u8, stream: u32, length: usize) {
    debug_assert!(length <= MAX_CONTENT);
    out.extend_from_slice(&[kind, 0]);
    out.extend_from_slice(&(length as u16).to_be_bytes());
    out.extend_from_slice(&stream.to_be_bytes());
}

#[cfg(test)]
mod tests {
    use super::*;

    async fn again(bytes: &[u8]) -> Result<Frame> {
        Frame::read(&mut &bytes[..]).await
    }

    #[tokio::test]
    async fn every_frame_survives_the_trip() {
        for frame in [
            Frame::Hello(b"{}".to_vec()),
            Frame::Open(1, 0, Kind::Link),
            Frame::Open(2, 1740, Kind::Bulk),
            Frame::Data(3, vec![7; MAX_CONTENT]),
            Frame::Credit(3, 70000),
            Frame::Fin(3),
            Frame::Reset(3, REFUSED),
            Frame::Ping([1; 8]),
            Frame::Pong([2; 8]),
            Frame::Bye(b"{}".to_vec()),
        ] {
            let mut bytes = vec![];
            frame.write(&mut bytes);
            assert_eq!(again(&bytes).await.unwrap(), frame);
        }
    }

    #[tokio::test]
    async fn broken_frames_are_refused() {
        for bytes in [
            &[3, 0, 0x40, 1, 0, 0, 0, 1][..],      // longer than allowed
            &[3, 0, 0, 0, 0, 0, 0, 1],             // empty data
            &[3, 1, 0, 1, 0, 0, 0, 1, 9],          // second byte
            &[3, 0, 0, 1, 0, 0, 0, 0, 9],          // data without a stream
            &[7, 0, 0, 8, 0, 0, 0, 1, 1, 1, 1, 1, 1, 1, 1, 1], // ping on a stream
            &[2, 0, 0, 3, 0, 0, 0, 1, 0, 0, 2],    // port 0 that is not the link
            &[2, 0, 0, 3, 0, 0, 0, 1, 0, 22, 0],   // a port as link
            &[2, 0, 0, 3, 0, 0, 0, 1, 0, 22, 3],   // unknown kind
            &[10, 0, 0, 0, 0, 0, 0, 1],            // unknown type
        ] {
            assert!(again(bytes).await.is_err(), "{bytes:?}");
        }
    }
}
