// SPDX-FileCopyrightText: 2027 Lebi
// SPDX-License-Identifier: GPL-2.0-only OR GPL-3.0-only OR LicenseRef-KDE-Accepted-GPL
use serde::{Deserialize, Serialize};
use std::{
    collections::VecDeque,
    fs::{self, OpenOptions},
    io::{self, Write},
    os::unix::fs::OpenOptionsExt,
    sync::{Arc, Mutex},
    time::{SystemTime, UNIX_EPOCH},
};

const PATH: &str = "/var/lib/remote-it-up/guardian.log";
const TEMP: &str = "/var/lib/remote-it-up/guardian.log.tmp";
const LIMIT: usize = 200;

#[derive(Deserialize, Serialize)]
struct Note {
    time: u64,
    code: String,
    text: String,
}

#[derive(Clone)]
pub struct Journal(Arc<Mutex<VecDeque<Note>>>);

impl Journal {
    pub fn open() -> io::Result<Self> {
        let text = match fs::read_to_string(PATH) {
            Ok(text) => text,
            Err(err) if err.kind() == io::ErrorKind::NotFound => String::new(),
            Err(err) => return Err(err),
        };
        let mut notes: VecDeque<_> =
            text.lines().rev().filter_map(|line| serde_json::from_str(line).ok()).take(LIMIT).collect();
        notes.make_contiguous().reverse();
        Ok(Self(Arc::new(Mutex::new(notes))))
    }

    pub fn note(&self, code: &str, text: &str) {
        let mut notes = self.0.lock().unwrap();
        if notes.len() == LIMIT {
            notes.pop_front();
        }
        notes.push_back(Note {
            time: SystemTime::now().duration_since(UNIX_EPOCH).unwrap_or_default().as_secs(),
            code: code.into(),
            text: text.into(),
        });
        if write_notes(&notes).is_err() {
            eprintln!("guardian: cannot update the recovery log");
        }
    }

    pub fn reply(&self) -> io::Result<Vec<u8>> {
        #[derive(Serialize)]
        struct Reply<'a> {
            log: &'a VecDeque<Note>,
        }
        let mut reply = serde_json::to_vec(&Reply { log: &self.0.lock().unwrap() })?;
        reply.push(b'\n');
        Ok(reply)
    }
}

fn write_notes(notes: &VecDeque<Note>) -> io::Result<()> {
    let mut file = OpenOptions::new()
        .write(true)
        .create(true)
        .truncate(true)
        .mode(0o600)
        .custom_flags(libc::O_NOFOLLOW)
        .open(TEMP)?;
    for note in notes {
        serde_json::to_writer(&mut file, note)?;
        file.write_all(b"\n")?;
    }
    fs::rename(TEMP, PATH)
}
