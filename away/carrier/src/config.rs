// SPDX-FileCopyrightText: 2027 Lebi
// SPDX-License-Identifier: GPL-2.0-only OR GPL-3.0-only OR LicenseRef-KDE-Accepted-GPL
//! What is kept on disk, in ~/.config/remote-it-up/away. See docs/away/protocol.md, section 2.
use rustls::pki_types::pem::PemObject;
use rustls::pki_types::{CertificateDer, PrivateKeyDer};
use serde::{Deserialize, Serialize};
use std::fs::{self, DirBuilder, OpenOptions};
use std::io::{Error, ErrorKind, Result, Write};
use std::os::unix::fs::{DirBuilderExt, OpenOptionsExt};
use std::path::{Path, PathBuf};

#[derive(Serialize, Deserialize, Clone, Default)]
pub struct Config {
    /// The relay's subdomain
    pub host: String,
    /// The phone's KDE Connect id. Empty until it was accepted here.
    #[serde(default)]
    pub device: String,
}

pub struct Folder {
    pub away: PathBuf,
    /// KDE Connect's own folder, with the pairing key
    pub pairing: PathBuf,
}

fn other(what: impl Into<String>) -> Error {
    Error::new(ErrorKind::Other, what.into())
}

impl Folder {
    pub fn find() -> Result<Folder> {
        let base = match std::env::var_os("XDG_CONFIG_HOME").filter(|v| !v.is_empty()) {
            Some(path) => PathBuf::from(path),
            None => PathBuf::from(std::env::var_os("HOME").ok_or_else(|| other("no HOME"))?).join(".config"),
        };
        Ok(Folder { away: base.join("remote-it-up/away"), pairing: base.join("kdeconnect") })
    }

    pub fn create(&self) -> Result<()> {
        DirBuilder::new().recursive(true).mode(0o700).create(&self.away)
    }

    pub fn config(&self) -> Result<Config> {
        Ok(serde_json::from_slice(&fs::read(self.away.join("config.json"))?)?)
    }

    pub fn save(&self, config: &Config) -> Result<()> {
        self.write("config.json", serde_json::to_string_pretty(config)?.as_bytes())
    }

    /// Readable by this user only, and never half written.
    pub fn write(&self, name: &str, content: &[u8]) -> Result<()> {
        let temporary = self.away.join(format!(".{name}.new"));
        let _ = fs::remove_file(&temporary);
        let mut file = OpenOptions::new().write(true).create_new(true).mode(0o600).open(&temporary)?;
        file.write_all(content)?;
        file.sync_all()?;
        fs::rename(temporary, self.away.join(name))
    }

    pub fn certificate(&self, name: &str) -> Result<CertificateDer<'static>> {
        read_certificate(&self.away.join(name))
    }

    pub fn key(&self) -> Result<PrivateKeyDer<'static>> {
        read_key(&self.away.join("laptop.key"))
    }

    pub fn own_pairing(&self) -> Result<(CertificateDer<'static>, PrivateKeyDer<'static>)> {
        Ok((read_certificate(&self.pairing.join("certificate.pem"))?, read_key(&self.pairing.join("privateKey.pem"))?))
    }
}

pub fn read_certificate(path: &Path) -> Result<CertificateDer<'static>> {
    CertificateDer::from_pem_file(path).map_err(|e| other(format!("{}: {e}", path.display())))
}

fn read_key(path: &Path) -> Result<PrivateKeyDer<'static>> {
    PrivateKeyDer::from_pem_file(path).map_err(|e| other(format!("{}: {e}", path.display())))
}
