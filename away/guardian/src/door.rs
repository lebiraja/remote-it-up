// SPDX-FileCopyrightText: 2027 Lebi
// SPDX-License-Identifier: GPL-2.0-only OR GPL-3.0-only OR LicenseRef-KDE-Accepted-GPL
use crate::{journal::Journal, plan::Relay};
use serde::Deserialize;
use std::{
    io,
    os::unix::fs::{FileTypeExt, PermissionsExt},
    path::Path,
};
use tokio::{
    io::{AsyncBufRead, AsyncBufReadExt, AsyncWriteExt, BufReader},
    net::{UnixListener, UnixStream},
    sync::mpsc,
    task::JoinSet,
    time::Instant,
};

const SOCKET: &str = "/run/remote-it-up-guardian.sock";
const MAX_LINE: usize = 1024;

#[derive(Debug, Deserialize, PartialEq, Eq)]
#[serde(rename_all = "lowercase")]
enum Request {
    Away(bool),
    Relay(Relay),
    Log(bool),
}

#[derive(Clone, Copy)]
pub enum Change {
    Away { peer: u64, on: bool },
    Relay(Relay),
    Closed(u64, Instant),
}

pub struct Door(UnixListener);

impl Door {
    pub fn bind() -> io::Result<Self> {
        let path = Path::new(SOCKET);
        if let Ok(meta) = path.symlink_metadata() {
            if meta.file_type().is_socket()
                && std::os::unix::net::UnixStream::connect(path)
                    .is_err_and(|err| err.raw_os_error() == Some(libc::ECONNREFUSED))
            {
                std::fs::remove_file(path)?;
            }
        }
        let door = Self(UnixListener::bind(path)?);
        std::fs::set_permissions(path, std::fs::Permissions::from_mode(0o666))?;
        Ok(door)
    }

    pub async fn run(self, uid: u32, tx: mpsc::Sender<Change>, journal: Journal) -> io::Result<()> {
        let mut clients = JoinSet::new();
        let mut peer = 0;
        loop {
            tokio::select! {
                stream = self.0.accept() => {
                    let (stream, _) = stream?;
                    if clients.len() >= 32 || !allowed(uid, || stream.peer_cred().map(|who| who.uid())) {
                        continue;
                    }
                    peer += 1;
                    let tx = tx.clone();
                    let journal = journal.clone();
                    clients.spawn(async move {
                        let _ = serve(stream, peer, &tx, journal).await;
                        let _ = tx.send(Change::Closed(peer, Instant::now())).await;
                    });
                }
                _ = clients.join_next(), if !clients.is_empty() => {}
            }
        }
    }
}

impl Drop for Door {
    fn drop(&mut self) {
        let _ = std::fs::remove_file(SOCKET);
    }
}

fn allowed(uid: u32, peer_uid: impl FnOnce() -> io::Result<u32>) -> bool {
    peer_uid().is_ok_and(|peer| peer == uid)
}

async fn request(reader: &mut (impl AsyncBufRead + Unpin)) -> io::Result<Option<Request>> {
    let mut line = Vec::new();
    loop {
        let buf = reader.fill_buf().await?;
        if buf.is_empty() && line.is_empty() {
            return Ok(None);
        }
        let newline = buf.iter().position(|byte| *byte == b'\n');
        let len = newline.unwrap_or(buf.len());
        if line.len() + len > MAX_LINE || buf.is_empty() {
            return Err(io::Error::new(io::ErrorKind::InvalidData, "invalid guardian line length"));
        }
        line.extend_from_slice(&buf[..len]);
        reader.consume(len + usize::from(newline.is_some()));
        if newline.is_some() {
            return Ok(Some(serde_json::from_slice(&line)?));
        }
    }
}

async fn serve(stream: UnixStream, peer: u64, tx: &mpsc::Sender<Change>, journal: Journal) -> io::Result<()> {
    let mut reader = BufReader::new(stream);
    while let Some(message) = request(&mut reader).await? {
        let change = match message {
            Request::Away(on) => Change::Away { peer, on },
            Request::Relay(relay) => Change::Relay(relay),
            Request::Log(true) => {
                reader.get_mut().write_all(&journal.reply()?).await?;
                continue;
            }
            Request::Log(false) => return Err(io::ErrorKind::InvalidData.into()),
        };
        if tx.send(change).await.is_err() {
            break;
        }
    }
    Ok(())
}

#[cfg(test)]
mod tests {
    use super::*;

    #[tokio::test]
    async fn bounds_lines_and_keeps_the_next_message() {
        let mut line = br#"{"away":true}"#.to_vec();
        line.resize(MAX_LINE, b' ');
        let mut long = line.clone();
        long.extend_from_slice(b" \n");
        assert!(request(&mut BufReader::with_capacity(17, long.as_slice())).await.is_err());

        line.extend_from_slice(b"\n{\"relay\":\"answers\"}\n");
        let mut reader = BufReader::with_capacity(17, line.as_slice());
        assert_eq!(request(&mut reader).await.unwrap(), Some(Request::Away(true)));
        assert_eq!(request(&mut reader).await.unwrap(), Some(Request::Relay(Relay::Answers)));
        assert_eq!(request(&mut reader).await.unwrap(), None);
    }

    #[test]
    fn checks_kernel_uid() {
        assert!(allowed(1000, || Ok(1000)));
        assert!(!allowed(1000, || Ok(1001)));
        assert!(!allowed(1000, || Err(io::ErrorKind::PermissionDenied.into())));
    }

    #[tokio::test]
    async fn rejects_broken_json_and_extra_fields() {
        for line in
            [b"{bad}\n".as_slice(), b"[]\n", b"{\"away\":true,\"network\":\"x\"}\n", b"{\"away\":true}"]
        {
            assert!(request(&mut BufReader::new(line)).await.is_err());
        }
    }
}
