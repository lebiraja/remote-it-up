# Architecture

## Overview
A phone app and a laptop service, both forks of KDE Connect, talk directly over Wi-Fi and Bluetooth. A separate root helper on the laptop asks the phone for fingerprint approval of `sudo` and screen unlock. There is no server. The actors are one person, one laptop and one phone.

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
4. The phone shows the command. A fingerprint unlocks a P-256 key for one signature over that request.
5. The helper verifies the signature. For `sudo` PAM succeeds; for the lock screen it calls `loginctl activate` and `unlock-session`.

`kdeconnectd` relays bytes it cannot read or forge. It can drop an approval, not make one.

### Bluetooth and walk-away lock
- The laptop calls phones BlueZ already knows, 3 s after a change and then less and less often, up to every 5 minutes. It never scans.
- Bluetooth stays connected beside Wi-Fi. Approval packets go over every link, numbered so copies are ignored.
- When a trusted phone's Bluetooth link times out, a notice appears and the session locks 8 s later unless the phone returns. Turning Bluetooth off, a phone restart or laptop sleep does not count.

- If the phone comes back after such a lock, the service knocks on root's return socket and the phone asks for a finger. The laptop calls it at least every 45 s for the first 30 minutes after the lock, then every 5 minutes as before. Being near never unlocks.

### Mirroring and webcam
`plugins/mirror` starts `mirrored`, which finds the phone over adb and runs scrcpy. The service passes the address the phone is linked on. The webcam goes to a `v4l2loopback` device that the package loads at boot; apps see it only while the camera is on. The webcam has no sound. It needs USB or wireless debugging on the phone.

The camera window (`app/camera`) reads the same device as any video call would. It lets go of the device while the camera changes, because the driver keeps the picture size as long as someone reads. Closing the window turns the camera off, also for a call that is using it.

### Desktop panel
`gnome/remote-it-up@lebi` runs inside GNOME Shell. It reads the service over D-Bus only when a signal says something changed, and never starts it. It sits above the desktop icons and below every window. The blur is one small picture made from the wallpaper, not a live effect. GNOME turns it off on the lock screen. GNOME gives extensions no access to dropped files, so files are chosen in a dialog. Its colours are not the app's: they follow Lebi's Ship Console widgets (a separate project) and live in `stylesheet.css` and `ring.js`.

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
| Approve, power and mirror plugins, walk-away lock | New |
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
| Phone audio stays on the phone | `/usr/share/wireplumber/wireplumber.conf.d/50-remote-it-up.conf` |
| Build only: `JAVA_HOME` (JDK 17), `ANDROID_HOME` | shell |

Ports, private networks only: 1714 to 1764 TCP and UDP on the laptop, 47123 TCP on the phone.
