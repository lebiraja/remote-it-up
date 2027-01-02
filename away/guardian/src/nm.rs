// SPDX-FileCopyrightText: 2027 Lebi
// SPDX-License-Identifier: GPL-2.0-only OR GPL-3.0-only OR LicenseRef-KDE-Accepted-GPL
use crate::plan::{Action, Event, Internet, Reason, Wifi};
use std::{
    collections::HashMap,
    io,
    path::Path,
    pin::Pin,
    process::{Command, Stdio},
    time::Duration,
};
use zbus::{
    export::futures_core::Stream,
    message::Type,
    proxy::{Builder, CacheProperties},
    zvariant::{ObjectPath, OwnedObjectPath, OwnedValue},
    Connection, MatchRule, Message, MessageStream, Proxy,
};

const NM: &str = "org.freedesktop.NetworkManager";
const ROOT: &str = "/org/freedesktop/NetworkManager";
const DEVICE: &str = "org.freedesktop.NetworkManager.Device";
const ACTIVE: &str = "org.freedesktop.NetworkManager.Connection.Active";
const WIRELESS: &str = "org.freedesktop.NetworkManager.Device.Wireless";
const AP: &str = "org.freedesktop.NetworkManager.AccessPoint";
const SETTINGS: &str = "org.freedesktop.NetworkManager.Settings";
const PROFILE: &str = "org.freedesktop.NetworkManager.Settings.Connection";
const PROPERTIES: &str = "org.freedesktop.DBus.Properties";

#[derive(Clone)]
pub struct Nm {
    bus: Connection,
    owner: Option<String>,
    device: Option<OwnedObjectPath>,
    iface: Option<String>,
    profile: Option<OwnedObjectPath>,
    ssid: Vec<u8>,
}

impl Nm {
    pub async fn open() -> zbus::Result<(Self, MessageStream, MessageStream)> {
        // Keep signal queues from holding up replies to recovery calls.
        let monitor = Connection::system().await?;
        let bus =
            zbus::connection::Builder::system()?.method_timeout(Duration::from_secs(25)).build().await?;
        let signals = MatchRule::builder().msg_type(Type::Signal).sender(NM)?.path_namespace(ROOT)?.build();
        let owner = MatchRule::builder()
            .msg_type(Type::Signal)
            .sender("org.freedesktop.DBus")?
            .interface("org.freedesktop.DBus")?
            .member("NameOwnerChanged")?
            .add_arg(NM)?
            .build();
        let signals = MessageStream::for_match_rule(signals, &monitor, Some(128)).await?;
        let owner = MessageStream::for_match_rule(owner, &monitor, None).await?;
        let dbus = zbus::fdo::DBusProxy::new(&bus).await?;
        let name = dbus.get_name_owner(NM.try_into()?).await.ok().map(|name| name.to_string());
        Ok((
            Self { bus, owner: name, device: None, iface: None, profile: None, ssid: Vec::new() },
            signals,
            owner,
        ))
    }

    async fn proxy<'a>(&self, path: &'a str, iface: &'a str) -> zbus::Result<Proxy<'a>> {
        Builder::new(&self.bus)
            .destination(NM)?
            .path(path)?
            .interface(iface)?
            .cache_properties(CacheProperties::No)
            .build()
            .await
    }

    pub fn owner_changed(&mut self, message: &Message) -> bool {
        if !message.header().sender().is_some_and(|name| name.as_str() == "org.freedesktop.DBus") {
            return false;
        }
        let Ok((_, _, new)) = message.body().deserialize::<(String, String, String)>() else {
            return false;
        };
        self.owner = (!new.is_empty()).then_some(new);
        self.device = None;
        self.profile = None;
        self.ssid.clear();
        true
    }

    pub fn is_from_nm(&self, message: &Message) -> bool {
        message.header().sender().is_some_and(|sender| self.owner.as_deref() == Some(sender.as_str()))
    }

    pub fn profile_updated(&mut self, message: &Message) -> bool {
        let header = message.header();
        if header.interface().is_some_and(|i| i == PROFILE)
            && header.member().is_some_and(|m| m == "Updated")
            && header.path().map(|p| p.as_str()) == self.profile.as_ref().map(|p| p.as_str())
        {
            self.profile = None;
            self.ssid.clear();
            true
        } else {
            false
        }
    }

    pub fn observe(&self, message: &Message) -> Option<Reason> {
        let header = message.header();
        let (path, iface, member) = (header.path()?, header.interface()?, header.member()?);
        let first_device = self.device.as_ref().is_some_and(|device| path.as_str() == device.as_str());
        match (iface.as_str(), member.as_str()) {
            (NM, "StateChanged" | "DeviceAdded" | "DeviceRemoved") => Some(Reason::Other),
            (DEVICE, "StateChanged") if first_device => {
                let (state, _, reason): (u32, u32, u32) = message.body().deserialize().ok()?;
                Some(state_reason(state, reason))
            }
            (WIRELESS, "AccessPointAdded" | "AccessPointRemoved") if first_device => Some(Reason::Other),
            (SETTINGS, "NewConnection" | "ConnectionRemoved") | (PROFILE, "Updated") => Some(Reason::Other),
            (PROPERTIES, "PropertiesChanged") => {
                let (interface, changed, invalidated): (String, HashMap<String, OwnedValue>, Vec<String>) =
                    message.body().deserialize().ok()?;
                let affects =
                    |name: &str| changed.contains_key(name) || invalidated.iter().any(|p| p == name);
                match interface.as_str() {
                    NM if affects("Connectivity") || affects("Devices") => Some(Reason::Other),
                    DEVICE if first_device && (affects("ActiveConnection") || affects("State")) => {
                        Some(Reason::Other)
                    }
                    WIRELESS if first_device && affects("LastScan") => Some(Reason::Other),
                    AP if affects("Ssid") => Some(Reason::Other),
                    _ => None,
                }
            }
            _ => None,
        }
    }

    pub async fn snapshot(&mut self, uuid: &str, signal_reason: Reason) -> zbus::Result<Vec<Event>> {
        if self.owner.is_none() {
            return Ok(vec![
                Event::Internet(Internet::Unknown),
                Event::Wifi(Wifi::Gone { reason: signal_reason }),
            ]);
        }
        let nm = self.proxy(ROOT, NM).await?;
        let internet = nm.get_property::<u32>("Connectivity").await?;
        let mut events = vec![Event::Internet(connectivity(internet))];
        let paths: Vec<OwnedObjectPath> = nm.get_property("Devices").await?;
        self.device = None;
        for path in paths {
            let device = self.proxy(path.as_str(), DEVICE).await?;
            if device.get_property::<u32>("DeviceType").await.ok() == Some(2) {
                self.device = Some(path);
                break;
            }
        }
        let mut wifi = Wifi::Gone { reason: signal_reason };
        if let Some(path) = self.device.as_ref() {
            let device = self.proxy(path.as_str(), DEVICE).await?;
            if let Ok(iface) = device.get_property("Interface").await {
                self.iface = Some(iface);
            }
            let (state, reason): (u32, u32) = device.get_property("StateReason").await?;
            if state == 100 {
                let active: OwnedObjectPath = device.get_property("ActiveConnection").await?;
                if active.as_str() != "/" {
                    let uuid = self.proxy(active.as_str(), ACTIVE).await?.get_property("Uuid").await?;
                    wifi = Wifi::Joined { uuid };
                }
            } else if state_reason(state, reason) == Reason::Rejected {
                wifi = Wifi::Gone { reason: Reason::Rejected };
            }
        }
        if let Ok(Some(visible)) = tokio::time::timeout(Duration::from_secs(2), self.visible(uuid)).await {
            events.push(Event::Visible(visible));
        }
        events.push(Event::Wifi(wifi));
        Ok(events)
    }

    async fn saved_profile(&self, uuid: &str) -> zbus::Result<OwnedObjectPath> {
        self.proxy("/org/freedesktop/NetworkManager/Settings", SETTINGS)
            .await?
            .call("GetConnectionByUuid", &(uuid,))
            .await
    }

    async fn visible(&mut self, uuid: &str) -> Option<bool> {
        let device = self.device.clone()?;
        let Ok(profile) = self.saved_profile(uuid).await else {
            return Some(false);
        };
        if self.profile.as_ref() != Some(&profile) {
            type Settings = HashMap<String, HashMap<String, OwnedValue>>;
            let proxy = self.proxy(profile.as_str(), PROFILE).await.ok()?;
            let settings: Settings = proxy.call("GetSettings", &()).await.ok()?;
            let ssid = settings.get("802-11-wireless")?.get("ssid")?.try_clone().ok()?;
            self.ssid = Vec::try_from(ssid).ok()?;
            self.profile = Some(profile);
        }
        let wireless = self.proxy(device.as_str(), WIRELESS).await.ok()?;
        let access_points: Vec<OwnedObjectPath> = wireless.get_property("AccessPoints").await.ok()?;
        if access_points.is_empty() && wireless.get_property::<i64>("LastScan").await.ok()? < 0 {
            return None;
        }
        for path in access_points {
            let ap = self.proxy(path.as_str(), AP).await.ok()?;
            if ap.get_property::<Vec<u8>>("Ssid").await.is_ok_and(|ssid| ssid == self.ssid) {
                return Some(true);
            }
        }
        Some(false)
    }

    pub async fn check_internet(&self) -> zbus::Result<()> {
        let _: u32 = self.proxy(ROOT, NM).await?.call("CheckConnectivity", &()).await?;
        Ok(())
    }

    pub async fn recovery(
        &self,
        action: Action,
        uuid: &str,
    ) -> Result<(), Box<dyn std::error::Error + Send + Sync>> {
        match action {
            Action::Connect => {
                let path = self.device.as_ref().ok_or("no Wi-Fi device")?;
                let device = self.proxy(path.as_str(), DEVICE).await?;
                let state: u32 = device.get_property("State").await?;
                if (40..100).contains(&state) && state != 60 {
                    return Ok(());
                }
                let profile = self.saved_profile(uuid).await?;
                let nm = self.proxy(ROOT, NM).await?;
                let _: OwnedObjectPath =
                    nm.call("ActivateConnection", &(&profile, path, ObjectPath::try_from("/")?)).await?;
            }
            Action::WifiOffOn => {
                let nm = self.proxy(ROOT, NM).await?;
                let off = nm.set_property("WirelessEnabled", false).await;
                tokio::time::sleep(Duration::from_secs(3)).await;
                nm.set_property("WirelessEnabled", true).await?;
                off?;
            }
            Action::RestartNetworkManager => {
                let manager = Proxy::new(
                    &self.bus,
                    "org.freedesktop.systemd1",
                    "/org/freedesktop/systemd1",
                    "org.freedesktop.systemd1.Manager",
                )
                .await?;
                let _: OwnedObjectPath =
                    manager.call("RestartUnit", &("NetworkManager.service", "replace")).await?;
            }
            Action::ReloadDriver => {
                let iface = self.iface.clone().ok_or("no Wi-Fi interface")?;
                tokio::task::spawn_blocking(move || reload_driver(&iface)).await??;
            }
            Action::CheckInternet | Action::Note(..) => unreachable!(),
        }
        Ok(())
    }
}

pub async fn signal(stream: &mut MessageStream) -> zbus::Result<Message> {
    std::future::poll_fn(|cx| Pin::new(&mut *stream).poll_next(cx))
        .await
        .ok_or(zbus::Error::Failure("system bus signal stream ended".into()))?
}

fn connectivity(value: u32) -> Internet {
    match value {
        1 => Internet::None,
        2 => Internet::Portal,
        3 => Internet::Limited,
        4 => Internet::Full,
        _ => Internet::Unknown,
    }
}

fn state_reason(state: u32, reason: u32) -> Reason {
    // NM asks for credentials again after a supplicant rejection.
    if (state, reason) == (60, 8) || (state, reason) == (120, 7) {
        Reason::Rejected
    } else {
        Reason::Other
    }
}

/// The driver of this interface with the modules that sit on top of it first, as they have to go first.
/// On Intel cards iwlmvm holds iwlwifi.
fn driver_modules(sys: &Path, iface: &str) -> io::Result<Vec<String>> {
    let link = sys.join("class/net").join(iface).join("device/driver/module").read_link()?;
    let driver = link.file_name().and_then(|name| name.to_str()).ok_or(io::ErrorKind::InvalidData)?;
    let mut modules = Vec::new();
    for holder in std::fs::read_dir(sys.join("module").join(driver).join("holders"))? {
        modules.push(holder?.file_name().into_string().map_err(|_| io::ErrorKind::InvalidData)?);
    }
    modules.push(driver.into());
    let plain = |name: &String| {
        (1..=55).contains(&name.len())
            && !name.starts_with('-')
            && name.bytes().all(|b| b.is_ascii_alphanumeric() || b == b'_' || b == b'-')
    };
    if modules.iter().all(plain) {
        Ok(modules)
    } else {
        Err(io::ErrorKind::InvalidData.into())
    }
}

fn reload_driver(iface: &str) -> io::Result<()> {
    let modules = driver_modules(Path::new("/sys"), iface)?;
    let modprobe = ["/usr/sbin/modprobe", "/usr/bin/modprobe", "/sbin/modprobe"]
        .into_iter()
        .find(|path| Path::new(path).is_file())
        .ok_or(io::ErrorKind::NotFound)?;
    let run = |option: &str, modules: &[String]| {
        Command::new(modprobe)
            .env_clear()
            .args([option, "--"])
            .args(modules)
            .stdin(Stdio::null())
            .stdout(Stdio::null())
            .stderr(Stdio::null())
            .status()
            .is_ok_and(|status| status.success())
    };
    let removed = run("-ra", &modules);
    // Always, even if only a part of it was removed: otherwise the laptop stays without Wi-Fi.
    let loaded = run("-a", &modules);
    if removed && loaded {
        Ok(())
    } else {
        Err(io::Error::other("modprobe failed"))
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::{fs, os::unix::fs::symlink};

    #[test]
    fn modules_on_top_of_the_driver_go_first() {
        let sys = std::env::temp_dir().join(format!("riu-guardian-{}", std::process::id()));
        let device = sys.join("class/net/wlan0/device/driver");
        fs::create_dir_all(&device).unwrap();
        fs::create_dir_all(sys.join("module/iwlwifi/holders/iwlmvm")).unwrap();
        symlink(sys.join("module/iwlwifi"), device.join("module")).unwrap();
        let found = driver_modules(&sys, "wlan0");
        fs::create_dir(sys.join("module/iwlwifi/holders/-bad")).unwrap();
        let refused = driver_modules(&sys, "wlan0");
        fs::remove_dir_all(&sys).unwrap();
        assert_eq!(found.unwrap(), ["iwlmvm", "iwlwifi"]);
        assert!(refused.is_err());
    }
}
