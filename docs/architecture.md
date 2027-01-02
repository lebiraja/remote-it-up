# Architecture

## Overview
A phone app and a laptop service, both forks of KDE Connect, talk directly over Wi-Fi and Bluetooth. A separate root helper on the laptop asks the phone for fingerprint approval of `sudo` and screen unlock. There is no server, except a relay of your own if you set up [Away](away/README.md). The actors are one person, one laptop and one phone.

## Tech stack
- Phone: Kotlin, Compose and XML views, Android Keystore, BiometricPrompt. minSdk 31
- Laptop service and app: C++, Qt 6, KDE Frameworks 6, Kirigami/QML, BlueZ and logind over D-Bus
- Approval helper: Rust (`aes-gcm`, `p256`), plus a PAM module in C
- Packaging: one Arch package (`package/PKGBUILD`)
- No database, cache, container or cloud service

## Services and responsibilities
| Part | Job |
|---|---|
| `kdeconnectd` | Pairing, links, plugins. Runs as the user |
| `kdeconnect-app` | Laptop window |
| `phonesudo` | Finds the phone, sends the request, checks the signature. Runs as root, only while asking |
| `pam_phonesudo.so` | Shows the sudo password prompt and runs `phonesudo auth` beside it |
| Phone `BackgroundService` | Holds links, owns `Approver` and `DirectListener` |
| Phone `plugins/approve` | Fingerprint sheet, keys, both approval routes |

## Full application flow
```text
 LAPTOP                                              PHONE
 ┌───────────────────────┐                ┌──────────────────────────┐
 │ sudo ─ PAM module     │                │ ApproveActivity          │
 │ GDM  ─ pam_exec       │                │  fingerprint sheet       │
 └──────────┬────────────┘                └────────────▲─────────────┘
            ↓                                          │
 ┌───────────────────────┐   TCP 47123    ┌────────────┴─────────────┐
 │ phonesudo (root)      ├───────────────→│ DirectListener → Approver│
 └──────────┬────────────┘   direct       └────────────▲─────────────┘
            │ local socket, root only                  │
            ↓                                          │
 ┌───────────────────────┐ Wi-Fi and BT   ┌────────────┴─────────────┐
 │ kdeconnectd           │←──────────────→│ BackgroundService        │
 │  plugins              │   packets      │  plugins                 │
 └──────────▲────────────┘                └────────────▲─────────────┘
            │ D-Bus                                    │
 ┌──────────┴────────────┐                ┌────────────┴─────────────┐
 │ kdeconnect-app        │                │ Phone screens            │
 └───────────────────────┘                └──────────────────────────┘
```

### Approval
1. PAM starts `phonesudo`. The password prompt is usable from the first moment.
2. The helper looks for the phone on the service's sockets, last known addresses, the default gateway, mDNS and USB.
3. It sends the exact command and a one-time nonce, encrypted with AES-256-GCM.
4. The phone checks that the laptop is near: a live Bluetooth link to it, the USB cable, or a connection over the phone's own hotspot (`Proximity.kt`). The same Wi-Fi is not enough. Unlocking the screen skips this check.
5. The phone shows the command. A fingerprint unlocks a P-256 key for one signature over that request.
6. The helper verifies the signature. For `sudo` PAM succeeds; for the lock screen it calls `loginctl activate` and `unlock-session`.

`kdeconnectd` relays bytes it cannot read or forge. It can drop an approval, not make one.

### Away: from other networks
Optional. The laptop's carrier (`away/carrier`, user unit `remote-it-up-away`) and the phone's (`away/Carrier.kt`) both call the relay (`away/relay`, a Cloudflare Worker). Inside runs TLS 1.3 with the pairing certificates, split into streams for the link, the screen and files. `AwayLinkProvider` and `AwayLink` hand the link to KDE Connect only after the fingerprint, and `awayrules.cpp` and `AwayRules.kt` decide about every packet. The guardian (`away/guardian`) looks after the Wi-Fi and is off by default. Start at [away/README.md](away/README.md), the contract is [away/protocol.md](away/protocol.md).

### Bluetooth and walk-away lock
- The laptop calls phones BlueZ already knows, 3 s after a change and then less and less often, up to every 5 minutes. It never scans.
- Bluetooth stays connected beside Wi-Fi. Approval packets go over every link, numbered so copies are ignored.
- When a trusted phone's Bluetooth link times out, a notice appears and the session locks 8 s later unless the phone returns. Turning Bluetooth off, a phone restart or laptop sleep does not count.

- If the phone comes back after such a lock, the service knocks on root's return socket and the phone asks for a finger. The laptop calls it at least every 45 s for the first 30 minutes after the lock, then every 5 minutes as before. Being near never unlocks.

### Mirroring and webcam
`plugins/mirror` starts `mirrored`, which finds the phone over adb and runs scrcpy. The service passes the address the phone is linked on. The webcam goes to a `v4l2loopback` device that the package loads at boot; apps see it only while the camera is on. The webcam has no sound. It needs USB or wireless debugging on the phone.

The mirrored screen looks like a phone: `gnome/remote-it-up@lebi/mirror.js` rounds the corners of scrcpy's window, puts a body around it and shows a bar above it while the pointer is near the top, with close, minimize, back, home and recent apps. The buttons type scrcpy's own shortcuts (Alt and a letter), so a changed `--shortcut-mod` breaks them. The bar and the body move the window, the body's corners resize it. The extension leaves a file, `$XDG_RUNTIME_DIR/remote-it-up-frame`; only then does `mirrored` start scrcpy without a title bar and as `org.kde.remoteitup.mirror`. Without the extension the window is scrcpy's own.

The webcam can be turned, mirrored and switched to the other camera during a call: on the app's Webcam page (`app/qml/WebcamPage.qml`), in the camera window, or in the top-bar menu (`gnome/remote-it-up@lebi/webcam.js`), which shows only while the webcam is on. The service writes `<back|front> <turn>` to `mirrored`, which starts scrcpy again with that view. Meanwhile `keep_format` of v4l2loopback holds the device; without it the app loses the webcam for good. It is cleared at the end, or apps would list a webcam that is off. The picture is always 1920x1080, because the size cannot change while an app reads: for 90 and 270 degrees `mirrored` asks for a 2592x1944 picture and cuts an upright 1080x1920 strip out of it. A phone without that camera size cannot be turned upright.

The camera window (`app/camera`) reads the same device as a video call. The driver (0.15) lets one program read at a time, so the window shows nothing while a call uses the webcam, and the other way round. The Webcam page shows the picture too, but lets go of it as soon as another window is used, and says when another app has it. It lets go of the device while the camera changes. Closing the window turns the camera off, also for a call that is using it.

### Laptop screen
On the laptop (`kdeconnect-kde/plugins/laptopscreen`), `LaptopScreenPlugin` checks preconditions, runs challenge-response authentication (`ScreenAuth`), shows a 60 s "Allow / Do not allow" notification the first time, and keeps the accepted key in the pairing record so unpairing removes it. Each session starts `remote-it-up-screen` (`screenhelper.cpp`), which runs `gnome-remote-desktop-daemon` (`ScreenServer`) inside a private user and network namespace (`CLONE_NEWUSER | CLONE_NEWNET`, loopback only) with a one-time password, certificate, and its own settings. `ScreenGate` opens one port (1730 to 1738) on the address facing the phone, speaks TLS 1.3 only, accepts only the phone's pairing certificate and address, waits 20 s, takes one connection, and closes after 3 failures. `ScreenRelay` copies bytes between the gate socket and a socket pre-created inside the private namespace. Locking, sleep, Stop on the laptop, or leaving the phone app for a minute ends the session; a dropped connection may return within 20 s without a new signature. Nothing runs or listens while idle.

On the phone (`kdeconnect-android/src/main/java/org/kde/kdeconnect/plugins/laptopscreen`), `LaptopScreenPlugin` adds the Screen button on the device page (`LaptopScreenActivity`) and bridges packets to `ScreenSession`. `ScreenSession` drives the session state machine, challenge signing with the Keystore EC P-256 key (no prompt; it only signs while the phone is unlocked), reconnection within 20 s, and the 1-minute background timeout. `GateClient` connects to the laptop's gate over TLS 1.3 with the phone's pairing certificate and exposes a local Unix socket. `RdpConnection` hands that socket to `Rdp`, the JNI wrapper for `libriurdp.so` (`rdp/riu_rdp.c` and FreeRDP), which decodes the stream onto a `Surface` and sends input events. `ScreenView` hosts the `SurfaceView` and input connection, `Gestures` maps touch, pinch-zoom, and pointer gestures, and `Typing` handles special keys, sticky modifiers, and text input (emoji cannot be typed). Sound, picture quality choice, and a second monitor are not built yet.

### Notes
Edge Notes is Lebi's own recorder app for the phone. `plugins/notes` on the laptop asks for the list 3 s after the phone connects (at most every 10 minutes) and when the phone says something changed. It then fetches what is new, one note at a time, and the recordings after the texts. Recordings only come over Wi-Fi, and only while 2 GB stay free. Nothing polls.

- A note is copied once it is finished: transcript, speakers and summary. While it is summarized again, the laptop keeps the copy it has.
- A note deleted on the phone stays on the laptop, marked as no longer on the phone.
- A note moved into the diary is removed from the laptop. Edge Notes remembers such notes even after they are deleted, and the laptop asks again after each recording, in case one moved meanwhile.
- A note deleted on the laptop but still on the phone is copied again.
- The copies are ordinary files, readable by this user only. They are not encrypted.
- Any laptop paired with the phone can ask for the notes. Turn the plugin off for a device that should not have them.

### Desktop panel
`gnome/remote-it-up@lebi` runs inside GNOME Shell. It reads the service over D-Bus only when a signal says something changed, and never starts it. It sits above the desktop icons and below every window. The blur is one small picture made from the wallpaper, not a live effect. GNOME turns it off on the lock screen. GNOME gives extensions no access to dropped files, so files are chosen in a dialog. Its colours are not the app's: they follow Lebi's Ship Console widgets (a separate project) and live in `stylesheet.css` and `ring.js`. A second, small panel at the bottom left shows the three newest notes from the index file, and hides on a screen too low for both.

## Code layering
```text
 Laptop                               Phone
 ┌────────────────────────┐           ┌────────────────────────┐
 │ app/qml                │           │ ui/, plugins/*Activity │
 └───────────┬────────────┘           └───────────┬────────────┘
             ↓ D-Bus                              ↓
 ┌────────────────────────┐           ┌────────────────────────┐
 │ plugins/*              │           │ plugins/*Plugin        │
 └───────────┬────────────┘           └───────────┬────────────┘
             ↓                                    ↓
 ┌────────────────────────┐           ┌────────────────────────┐
 │ core/device            │           │ Device                 │
 └───────────┬────────────┘           └───────────┬────────────┘
             ↓                                    ↓
 ┌────────────────────────┐           ┌────────────────────────┐
 │ core/backends/lan, bt  │           │ backends/lan, bluetooth│
 └────────────────────────┘           └────────────────────────┘
```

## Data models
- **KDE Connect pairing:** device id, name and certificate on each side. Managed by upstream code.
- **Approval pairing, laptop:** `/etc/phonesudo/config.json`, root only: channel key, the phone's public key, last addresses.
- **Approval pairing, phone:** two Keystore entries that cannot be read out. `remoteitup.approve` signs and needs a fingerprint every time; enrolling a new finger destroys it. `remoteitup.channel` encrypts.
- The two pairings are separate. Either can be removed without the other.

## What differs from upstream
| Area | Change |
|---|---|
| Bluetooth | On by default, no scanning, calls known phones only |
| Lock plugin | Remote lock allowed, remote unlock removed |
| LAN | A dead connection is dropped after 10 s, not 60 s |
| GNOME | Service runs on Xwayland so clipboard sync works; touchpad still uses the Wayland portal |
| Approve, power, mirror and notes plugins, walk-away lock | New |
| Design | New palette, type, icons and layouts |
| Phone app | Own id `dev.remoteitup`, signed with this machine's key |

## External integrations
None over the internet for the link itself. The phone app can fetch album covers from a web address the player reports, as upstream does. Locally: BlueZ, logind, GDM, PAM, WirePlumber, adb (pairing only).

## Environment and config
No environment variables are required at run time.

| Setting | Where |
|---|---|
| `lock_when_phone_leaves=false` turns off the walk-away lock | `~/.config/kdeconnect/config` |
| Approval pairing | `/etc/phonesudo/` |
| PAM lines | `/etc/pam.d/sudo`, `/etc/pam.d/gdm-password` |
| Webcam driver | `/usr/lib/modprobe.d/remote-it-up.conf`, `/usr/lib/modules-load.d/remote-it-up.conf` |
| Service at normal priority, against CachyOS' own rule | `/etc/ananicy.d/zz-remote-it-up.rules` |
| Phone audio stays on the phone | `/usr/share/wireplumber/wireplumber.conf.d/50-remote-it-up.conf` |
| Build only: `JAVA_HOME` (JDK 17), `ANDROID_HOME` | shell |

Ports, private networks only: 1714 to 1764 TCP and UDP on the laptop, 47123 TCP on the phone.
