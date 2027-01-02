// SPDX-FileCopyrightText: 2026 Lebi
// SPDX-License-Identifier: GPL-2.0-only OR GPL-3.0-only OR LicenseRef-KDE-Accepted-GPL
//! phonesudo: approve sudo with the fingerprint reader on your phone.
//! There is no laptop daemon. PAM starts `phonesudo auth` for each sudo and
//! `phonesudo unlock` when the lock screen asks for a password. The password works
//! at the same time, and only a verified signature counts as an approval.
mod proto;
mod request;

use base64::{engine::general_purpose::URL_SAFE_NO_PAD as B64, Engine};
use p256::{ecdsa::VerifyingKey, pkcs8::DecodePublicKey};
use proto::{random, verify_approval, Channel, Link};
use serde::{Deserialize, Serialize};
use serde_json::{json, Value};
use std::collections::HashSet;
use std::io::{self, Write};
use std::net::{IpAddr, SocketAddr, TcpStream};
use std::os::unix::fs::OpenOptionsExt;
use std::os::unix::net::UnixStream;
use std::path::{Path, PathBuf};
use std::process::{Command, ExitCode, Stdio};
use std::sync::{mpsc, Arc, Mutex};
use std::time::{Duration, Instant};

const DIR: &str = "/etc/phonesudo";
const CONFIG: &str = "/etc/phonesudo/config.json";
const PAM_BACKUP: &str = "/etc/phonesudo/pam-sudo.backup";
const PAM_SUDO: &str = "/etc/pam.d/sudo";
const PAM_GDM: &str = "/etc/pam.d/gdm-password";
const GDM_SHIPPED: &str = "/usr/lib/pam.d/gdm-password";
const PAM_MODULE: &str = "/usr/lib/security/pam_phonesudo.so";
const SUDO_LINE: &str = "auth\t\t[success=done abort=die default=ignore]\tpam_phonesudo.so";
const UNLOCK_LINE: &str = "auth       [default=ignore]            pam_exec.so quiet quiet_log seteuid /usr/local/bin/phonesudo unlock";
const PORT: u16 = 47123;
const FIND_TIMEOUT: Duration = Duration::from_millis(3000);
const APPROVE_TIMEOUT: Duration = Duration::from_secs(45);
/// Sent by the phone once a request has its attention.
const SHOWN: &[u8] = br#"{"t":"shown"}"#;
const PAIR_SCREEN: &str = "dev.remoteitup/org.kde.kdeconnect.plugins.approve.ApproveSetupActivity";

type Res<T> = Result<T, String>;

#[derive(Serialize, Deserialize, Clone)]
struct Config {
    user: String,
    channel_key: String,
    phone_public_key: String,
    phone_name: String,
    /// Addresses where the phone was reached, most recent first.
    hosts: Vec<IpAddr>,
}

impl Config {
    fn load() -> Res<Config> {
        let s = std::fs::read(CONFIG).map_err(|e| format!("cannot read {CONFIG}: {e}"))?;
        serde_json::from_slice(&s).map_err(|e| format!("{CONFIG} is damaged: {e}"))
    }
    fn save(&self) -> Res<()> {
        write_atomic(CONFIG, &serde_json::to_vec_pretty(self).unwrap(), 0o600)
    }
    fn key(&self) -> Res<[u8; 32]> {
        B64.decode(&self.channel_key).ok().and_then(|k| k.try_into().ok()).ok_or("bad channel key".into())
    }
    fn phone_key(&self) -> Res<VerifyingKey> {
        let der = B64.decode(&self.phone_public_key).map_err(|e| e.to_string())?;
        VerifyingKey::from_public_key_der(&der).map_err(|e| format!("bad phone key: {e}"))
    }
}

fn write_atomic(path: &str, data: &[u8], mode: u32) -> Res<()> {
    let run = || -> io::Result<()> {
        // Outside pam.d, a stray temp file cannot be mistaken for a PAM service.
        let tmp = format!("{DIR}/.tmp-{}", std::process::id());
        let _ = std::fs::remove_file(&tmp);
        let mut f = std::fs::OpenOptions::new().write(true).create_new(true).mode(mode).open(&tmp)?;
        f.write_all(data)?;
        f.sync_all()?;
        std::fs::rename(&tmp, path)
    };
    run().map_err(|e| format!("cannot write {path}: {e}"))
}

// --- finding the phone ----------------------------------------------------

fn gateway() -> Option<IpAddr> {
    let table = std::fs::read_to_string("/proc/net/route").ok()?;
    table.lines().skip(1).find_map(|l| {
        let f: Vec<&str> = l.split_whitespace().collect();
        if f.get(1) != Some(&"00000000") {
            return None;
        }
        let gw = u32::from_str_radix(f.get(2)?, 16).ok()?;
        Some(IpAddr::from(gw.to_ne_bytes()))
    })
}

fn mdns_hosts() -> Vec<IpAddr> {
    let out = Command::new("/usr/bin/timeout")
        .args(["2.5", "/usr/bin/avahi-browse", "-rpt", "_phonesudo._tcp"])
        .env_clear().stdin(Stdio::null()).stderr(Stdio::null()).output();
    let Ok(out) = out else { return vec![] };
    String::from_utf8_lossy(&out.stdout).lines()
        .filter(|l| l.starts_with("=;"))
        .filter_map(|l| l.split(';').nth(7)?.parse().ok())
        .filter(|ip: &IpAddr| ip.is_ipv4()).collect()
}

/// A way to try, and where it leads if it works.
#[derive(Clone, PartialEq, Eq, Hash)]
enum Route {
    Direct(IpAddr),
    Daemon(PathBuf),
}

impl std::fmt::Display for Route {
    fn fmt(&self, f: &mut std::fmt::Formatter) -> std::fmt::Result {
        match self {
            Route::Direct(ip) => write!(f, "directly at {ip}"),
            Route::Daemon(_) => write!(f, "through KDE Connect"),
        }
    }
}

fn uid_of(user: &str) -> Option<u32> {
    let name = std::ffi::CString::new(user).ok()?;
    let pw = unsafe { libc::getpwnam(name.as_ptr()) };
    (!pw.is_null()).then(|| unsafe { (*pw).pw_uid })
}

/// kdeconnectd keeps one socket here for each phone it is connected to right now.
fn daemon_sockets(user: &str) -> Vec<PathBuf> {
    let Some(uid) = uid_of(user) else { return vec![] };
    let dir = format!("/run/user/{uid}/remote-it-up");
    std::fs::read_dir(dir).map(|d| d.flatten().map(|e| e.path()).take(8).collect()).unwrap_or_default()
}

/// A connection counts only after the phone has answered an encrypted ping.
fn try_route(route: &Route, key: &[u8; 32]) -> io::Result<Channel> {
    let link = match route {
        Route::Direct(ip) => {
            let s = TcpStream::connect_timeout(&SocketAddr::new(*ip, PORT), FIND_TIMEOUT)?;
            s.set_nodelay(true)?;
            Link::Direct(s)
        }
        Route::Daemon(path) => Link::Daemon(UnixStream::connect(path)?),
    };
    link.set_timeouts(FIND_TIMEOUT, FIND_TIMEOUT)?;
    let mut c = Channel::connect(link, key)?;
    c.send(br#"{"t":"ping"}"#)?;
    let pong: Value = serde_json::from_slice(&c.recv()?)?;
    if pong["t"] != "pong" {
        return Err(io::Error::other("unexpected reply"));
    }
    Ok(c)
}

/// Tries every route at once and takes the first phone that answers.
fn find_phone(cfg: &Config, key: [u8; 32], stop: &mut dyn FnMut() -> bool) -> Option<(Route, Channel)> {
    let (tx, rx) = mpsc::channel();
    let tried = Arc::new(Mutex::new(HashSet::new()));
    let attempt = move |route: Route| {
        if tried.lock().unwrap().insert(route.clone()) {
            let tx = tx.clone();
            std::thread::spawn(move || {
                if let Ok(c) = try_route(&route, &key) {
                    let _ = tx.send((route, c));
                }
            });
        }
    };
    for ip in cfg.hosts.iter().copied().chain(gateway()) {
        attempt(Route::Direct(ip));
    }
    // Loopback lets `adb forward tcp:47123 tcp:47123` work over a cable.
    attempt(Route::Direct(IpAddr::from([127, 0, 0, 1])));
    daemon_sockets(&cfg.user).into_iter().for_each(|p| attempt(Route::Daemon(p)));
    std::thread::spawn(move || mdns_hosts().into_iter().for_each(|ip| attempt(Route::Direct(ip))));

    let deadline = Instant::now() + FIND_TIMEOUT;
    while Instant::now() < deadline && !stop() {
        match rx.recv_timeout(Duration::from_millis(50)) {
            Ok(found) => return Some(found),
            Err(mpsc::RecvTimeoutError::Disconnected) => return None,
            Err(mpsc::RecvTimeoutError::Timeout) => {}
        }
    }
    None
}

// --- approval ---------------------------------------------------------------

/// The phone only approves `sudo` when Bluetooth, a cable or its hotspot shows that it is near.
const FAR: &str = "the phone cannot tell that it is near, its Bluetooth may be off";

#[derive(Debug, PartialEq)]
enum Outcome {
    Approved,
    /// A final answer: do not ask again.
    Denied(String),
    /// Connection dropped or phone busy: worth another try.
    Lost(String),
    Stopped,
}

fn ask(c: Channel, phone_key: &VerifyingKey, what: Value, stop: &mut dyn FnMut() -> bool) -> Outcome {
    let mut request = what;
    request["t"] = json!("auth");
    request["nonce"] = json!(B64.encode(random::<32>()));
    let request = serde_json::to_vec(&request).unwrap();

    let Ok(closer) = c.stream.try_clone() else { return Outcome::Lost("connection error".into()) };
    let (tx, rx) = mpsc::channel();
    let to_send = request.clone();
    std::thread::spawn(move || {
        let mut c = c;
        let _ = c.stream.set_timeouts(APPROVE_TIMEOUT, FIND_TIMEOUT);
        if let Err(e) = c.send(&to_send) {
            let _ = tx.send(Err(e));
            return;
        }
        // The phone first says that the popup is up, then sends the answer.
        loop {
            let frame = c.recv();
            let more = frame.is_ok();
            if tx.send(frame).is_err() || !more {
                return;
            }
        }
    });
    notice_dead_link(&closer);
    let deadline = Instant::now() + APPROVE_TIMEOUT;
    let reply = loop {
        if stop() {
            // Closing the connection also dismisses the prompt on the phone.
            closer.hang_up();
            return Outcome::Stopped;
        }
        match rx.recv_timeout(Duration::from_millis(50)) {
            Ok(Ok(r)) if r == SHOWN => status(", or touch your phone"),
            Ok(Ok(r)) => break r,
            Ok(Err(_)) => return Outcome::Lost("lost the phone".into()),
            Err(mpsc::RecvTimeoutError::Timeout) if Instant::now() < deadline => {}
            Err(_) => {
                closer.hang_up();
                return Outcome::Denied("timed out".into());
            }
        }
    };
    let reply: Value = serde_json::from_slice(&reply).unwrap_or_default();
    if reply["t"] != "approve" {
        let why = match reply["why"].as_str() {
            // Another sudo is on screen, or one whose connection just died.
            Some("busy") => return Outcome::Lost("phone busy".into()),
            // Bluetooth may still be connecting, or is switched on now.
            Some("far") => return Outcome::Lost(FAR.into()),
            Some("lockout") => "too many wrong fingers, unlock the phone with its PIN first",
            Some("nokey") => "fingerprints changed, run: sudo phonesudo pair",
            Some("noui") => "allow notifications or display over other apps for Phone Sudo",
            _ => "denied",
        };
        return Outcome::Denied(why.into());
    }
    let sig = reply["sig"].as_str().and_then(|s| B64.decode(s).ok()).unwrap_or_default();
    if verify_approval(phone_key, &request, &sig) {
        Outcome::Approved
    } else {
        Outcome::Denied("the phone's signature is not valid".into())
    }
}

/// Without this, a phone that walks out of range would only be missed at the timeout.
fn notice_dead_link(link: &Link) {
    // kdeconnectd watches its own links and closes the socket when one drops.
    let Link::Direct(s) = link else { return };
    use std::os::fd::AsRawFd;
    let set = |level, name, value: libc::c_int| unsafe {
        libc::setsockopt(s.as_raw_fd(), level, name, (&value as *const libc::c_int).cast(), std::mem::size_of_val(&value) as u32)
    };
    set(libc::SOL_SOCKET, libc::SO_KEEPALIVE, 1);
    set(libc::IPPROTO_TCP, libc::TCP_KEEPIDLE, 3);
    set(libc::IPPROTO_TCP, libc::TCP_KEEPINTVL, 2);
    set(libc::IPPROTO_TCP, libc::TCP_KEEPCNT, 3);
    set(libc::IPPROTO_TCP, libc::TCP_USER_TIMEOUT, 9000);
}

/// One line in the system log: journalctl -t phonesudo
fn log(msg: &str) {
    if let Ok(m) = std::ffi::CString::new(msg.replace('\0', "")) {
        unsafe {
            libc::openlog(c"phonesudo".as_ptr(), libc::LOG_PID, libc::LOG_AUTH);
            libc::syslog(libc::LOG_INFO, c"%s".as_ptr(), m.as_ptr());
        }
    }
}

fn hostname() -> String {
    std::fs::read_to_string("/proc/sys/kernel/hostname").unwrap_or_default().trim().to_string()
}

fn remember(cfg: &mut Config, route: &Route) {
    let Route::Direct(ip) = *route else { return };
    if ip.is_loopback() || cfg.hosts.first() == Some(&ip) {
        return;
    }
    cfg.hosts.retain(|h| *h != ip);
    cfg.hosts.insert(0, ip);
    cfg.hosts.truncate(6);
    let _ = cfg.save();
}

/// sudo repeats the PAM stack after a wrong password. Only the first round of
/// one sudo process should ring the phone.
fn already_asked(sudo: i32) -> bool {
    let stat = std::fs::read_to_string(format!("/proc/{sudo}/stat")).unwrap_or_default();
    // Field 22 is the start time; count from the ')' because names may hold spaces.
    let started = stat.rsplit(')').next().and_then(|r| r.split_whitespace().nth(19)).unwrap_or("").to_string();
    let id = format!("{sudo} {started}");
    let _ = std::os::unix::fs::DirBuilderExt::mode(&mut std::fs::DirBuilder::new(), 0o700).create("/run/phonesudo");
    let mark = "/run/phonesudo/last";
    let seen = std::fs::read_to_string(mark).is_ok_and(|s| s == id);
    let _ = std::fs::write(mark, &id);
    seen
}

/// Called by PAM. Returns true only for a verified approval.
fn auth() -> Res<bool> {
    let env = |k: &str| std::env::var(k).unwrap_or_default();
    if env("PAM_TYPE") != "auth" {
        return Ok(false);
    }
    let mut cfg = Config::load()?;
    if env("PAM_USER") != cfg.user {
        return Ok(false);
    }
    let call = request::parent_call();
    if call.skip_phone {
        return Ok(false);
    }
    let parent = unsafe { libc::getppid() };
    if already_asked(parent) {
        return Ok(false);
    }
    let what = json!({"service": env("PAM_SERVICE"), "tty": env("PAM_TTY"), "cmd": call.command});
    let once = std::env::var_os("PHONESUDO_ONCE").is_some();
    let window = if once { Duration::ZERO } else { Duration::from_secs(25) };
    // The PAM module ends this process when the password is typed first.
    Ok(approve(&mut cfg, what, window, &mut || (unsafe { libc::getppid() }) != parent))
}

/// What the password prompt should add. The PAM module reads this from stdout.
fn status(text: &str) {
    let mut out = io::stdout();
    let _ = out.write_all(format!("{text}\n").as_bytes()).and_then(|_| out.flush());
}

/// Rings the phone. While `window` lasts, a phone that is out of reach, busy or
/// drops the connection is tried again; an answer from the user is final.
fn approve(cfg: &mut Config, mut what: Value, window: Duration, stop: &mut dyn FnMut() -> bool) -> bool {
    let (Ok(phone_key), Ok(key)) = (cfg.phone_key(), cfg.key()) else {
        log("the pairing data is damaged, run: sudo phonesudo pair");
        return false;
    };
    what["host"] = json!(hostname());
    what["user"] = json!(cfg.user);
    let service = what["service"].as_str().unwrap_or("").to_string();
    let give_up = Instant::now() + window;
    let mut why;
    loop {
        match find_phone(cfg, key, stop) {
            None => why = "phone not reachable".to_string(),
            Some((route, channel)) => {
                remember(cfg, &route);
                match ask(channel, &phone_key, what.clone(), stop) {
                    Outcome::Approved => {
                        log(&format!("{service}: approved on {} {route}", printable(&cfg.phone_name)));
                        return true;
                    }
                    Outcome::Denied(w) => {
                        status(&format!(" (phone: {w})"));
                        log(&format!("{service}: not approved, {w}"));
                        return false;
                    }
                    Outcome::Stopped => return false,
                    Outcome::Lost(w) => {
                        status(if w == FAR { " (phone: turn on its Bluetooth)" } else { "" });
                        why = w;
                    }
                }
            }
        }
        if Instant::now() >= give_up {
            log(&format!("{service}: password only, {why}"));
            return false;
        }
        let pause = Instant::now() + Duration::from_secs(1);
        while Instant::now() < pause {
            if stop() {
                return false;
            }
            std::thread::sleep(Duration::from_millis(50));
        }
    }
}

// --- lock screen --------------------------------------------------------------

fn loginctl(args: &[&str]) -> String {
    let out = Command::new("/usr/bin/loginctl").args(args).env_clear().stdin(Stdio::null()).stderr(Stdio::null()).output();
    out.map(|o| String::from_utf8_lossy(&o.stdout).trim().to_string()).unwrap_or_default()
}

/// Called by PAM when the lock screen starts asking for a password. Returns at
/// once and rings the phone from the background, so typing is never held up.
/// Does nothing at the boot login, where there is no locked session yet.
fn unlock() -> Res<()> {
    let mut cfg = Config::load()?;
    if std::env::var("PAM_TYPE").as_deref() != Ok("auth") || std::env::var("PAM_USER").as_ref() != Ok(&cfg.user) {
        return Ok(());
    }
    // Still single-threaded here, so forking is safe.
    match unsafe { libc::fork() } {
        0 => unsafe { libc::setsid() },
        _ => return Ok(()),
    };
    ring_to_unlock(&mut cfg)
}

/// Started by systemd when the desktop service reports that the phone is back after a
/// walk-away lock. That report proves nothing: it only makes the phone ring, as opening
/// the password prompt does. stdin is the socket it came in on.
fn returned() -> Res<()> {
    let mut cfg = Config::load()?;
    if !gdm_is_ours()? {
        return Err("fingerprint unlock is turned off".into());
    }
    if !uid_of(&cfg.user).is_some_and(|uid| peer_uid(0) == Some(uid)) {
        return Err("not asked by the paired user".into());
    }
    ring_to_unlock(&mut cfg)
}

/// Who is at the other end of a local socket.
fn peer_uid(fd: i32) -> Option<u32> {
    let mut who = libc::ucred { pid: 0, uid: 0, gid: 0 };
    let mut len = size_of::<libc::ucred>() as libc::socklen_t;
    let ok = unsafe { libc::getsockopt(fd, libc::SOL_SOCKET, libc::SO_PEERCRED, (&raw mut who).cast(), &mut len) };
    (ok == 0).then_some(who.uid)
}

/// Rings the phone if the user's desktop is locked, and unlocks it for a verified approval.
fn ring_to_unlock(cfg: &mut Config) -> Res<()> {
    let session = loginctl(&["show-user", &cfg.user, "-p", "Display", "--value"]);
    let locked = || loginctl(&["show-session", &session, "-p", "LockedHint", "--value"]) == "yes";
    if session.is_empty() || !locked() {
        return Ok(());
    }
    // One popup at a time, however often the prompt is reopened.
    let _ = std::os::unix::fs::DirBuilderExt::mode(&mut std::fs::DirBuilder::new(), 0o700).create("/run/phonesudo");
    let lock = std::fs::File::create("/run/phonesudo/unlock.lock").map_err(|e| e.to_string())?;
    lock.try_lock().map_err(|e| e.to_string())?;
    let mut checked = Instant::now();
    let mut stop = || {
        // Unlocked with the password meanwhile: take the popup away.
        if checked.elapsed() < Duration::from_millis(400) {
            return false;
        }
        checked = Instant::now();
        !locked()
    };
    // Long enough for Wi-Fi to come back after the lid is opened.
    let window = Duration::from_secs(40);
    if approve(cfg, json!({"service": "unlock", "tty": "", "cmd": "Unlock the screen"}), window, &mut stop) && locked() {
        // The password may have been asked on GDM's login screen, which is on another
        // virtual terminal. Bring the desktop to the front first, as GDM does.
        loginctl(&["activate", &session]);
        loginctl(&["unlock-session", &session]);
    }
    Ok(())
}

fn printable(s: &str) -> String {
    s.chars().filter(|c| !c.is_control()).take(40).collect()
}

// --- setup commands -----------------------------------------------------------

fn adb(user: &str, args: &[&str]) -> Res<String> {
    adb_with_input(user, args, "")
}

fn adb_with_input(user: &str, args: &[&str], input: &str) -> Res<String> {
    let run = || -> io::Result<std::process::Output> {
        let mut child = Command::new("/usr/bin/runuser").args(["-u", user, "--", "/usr/bin/adb"]).args(args)
            .stdin(Stdio::piped()).stdout(Stdio::piped()).stderr(Stdio::piped()).spawn()?;
        // adb may end without reading; its exit code says what went wrong.
        let _ = child.stdin.take().unwrap().write_all(input.as_bytes());
        child.wait_with_output()
    };
    let out = run().map_err(|e| format!("adb: {e}"))?;
    if !out.status.success() {
        return Err(format!("adb {}: {}", args[0], String::from_utf8_lossy(&out.stderr).trim()));
    }
    Ok(String::from_utf8_lossy(&out.stdout).into_owned())
}

/// adb's arguments and input that open the pairing screen. The link holds the channel key,
/// and anyone on this laptop can read a program's arguments, so it goes in the input.
fn open_pair_screen(serial: &str, link: &str) -> (Vec<String>, String) {
    let start = format!("am start -n {PAIR_SCREEN} -a android.intent.action.VIEW -d '{link}'\n");
    (["-s", serial, "shell", "sh"].map(String::from).to_vec(), start)
}

fn pair(serial: Option<&str>) -> Res<()> {
    let user = std::env::var("SUDO_USER").map_err(|_| "run it as: sudo phonesudo pair")?;
    let list = adb(&user, &["devices"])?;
    let devices: Vec<&str> = list.lines().skip(1).filter_map(|l| l.strip_suffix("\tdevice")).collect();
    let serial = match (serial, devices.as_slice()) {
        (Some(s), _) => s,
        (None, [one]) => one,
        (None, []) => return Err("no phone found over adb. Plug it in with USB debugging on.".into()),
        (None, _) => return Err(format!("several devices, pick one: sudo phonesudo pair <{}>", devices.join("|"))),
    };
    let key: [u8; 32] = random();
    let link = format!("phonesudo://pair?k={}&h={}", B64.encode(key),
        hostname().chars().filter(|c| c.is_ascii_alphanumeric() || *c == '-').collect::<String>());
    let (args, input) = open_pair_screen(serial, &link);
    adb_with_input(&user, &args.iter().map(String::as_str).collect::<Vec<_>>(), &input)?;
    println!("Unlock the phone and tap Pair.");

    let addrs = adb(&user, &["-s", serial, "shell", "ip -4 -o addr show"])?;
    let hosts: Vec<IpAddr> = addrs.lines().filter(|l| l.contains("wlan") || l.contains(" ap"))
        .filter_map(|l| l.split_whitespace().skip_while(|w| *w != "inet").nth(1)?.split('/').next()?.parse().ok()).collect();
    adb(&user, &["-s", serial, "forward", &format!("tcp:{PORT}"), &format!("tcp:{PORT}")])?;
    let result = pair_over_cable(&user, key, hosts);
    let _ = adb(&user, &["-s", serial, "forward", "--remove", &format!("tcp:{PORT}")]);
    let mut cfg = result?;
    cfg.save()?;
    println!("Paired with {}.", printable(&cfg.phone_name));
    match find_phone(&cfg, key, &mut || false) {
        Some((route, _)) => {
            remember(&mut cfg, &route);
            println!("Reachable without the cable, {route}.");
        }
        None => println!("Not reachable over Wi-Fi yet. Put both on the same network, or use the phone's hotspot."),
    }
    println!("Next: sudo phonesudo test, then sudo phonesudo enable");
    Ok(())
}

fn pair_over_cable(user: &str, key: [u8; 32], hosts: Vec<IpAddr>) -> Res<Config> {
    let deadline = Instant::now() + Duration::from_secs(120);
    while Instant::now() < deadline {
        if let Ok(mut c) = try_route(&Route::Direct(IpAddr::from([127, 0, 0, 1])), &key) {
            c.send(br#"{"t":"pair"}"#).map_err(|e| e.to_string())?;
            let r: Value = c.recv().ok().and_then(|r| serde_json::from_slice(&r).ok()).ok_or("the phone gave no key")?;
            let cfg = Config {
                user: user.into(),
                channel_key: B64.encode(key),
                phone_public_key: r["pub"].as_str().ok_or("the phone gave no key")?.into(),
                phone_name: r["name"].as_str().unwrap_or("phone").into(),
                hosts,
            };
            cfg.phone_key()?;
            return Ok(cfg);
        }
        std::thread::sleep(Duration::from_millis(500));
    }
    Err("nobody tapped Pair on the phone within 2 minutes".into())
}

fn test() -> Res<()> {
    let mut cfg = Config::load()?;
    let started = Instant::now();
    let (route, c) = find_phone(&cfg, cfg.key()?, &mut || false).ok_or("phone not found on this network")?;
    println!("Phone found {route} in {} ms. Touch the fingerprint reader.", started.elapsed().as_millis());
    remember(&mut cfg, &route);
    let what = json!({"host": hostname(), "user": cfg.user, "service": "test", "tty": "", "cmd": "phonesudo test (nothing will run)"});
    match ask(c, &cfg.phone_key()?, what, &mut || false) {
        Outcome::Approved => { println!("Approved, signature is valid."); Ok(()) }
        o => Err(format!("{o:?}")),
    }
}

fn show_status() -> Res<()> {
    let has = |p: &str| std::fs::read_to_string(p).is_ok_and(|s| s.contains("phonesudo"));
    let on = |b| if b { "on" } else { "off" };
    println!("sudo:         {}", on(has(PAM_SUDO) && Path::new(PAM_MODULE).exists()));
    println!("lock screen:  {}", on(has(PAM_GDM)));
    let cfg = Config::load().map_err(|_| "no phone paired, run: sudo phonesudo pair")?;
    println!("phone:        {}", printable(&cfg.phone_name));
    let key = cfg.key()?;
    let mut routes: Vec<Route> = daemon_sockets(&cfg.user).into_iter().map(Route::Daemon).collect();
    routes.extend(cfg.hosts.first().map(|ip| Route::Direct(*ip)));
    let mut any = false;
    for route in routes {
        let t = Instant::now();
        if try_route(&route, &key).is_ok() {
            println!("reachable:    {route}, {} ms", t.elapsed().as_millis());
            any = true;
        }
    }
    // Slower search, for a phone that has moved to a new address.
    match (any, find_phone(&cfg, key, &mut || false)) {
        (true, _) => {}
        (false, Some((route, _))) => println!("reachable:    {route}"),
        (false, None) => println!("reachable:    no, so only the password works right now"),
    }
    println!("log:          journalctl -t phonesudo");
    Ok(())
}

fn with_line(pam: &str, line: &str) -> Res<String> {
    let mut out = String::new();
    let mut done = false;
    for l in without_line(pam).lines() {
        if !done && l.split_whitespace().next().is_some_and(|w| w.trim_start_matches('-') == "auth") {
            out += line;
            out.push('\n');
            done = true;
        }
        out += l;
        out.push('\n');
    }
    if done { Ok(out) } else { Err("no auth line found in the PAM file, not touching it".into()) }
}

fn without_line(pam: &str) -> String {
    pam.lines().filter(|l| !l.contains("phonesudo")).map(|l| format!("{l}\n")).collect()
}

fn switch(on: bool) -> Res<()> {
    let sudo = std::fs::read_to_string(PAM_SUDO).map_err(|e| e.to_string())?;
    if on {
        Config::load()?;
        if !Path::new(PAM_MODULE).exists() {
            return Err(format!("{PAM_MODULE} is not installed"));
        }
        if !sudo.contains("phonesudo") {
            write_atomic(PAM_BACKUP, sudo.as_bytes(), 0o644)?;
        }
        write_atomic(PAM_SUDO, with_line(&sudo, SUDO_LINE)?.as_bytes(), 0o644)?;
        // GDM's own file stays as shipped; a copy in /etc takes priority over it.
        if let Ok(gdm) = std::fs::read_to_string(GDM_SHIPPED) {
            if Path::new(PAM_GDM).exists() && !gdm_is_ours()? {
                return Err(format!("sudo is on, but {PAM_GDM} has local changes, so the lock screen was left alone"));
            }
            write_atomic(PAM_GDM, with_line(&gdm, UNLOCK_LINE)?.as_bytes(), 0o644)?;
        }
    } else {
        write_atomic(PAM_SUDO, without_line(&sudo).as_bytes(), 0o644)?;
        if gdm_is_ours()? {
            std::fs::remove_file(PAM_GDM).map_err(|e| e.to_string())?;
        }
    }
    println!("Phone fingerprint for sudo and the lock screen is {}.", if on { "ON. Your password still works too" } else { "OFF" });
    Ok(())
}

fn gdm_is_ours() -> Res<bool> {
    match std::fs::read_to_string(PAM_GDM) {
        Ok(s) => Ok(s.contains(UNLOCK_LINE)),
        Err(e) if e.kind() == io::ErrorKind::NotFound => Ok(false),
        Err(e) => Err(e.to_string()),
    }
}

fn main() -> ExitCode {
    let args: Vec<String> = std::env::args().skip(1).collect();
    let cmd = args.first().map(String::as_str).unwrap_or("");
    if cmd == "auth" {
        // Silent on errors: sudo simply asks for the password.
        return if auth() == Ok(true) { ExitCode::SUCCESS } else { ExitCode::FAILURE };
    }
    if cmd == "unlock" {
        let _ = unlock();
        return ExitCode::SUCCESS;
    }
    if cmd == "returned" {
        return match returned() {
            Ok(()) => ExitCode::SUCCESS,
            Err(e) => { log(&format!("not ringing for the returned phone: {e}")); ExitCode::FAILURE }
        };
    }
    if !matches!(cmd, "pair" | "status" | "test" | "enable" | "disable" | "unpair") {
        eprintln!("phonesudo: approve sudo with your phone's fingerprint reader\n\n  \
            sudo phonesudo pair      pair a phone over adb (cable or mirrored)\n  \
            sudo phonesudo status    is it on, and is the phone reachable\n  \
            sudo phonesudo test      ask the phone once, changes nothing\n  \
            sudo phonesudo enable    use it for sudo and the lock screen\n  \
            sudo phonesudo disable   back to password only\n  \
            sudo phonesudo unpair    disable and forget the phone");
        return ExitCode::from(2);
    }
    if unsafe { libc::geteuid() } != 0 {
        eprintln!("phonesudo: run it with sudo");
        return ExitCode::FAILURE;
    }
    let _ = std::os::unix::fs::DirBuilderExt::mode(&mut std::fs::DirBuilder::new(), 0o700).create(DIR);
    let r = match cmd {
        "pair" => pair(args.get(1).map(String::as_str)),
        "status" => show_status(),
        "test" => test(),
        "enable" => switch(true),
        "disable" => switch(false),
        _ => switch(false).and_then(|_| std::fs::remove_file(CONFIG).map_err(|e| e.to_string())),
    };
    match r {
        Ok(()) => ExitCode::SUCCESS,
        Err(e) => { eprintln!("phonesudo: {e}"); ExitCode::FAILURE }
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use p256::ecdsa::{signature::Signer, Signature, SigningKey};
    use std::net::TcpListener;
    use std::os::fd::AsRawFd;

    #[test]
    fn knows_who_is_asking() {
        let (a, _b) = std::os::unix::net::UnixStream::pair().unwrap();
        assert_eq!(peer_uid(a.as_raw_fd()), Some(unsafe { libc::geteuid() }));
        let file = std::fs::File::open("/dev/null").unwrap();
        assert_eq!(peer_uid(file.as_raw_fd()), None);
        assert_eq!(uid_of("root"), Some(0));
        assert_eq!(uid_of("no such user"), None);
    }

    /// A pretend phone. `reply` gets the exact request bytes and builds the answer.
    fn run(reply: impl FnOnce(&SigningKey, &[u8]) -> Value + Send + 'static, phone_channel_key: [u8; 32]) -> Option<Outcome> {
        let sk = SigningKey::from_slice(&[7u8; 32]).unwrap();
        let vk = *sk.verifying_key();
        let l = TcpListener::bind("127.0.0.1:0").unwrap();
        let addr = l.local_addr().unwrap();
        std::thread::spawn(move || {
            let (mut s, _) = l.accept().unwrap();
            let hello = random();
            s.write_all(&hello).unwrap();
            let mut c = Channel::new(Link::Direct(s), &phone_channel_key, hello, b'P', b'L');
            let Ok(req) = c.recv() else { return };
            let _ = c.send(SHOWN);
            let r = reply(&sk, &req);
            let _ = c.send(&serde_json::to_vec(&r).unwrap());
        });
        let c = Channel::connect(Link::Direct(TcpStream::connect(addr).unwrap()), &[1; 32]).ok()?;
        Some(ask(c, &vk, json!({"cmd": "sudo id"}), &mut || false))
    }
    fn sign(sk: &SigningKey, prefix: &[u8], m: &[u8]) -> Value {
        let s: Signature = sk.sign(&[prefix, m].concat());
        json!({"t": "approve", "sig": B64.encode(s.to_der().as_bytes())})
    }

    #[test]
    fn valid_signature_is_approved() {
        assert_eq!(run(|k, r| sign(k, proto::SIGN_PREFIX, r), [1; 32]), Some(Outcome::Approved));
    }
    #[test]
    fn everything_else_is_denied() {
        let denied = |o: Option<Outcome>| o != Some(Outcome::Approved);
        assert!(denied(run(|_, _| json!({"t": "deny"}), [1; 32])), "deny");
        assert!(denied(run(|_, _| json!({"t": "approve"}), [1; 32])), "no signature");
        assert!(denied(run(|k, _| sign(k, proto::SIGN_PREFIX, b"{\"cmd\":\"old\"}"), [1; 32])), "signature for another request");
        assert!(denied(run(|k, r| sign(k, b"", r), [1; 32])), "wrong prefix");
        assert!(denied(run(|_, r| sign(&SigningKey::from_slice(&[9; 32]).unwrap(), proto::SIGN_PREFIX, r), [1; 32])), "another key");
        assert!(denied(run(|k, r| sign(k, proto::SIGN_PREFIX, r), [2; 32])), "wrong channel key");
    }
    #[test]
    fn only_a_users_answer_is_final() {
        let why = |w: &'static str| run(move |_, _| json!({"t": "deny", "why": w}), [1; 32]).unwrap();
        assert!(matches!(why("busy"), Outcome::Lost(_)));
        assert_eq!(why("far"), Outcome::Lost(FAR.into()));
        for w in ["user", "lockout", "nokey", "noui", "something new"] {
            assert!(matches!(why(w), Outcome::Denied(_)), "{w}");
        }
        assert!(matches!(run(|_, _| Value::Null, [2; 32]), Some(Outcome::Lost(_))), "connection dropped");
        assert!(matches!(run(|_, _| json!("junk"), [1; 32]), Some(Outcome::Denied(_))), "nonsense reply");
    }
    #[test]
    fn pairing_key_is_not_in_the_arguments() {
        let (args, input) = open_pair_screen("abc", "phonesudo://pair?k=SECRET&h=pc");
        assert!(!args.iter().any(|a| a.contains("SECRET")), "{args:?}");
        assert!(input.contains("-d 'phonesudo://pair?k=SECRET&h=pc'"), "{input}");
    }
    #[test]
    fn pam_edit_round_trips() {
        let orig = "#%PAM-1.0\nauth\t\tinclude\t\tsystem-auth\naccount\t\tinclude\t\tsystem-auth\n";
        let on = with_line(orig, SUDO_LINE).unwrap();
        assert_eq!(on.lines().nth(1), Some(SUDO_LINE));
        assert_eq!(with_line(&on, SUDO_LINE).unwrap(), on);
        assert_eq!(without_line(&on), orig);
        assert!(with_line("account include x\n", SUDO_LINE).is_err());
    }
}
