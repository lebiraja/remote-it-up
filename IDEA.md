# remote-it-up: idea, requirements, current state

> Direction changed 2026-12-23: we now build on KDE Connect plus `mirrored`. See `PLAN.md`.
> Constraint 4 below ("Rebuild, not wrap") no longer applies.

Status: draft 1 (2026-12-03). Written from Lebi's brief. Nothing is decided yet.
Next doc: `RESEARCH.md` (open-source options). After that: a decision.

## 1. The idea

One system with two directions of control, phone and laptop, with no
middleman server:

| Direction | What it means |
|---|---|
| Phone -> laptop | Control the laptop fully from the phone: media, notifications, input, files, shell, screen. |
| Laptop -> phone | Control the whole phone from the laptop: screen mirror, input, camera, files, SMS, calls. |

The model is Claude Code's `/rc` (remote control): one session stays up, and
the other device attaches to it and drives it. Here the "session" is a small
always-available agent on each device, not a Claude Code session.

KDE Connect is the reference for what a phone/laptop link can do, but it is
not what gets shipped. The plan is to rebuild only the parts that are
wanted, faster and with less battery drain.

## 2. Hard constraints

1. **Short range only, for now.** Same Wi-Fi network, Wi-Fi Direct / hotspot,
   Bluetooth, or USB cable. Leaving range or switching network breaks the
   link. That is accepted.
2. **No relay or mediator server.** A rendezvous server, hosted proxy or
   cloud account is out of scope. Do not propose one.
3. **Battery and CPU matter more than feature count.** The phone app and the
   laptop daemon must idle close to zero.
4. **Rebuild, not wrap.** KDE Connect is not the base. Reuse ideas and
   libraries, not the whole stack, unless research shows a part is worth
   keeping.
5. **Must fit the dev setup and daily use**, not only phone gadgets.

## 3. What exists today

### 3.1 `mirrored` (laptop -> phone, working)
- Script: `~/.local/bin/mirrored` (bash, ~13 KB, newest). Older copies:
  `mirrored.bak`, repo copy `~/Projects/scrcpy/tools/mirrored`, doc
  `~/Projects/scrcpy/doc/mirrored.md`. Symlinked here as `./mirrored` and
  `./scrcpy`.
- Wraps `adb` + `scrcpy` (installed: scrcpy 4.1 at `/usr/local/bin`).
- Finds the phone by: existing adb network device, then default gateway (phone
  as hotspot), then TCP 5555, then `nmap` scan of 30000-49999 for Android 11+
  wireless-debugging, then USB with `adb tcpip 5555`. Remembers last ip,
  serial and known networks in `~/.local/state/mirrored.d`.
- Flags: `--web` (phone camera as V4L2 webcam via `v4l2loopback`), `--usb`,
  `--scan`; everything else goes to scrcpy.
- Limits: needs adb authorization, depends on Wi-Fi or cable, breaks on
  Android reboot (wireless adb resets), input on Xiaomi/HyperOS needs the
  separate "USB debugging (Security settings)" toggle. No Bluetooth or
  Wi-Fi Direct path.

### 3.2 KDE Connect (phone <-> laptop, used before, now removed)
- Cloned at `./kdeconnect-kde` (v27.03.70, C++/Qt6/KF6, upstream). Not the
  version Lebi ran, but the same design.
- Used: media controls, notifications. Most of the other ~35 plugins were
  never used.
- Why it was dropped (2-3 months ago): heavy daemon on the laptop, and the
  Android app burned battery in the background.
- Upstream policy: no merge requests that are mostly AI-written. Irrelevant
  if this is a separate project, relevant if anything goes upstream.

### 3.3 Machine
- Laptop: CachyOS (Arch), zsh/fish. Present: `adb`, `scrcpy`,
  `bluetoothctl`, `nmap`, `v4l2-ctl`. Not found: `tailscale` (and not wanted).
- Phone: Android, Xiaomi/HyperOS behavior implied by the adb notes.
- Other local projects that may overlap: `~/Projects/laptop-control` (empty),
  `jarvis`, `on-device`. Not analyzed yet.

## 4. Wanted features

Priority is a first guess for Lebi to correct. P0 = needed for the first
usable version.

### Laptop -> phone
| Feature | Priority | Today |
|---|---|---|
| Screen mirror + touch/keyboard input | P0 | `mirrored` (Wi-Fi/USB) |
| Mirror over Bluetooth or Wi-Fi Direct | P0 | missing |
| Auto-find the phone, no manual adb steps | P0 | partly (`mirrored`) |
| Phone notifications on laptop, reply | P1 | KDE Connect |
| Phone as webcam | P1 | `mirrored --web` |
| Send/receive files, clipboard sync | P1 | KDE Connect |
| SMS / call alerts on laptop | P2 | KDE Connect |
| Find my phone, battery level | P2 | KDE Connect |

### Phone -> laptop
| Feature | Priority | Today |
|---|---|---|
| Media controls (play/pause, volume) | P0 | KDE Connect |
| Remote touchpad + keyboard | P0 | KDE Connect |
| Full laptop screen view and control | P0 | missing |
| Run saved commands / shell | P1 | KDE Connect "Run Commands" |
| Laptop notifications on phone | P1 | KDE Connect |
| Lock/suspend/wake laptop | P1 | partial |
| Dev setup: see build/test status, open project, run scripts, tail logs, Docker status | P1 | missing |
| Presentation remote | P3 | KDE Connect |

### Cross-cutting requirements
- Idle power: phone app must not hold a persistent wake lock or poll.
- Laptop daemon: low idle RAM/CPU, start on demand where possible.
- Transport fallback chain: LAN -> Wi-Fi Direct/hotspot -> Bluetooth -> USB,
  chosen automatically.
- Pairing and encryption: authenticated pairing once, encrypted link after.
- Works the same in both directions with one pairing.

## 5. Open questions (answer before design)
1. Which phone model and Android version? Wi-Fi Direct and background limits
   differ a lot.
2. Is a custom Android app acceptable, or must the phone side be adb/Termux
   only?
3. Full laptop screen from phone: Wayland or X11 on the laptop?
4. Is Bluetooth meant to carry the screen stream, or only control and
   wake-up (stream then goes over Wi-Fi Direct)? Bluetooth bandwidth makes
   full-rate video unrealistic; see `RESEARCH.md`.
5. Language preference for the rebuild (daemon and phone app).
6. Which of the P1/P2 items actually matter day to day?
