# Remote It Up

Phone and laptop, linked while they are near each other. Wi-Fi, hotspot, Bluetooth or USB. No server, no account. If you want, also from other networks, through a small relay in your own Cloudflare account.

![Laptop page on the phone](design/phone-dark.png) ![Media page](design/media-dark.png)

- Approve `sudo` and unlock the laptop with the phone's fingerprint reader. The password always works too.
- The screen locks when the phone leaves Bluetooth range, and the phone asks for your finger when it returns.
- Lock, sleep, restart or shut down the laptop from the phone.
- The phone on the GNOME desktop: battery, notifications and quick buttons.
- See and control the phone's screen, or use its camera as a webcam.
- See and control the laptop's screen from the phone with one tap, on the same Wi-Fi, GNOME only.
- Notes and recordings from Edge Notes, copied to the laptop.
- Touchpad and keyboard, media and speakers, clipboard, files both ways, notifications, SMS, saved commands, slide clicker.
- Bluetooth takes over when Wi-Fi drops.
- **Away**, optional: the laptop's screen and files from another network, after a fingerprint. [How to use it](docs/away/guide.md), [how to set it up](docs/away/setup.md).

## Before you use it
- **Experimental.** It adds a module to PAM, which decides who gets `sudo` and past the lock screen. No independent person has reviewed it. Keep a root shell open the first time you run `sudo phonesudo enable`, and read [SECURITY.md](SECURITY.md).
- Built for one setup: Arch Linux (CachyOS) with GNOME on Wayland, and an Android 12+ phone. Other systems are untested.
- The laptop package replaces `kdeconnect`; the two cannot be installed together.
- There are no ready-made downloads. You build it yourself.
- Notes and recordings come from Edge Notes, a separate app that is not public. Without it that page stays empty; nothing else needs it.

## What is where

| Folder | What it is |
|---|---|
| `kdeconnect-android/` | Phone app, a fork of KDE Connect Android. Installs as `dev.remoteitup` |
| `kdeconnect-kde/` | Laptop service and app, a fork of KDE Connect |
| `phonesudo/laptop/` | Root helper and PAM module for fingerprint approval |
| `phonesudo/android/` | The first, separate phone app. Replaced by `plugins/approve`, kept for reference |
| `away/` | The relay for Cloudflare, the laptop's line to it, and a guardian for its Wi-Fi |
| `mirror/` | `mirrored`, the script behind mirroring and the webcam |
| `gnome/` | GNOME extension: the phone panel and the notes on the desktop |
| `package/` | One Arch package for the whole laptop side |
| `design/` | Screenshots |

Start with [docs/build.md](docs/build.md) to build and install, [docs/architecture.md](docs/architecture.md) for how it fits together, and [HANDOVER.md](HANDOVER.md) for where the work stands.

## Licence
GPL-2.0-only OR GPL-3.0-only OR LicenseRef-KDE-Accepted-GPL, the same as KDE Connect, for everything in this repo unless a file says otherwise. The texts are in [LICENSES](LICENSES), and [LICENSE](LICENSE) is version 3. Upstream's authors keep their copyright; `docs/build.md` names the commits the forks start from.

IBM Plex is under the SIL Open Font License. Lucide icons are under ISC, some of them under MIT (`ISC-Lucide.txt` in each fork's `LICENSES`). This project is not affiliated with KDE.

When the phone app is built with its laptop screen part, the app as a whole is under GPL version 3, because that part contains OpenSSL (Apache-2.0). That part also contains FreeRDP (Apache-2.0) and uriparser (BSD-3-Clause).
