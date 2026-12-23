# remote-it-up: open-source research

Status: draft 1 (2026-12-03). Companion to `IDEA.md`. Desk research from web
searches; nothing here was installed, run or code-reviewed. Confidence tags:
**[sourced]** a page said it, **[inferred]** my reasoning, **[unverified]**
needs a hands-on test. No relay server options are listed, per the constraints.

## 0. Facts about this laptop that shape the options
- Session is **Wayland, GNOME** (`XDG_SESSION_TYPE=wayland`, GNOME). This
  rules out wlroots-only tools (wayvnc) and favors GNOME Remote Desktop and
  portal/PipeWire based capture.
- Present: `bluez` 5.88, `iwd`, `wpa_supplicant` 2.12, `NetworkManager`,
  `pipewire` 1.6, `adb`, `scrcpy` 4.1, `nmap`, `v4l2-ctl`. Wi-Fi Direct
  (wpa_supplicant P2P) and Bluetooth are possible in principle; whether the
  Wi-Fi chip/driver supports P2P is **[unverified]**.
- `kdeconnectd` is not installed (only the source tree is cloned).
- No phone attached to adb right now, so nothing was tested on a device.

## 1. Why KDE Connect drained the battery (so we know what to avoid)
All **[sourced]** from KDE bug tracker reports:
- Android app holds a long-lived Wi-Fi **multicast lock** during background
  discovery. The cost lands on the Wi-Fi chip, so the app looks cheap in
  battery stats while the radio stays awake
  ([bug 527012](https://bugs.kde.org/show_bug.cgi?id=527012)). A fix limiting
  discovery to a 30 s window was proposed, not released.
- Other reports: high power use while connected
  ([345102](https://bugs.kde.org/show_bug.cgi?id=345102),
  [442782](https://bugs.kde.org/show_bug.cgi?id=442782)), adverse behavior on
  Android P ([394818](https://bugs.kde.org/show_bug.cgi?id=394818)),
  disconnects on screen-off
  ([399236](https://bugs.kde.org/show_bug.cgi?id=399236)), TCP keepalive
  traffic, and a desktop daemon waking 60 times a second
  ([514881](https://bugs.kde.org/show_bug.cgi?id=514881)).
- Persistent foreground service + battery-optimization exemptions are needed
  to stay alive on some ROMs, which fights the power goal.

Design rules this gives us **[inferred]**:
1. No always-on multicast discovery. Discover only on demand or inside short
   windows, or use a remembered address plus a cheap wake signal.
2. No persistent connection when idle. Connect on use, drop when idle.
3. Desktop daemon is event-driven (socket/DBus activation), zero timers when
   idle.
4. Measure battery with Android's own stats and `powertop`/`perf` on the
   laptop, not by feel.

## 2. Candidates by area

### 2.1 Phone <-> laptop "connect" suite (KDE Connect class)
| Project | What it is | Fit | Notes |
|---|---|---|---|
| [Valent](https://github.com/andyholmes/valent) | KDE Connect protocol client for GNOME/GTK, C | Medium | Alpha. LAN + Bluetooth. Maintainer says it will never extend the protocol, so no screen sharing or calls. Still speaks the same protocol as the Android app you disliked. |
| [GSConnect](https://github.com/GSConnect/gnome-shell-extension-gsconnect) | GNOME Shell extension, KDE Connect protocol, GPL-2.0 | Medium | Right desktop (GNOME), but same Android app and same battery behavior. |
| [Linksy](https://linuxiac.com/meet-linksy-a-kde-connect-alternative-with-more-features/) | Newer open-source Android <-> Linux app: files, clipboard, remote desktop, webcam (1080p60), virtual display | High to inspect | Closest to the stated idea. Early stage, repo may be releases only, architecture and transport **[unverified]**. Check source and license first. |
| [Sefirah](https://alternativeto.net/software/kde-connect/?license=free) | GPL-3.0 Phone Link / KDE Connect alternative | Low | Windows-oriented. |
| [mconnect](https://github.com/bboozzoo/mconnect) | Older Vala/C KDE Connect client | Low | Reference for protocol only. |
| KDE Connect protocol docs + `kdeconnect-kde` (cloned here) | The protocol and a full reference implementation | Reference | Useful as a spec for packets, pairing, TLS, and the plugin split. Not the base. |

No source found that benchmarks battery across these **[sourced]** (search
said so). A day-long test on the real phone is needed.

### 2.2 Laptop -> phone: screen, input, camera
| Project | What it is | Fit | Notes |
|---|---|---|---|
| [scrcpy](https://scrcpy.dev/) (have 4.1) | Mirror + control over adb (USB or TCP/IP), camera source, V4L2 sink | **Keep** | Already wrapped by `mirrored`. Official scrcpy has no Bluetooth or Wi-Fi Direct transport **[sourced]**; wireless needs an IP network, which can be the phone hotspot **[inferred]**. |
| [RemotePhone](https://github.com/j-fuentes/remote-phone) (also [dpk404 copy](https://github.com/dpk404/remote-phone), [F-Droid](https://f-droid.org/en/packages/com.remotephone/)) | Android app streams screen via screen-capture permission; Accessibility service injects gestures and text; Linux client via pip. **No adb or USB debugging.** | High to inspect | Same-Wi-Fi only today. Shows the app-based route that removes the adb dependency and the Xiaomi "Security settings" toggle problem. Two similar repos, code, license and security **[unverified]**. |
| scrcpy server internals | The on-phone server scrcpy pushes via adb | Reuse idea | Could study how it captures and encodes, then run it from our own app instead of adb **[inferred]**. |
| [Android Virtual Input for Linux](https://github.com/Rawk/Android-Virtual-Input-for-Linux) | Phone as input device on Linux | Low | Small, input only. |
| [DroidCam](https://github.com/dev47apps/droidcam) | Phone as webcam | Low | `mirrored --web` already does this. |

### 2.3 Phone -> laptop: control the laptop (GNOME Wayland)
| Project | What it is | Fit | Notes |
|---|---|---|---|
| GNOME Remote Desktop (`gnome-remote-desktop`, `grdctl`) | Built-in RDP and VNC server using portals/PipeWire | **High** | Already the native path on GNOME Wayland **[sourced]**. Pair with any Android RDP/VNC client. Specific Android client not confirmed **[unverified]**. |
| [lamco-rdp-server](https://github.com/lamco-admin/lamco-rdp-server) | Rust, IronRDP, Wayland via portal + PipeWire, H.264, VA-API/NVENC | Medium | Newer, claims GNOME/KDE/Sway/Hyprland. Maturity **[unverified]**. |
| [Glass](https://github.com/Ntarasiuk/glass) | WebRTC/QUIC, ~20 ms claimed, portal + PipeWire, uinput, MIT, beta | Medium | Works from a phone browser, so no app. Latency claim is self-reported; primary platform is Mac. |
| [Sunshine](https://github.com/LizardByte/Sunshine) + Moonlight (Android) | Game-stream host and client | Medium | Mature, low latency. Wayland via portal/KWin/wlroots; portal needs one-time approval, then a restore token. Heavy for a battery-sensitive daily use, built for gaming. |
| [RustDesk](https://rustdesk.com/) | Remote desktop incl. Android client | Reference | Code read 2026-12-04: supports direct IP without a relay, Wayland portal capture, and adb-free Android control. AGPL-3.0, no Bluetooth or Wi-Fi Direct found. |
| wayvnc | VNC for wlroots | **Out** | Does not support GNOME **[sourced]**. |
| Waypipe | Forwards single Wayland apps | Out | Needs a Wayland client; Android can't be one **[sourced]**. |

Input injection on Wayland (touchpad, keyboard from phone) normally goes
through the RemoteDesktop portal or `uinput`/libei **[inferred]**; this is
how Sunshine and Glass do it.

### 2.4 Transports for short range
| Transport | Reality | Verdict |
|---|---|---|
| Same LAN / phone hotspot | Works today (`mirrored`). Needs an IP network, not necessarily a router. | Primary |
| Wi-Fi Direct (P2P) | Android has `WifiP2pManager`; Linux side is `wpa_supplicant` P2P via `wpa_cli`. Community recipes exist but are old and fiddly, and an invitation/persistent-group bug is documented **[sourced]**. Needs a chip/driver with P2P support **[unverified]**. | Worth a spike; best no-router path with real bandwidth |
| Wi-Fi Aware (NAN) | Android exposes `WifiAwareManager`. No evidence found of Linux-side support. | Park |
| Bluetooth Classic RFCOMM | Android API since early versions. Basic-rate ~0.2-0.8 Mbps, EDR higher; no measured Android/Linux numbers found **[sourced theory only]**. | Control channel yes; video no |
| BLE L2CAP CoC | Android 10+. About 0.8-1.4 Mbps theoretical **[sourced]**. | Control + wake-up only |
| USB (adb or AOA) | Fastest, most reliable. | Fallback and bootstrap |

Conclusion for Bluetooth **[inferred]**: it cannot carry a usable
full-screen video stream. Use it for discovery, pairing, wake-up and low-rate
control (keys, media, notifications), and use Wi-Fi Direct or the hotspot for
video. The "mirror over Bluetooth" wish needs to be reshaped to "Bluetooth
wakes and negotiates, Wi-Fi carries the pixels."

### 2.5 Nearby-discovery building blocks
| Project | Why it matters |
|---|---|
| [RQuickShare](https://github.com/Martichou/rquickshare) (Rust, GPL-3.0) | Working open implementation of Google's Quick Share protocol on Linux. Shows how BLE advertising + mDNS + Wi-Fi Direct can be combined for discovery and transfer. Good code to read for the transport-negotiation part. |
| Fero / NearShare | Smaller projects using a Bluetooth advertisement to make the phone reveal itself over mDNS, per search summaries **[unverified]**. |
| Avahi / mDNS (already in KDE Connect's LAN backend) | Standard discovery, but see the multicast-lock battery issue above. |

## 3. What the research suggests (not a decision)
- **Keep:** `scrcpy`/`mirrored` as the laptop -> phone path over USB and
  Wi-Fi for now. It works and is battery-neutral on the phone when idle.
- **Reuse, don't build:** GNOME Remote Desktop for phone -> laptop screen and
  control. It is already on this system's desktop stack. A custom stack only
  makes sense if its battery or latency is not acceptable.
- **Build ourselves:** the small, lean control plane that KDE Connect did
  badly: a battery-conscious phone app and a socket-activated laptop daemon
  for media, notifications, clipboard, files, commands, and dev-setup
  actions. Take the packet/pairing ideas from the KDE Connect protocol.
- **Spike next, in this order:** (1) Wi-Fi Direct between this laptop and the
  phone with `wpa_supplicant` P2P; (2) RemotePhone as proof that an
  adb-free, app-based mirror works on this phone; (3) Linksy source review;
  (4) GNOME Remote Desktop + an Android RDP client from the phone.

## 4. What I could not confirm
- Wi-Fi Direct with the actual phone (the laptop's card reports P2P support, checked 2026-12-23).
- Any measured Bluetooth throughput on Android <-> Linux.
- Battery comparison between KDE Connect, Valent/GSConnect, Linksy.
- Linksy's license, repo and transport; RemotePhone's code quality and
  security model.
- Which Android RDP/VNC client works best with GNOME Remote Desktop.
- Phone model and Android version (needed for Wi-Fi Direct and background
  limits).

## 5. Sources
- KDE bugs: [527012](https://bugs.kde.org/show_bug.cgi?id=527012),
  [442782](https://bugs.kde.org/show_bug.cgi?id=442782),
  [345102](https://bugs.kde.org/show_bug.cgi?id=345102),
  [394818](https://bugs.kde.org/show_bug.cgi?id=394818),
  [514881](https://bugs.kde.org/show_bug.cgi?id=514881),
  [399236](https://bugs.kde.org/show_bug.cgi?id=399236)
- [AlternativeTo: KDE Connect alternatives](https://alternativeto.net/software/kde-connect/?license=free)
- [Valent overview](https://www.linuxlinks.com/valent-connect-control-sync-devices/), [Valent repo](https://github.com/andyholmes/valent)
- [Linksy (linuxiac)](https://linuxiac.com/meet-linksy-a-kde-connect-alternative-with-more-features/)
- [scrcpy](https://scrcpy.dev/), [RemotePhone](https://github.com/j-fuentes/remote-phone)
- [lamco-rdp-server](https://github.com/lamco-admin/lamco-rdp-server), [Glass](https://github.com/Ntarasiuk/glass), [Sunshine docs](https://docs.lizardbyte.dev/projects/sunshine)
- [wayvnc man page](https://man.archlinux.org/man/wayvnc.1), [KDE discuss: headless GNOME RDP/VNC and waypipe](https://discuss.kde.org/t/do-kde-developers-expect-everyone-to-just-use-waypipe-and-forget-about-using-vnc-rdp-if-kwin-is-running-in-headless-mode/27406)
- [Wi-Fi Direct on Linux/Android](https://copyprogramming.com/howto/how-to-set-up-a-wifi-direct-connection-between-android-and-linux), [Wifi-Direct-on-Linux](https://github.com/NaniteFactory/Wifi-Direct-on-Linux)
- [BLE throughput primer](https://interrupt.memfault.com/blog/ble-throughput-primer)
- [RQuickShare](https://github.com/Martichou/rquickshare)
