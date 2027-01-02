# Remote It Up

Your phone and your laptop as one. Approve `sudo` with your fingerprint, control either one from the other, and move files between them. A fork of KDE Connect with its own design.

Near each other they talk directly over Wi-Fi, hotspot, Bluetooth or USB: no server, no account, no internet needed. If you want, you can also reach the laptop from anywhere, through a small relay in your own Cloudflare account.

![Laptop page on the phone](design/phone-dark.png) ![Media page](design/media-dark.png)

## What it does
**Fingerprint**
- Approve `sudo` and unlock the laptop with the phone's fingerprint reader. The password always works too.
- `sudo` is approved only when the phone is really near: Bluetooth, cable or the phone's hotspot.
- The screen locks when the phone leaves Bluetooth range, and the phone asks for your finger when it returns.

**Control**
- See and control the laptop's screen from the phone with one tap. GNOME only.
- See and control the phone's screen from the laptop, or use its camera as a webcam.
- Touchpad and keyboard, media and speakers, slide clicker, saved commands.
- Lock, sleep, restart or shut down the laptop.

**Share**
- Files both ways. Look through the laptop's folders on the phone and fetch what you need; a broken download goes on where it stopped.
- Clipboard, notifications, SMS.
- The phone on the GNOME desktop: battery, notifications and quick buttons.
- Notes and recordings from Edge Notes, copied to the laptop.

**Away, from any network** (optional)
- The laptop's screen, files, touchpad and media while you are out, after a fingerprint for every call.
- Only your two devices get in. Phone and laptop encrypt everything between them, so Cloudflare cannot read it.
- [How to use it](docs/away/guide.md) and [how to set it up with your own Cloudflare account](docs/away/setup.md).

## Before you use it
- **Experimental.** It adds a module to PAM, which decides who gets `sudo` and past the lock screen. No independent person has reviewed it, nor Away. Keep a root shell open the first time you run `sudo phonesudo enable`, and read [SECURITY.md](SECURITY.md).
- Built for one setup: Arch Linux (CachyOS) with GNOME on Wayland, and an Android 12+ phone. Other systems are untested.
- The laptop package replaces `kdeconnect`; the two cannot be installed together.
- There are no ready-made downloads. You build it yourself.
- Notes and recordings come from Edge Notes, a separate app that is not public. Without it that page stays empty; nothing else needs it.

## Get started
1. Build and install the laptop package, the desktop panel and the phone app: [docs/build.md](docs/build.md).
2. Pair both on the same Wi-Fi.
3. For fingerprint approval: connect the cable, then `sudo phonesudo pair`, `sudo phonesudo test` and `sudo phonesudo enable`.
4. For other networks: [docs/away/setup.md](docs/away/setup.md), about 20 minutes.

## Documents
| File | Answers |
|---|---|
| [docs/build.md](docs/build.md) | How to build, install and test it |
| [docs/architecture.md](docs/architecture.md) | How it fits together |
| [docs/away/](docs/away/README.md) | Everything about using it from other networks |
| [docs/laptop-screen.md](docs/laptop-screen.md) | The laptop's screen on the phone |
| [docs/API.md](docs/API.md) | What the parts say to each other |
| [SECURITY.md](SECURITY.md) | What holds, what does not, how to report a problem |
| [VERSIONS.md](VERSIONS.md) | What is new |
| [HANDOVER.md](HANDOVER.md) | Where the work stands |

## What is where
| Folder | What it is |
|---|---|
| `kdeconnect-android/` | Phone app, a fork of KDE Connect Android. Installs as `dev.remoteitup` |
| `kdeconnect-kde/` | Laptop service and app, a fork of KDE Connect |
| `phonesudo/laptop/` | Root helper and PAM module for fingerprint approval |
| `phonesudo/android/` | The first, separate phone app. Replaced by `plugins/approve`, kept for reference |
| `away/` | The relay for Cloudflare, the laptop's line to it, and a guardian for its Wi-Fi |
| `mirror/` | `mirrored`, the script behind mirroring and the webcam |
| `gnome/` | GNOME extension: the phone panel, the notes, and the sign that Away is on |
| `package/` | One Arch package for the whole laptop side |
| `tools/` | `away-check`: can a network reach the relay? |
| `design/` | Screenshots |

## Licence
GPL-2.0-only OR GPL-3.0-only OR LicenseRef-KDE-Accepted-GPL, the same as KDE Connect, for everything in this repo unless a file says otherwise. The texts are in [LICENSES](LICENSES), and [LICENSE](LICENSE) is version 3. Upstream's authors keep their copyright; `docs/build.md` names the commits the forks start from.

IBM Plex is under the SIL Open Font License. Lucide icons are under ISC, some of them under MIT (`ISC-Lucide.txt` in each fork's `LICENSES`). This project is not affiliated with KDE.

When the phone app is built with its laptop screen part, the app as a whole is under GPL version 3, because that part contains OpenSSL (Apache-2.0). That part also contains FreeRDP (Apache-2.0) and uriparser (BSD-3-Clause).
