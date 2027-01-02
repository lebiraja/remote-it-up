// SPDX-FileCopyrightText: 2027 Lebi
// SPDX-License-Identifier: GPL-2.0-only OR GPL-3.0-only OR LicenseRef-KDE-Accepted-GPL
//! Tells the guardian whether the relay answers, if there is one. It knows only that.
use std::time::Duration;
use tokio::io::AsyncWriteExt;
use tokio::net::UnixStream;
use tokio::sync::watch;
use tokio::time::{sleep, timeout};

const SOCKET: &str = "/run/remote-it-up-guardian.sock";

pub async fn inform(mut state: watch::Receiver<&'static str>) {
    loop {
        if let Ok(mut guardian) = UnixStream::connect(SOCKET).await {
            let mut told = None;
            let mut ok = guardian.write_all(b"{\"away\":true}\n").await.is_ok();
            while ok {
                let answers = matches!(*state.borrow_and_update(), "waiting" | "connected" | "refused" | "limit");
                // A short break is normal and heals by itself
                if !answers && timeout(Duration::from_secs(5), state.changed()).await.is_ok() {
                    continue;
                }
                if told != Some(answers) {
                    let word = if answers { "answers" } else { "silent" };
                    ok = guardian.write_all(format!("{{\"relay\":\"{word}\"}}\n").as_bytes()).await.is_ok();
                    told = Some(answers);
                }
                if ok && state.changed().await.is_err() {
                    return;
                }
            }
        }
        sleep(Duration::from_secs(60)).await;
    }
}
