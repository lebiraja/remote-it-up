# remote-it-up: plan (awaiting Lebi's confirmation)

Draft 2026-12-23. Replaces the "rebuild, not wrap" direction in IDEA.md.
Findings come from reading code and this laptop's config. Nothing has been built or run on a phone.

> 2026-12-23: fingerprint for sudo and lock-screen unlock is built first, as `phonesudo/`. Works with Lebi's Nothing Phone (2).

## Direction
Private fork of KDE Connect (desktop daemon + Android app), with `mirrored`
built in, a new UI on both sides, and phone-fingerprint approval for the laptop.
Short range only, no server.

## Findings
| Area | Finding | Where |
|---|---|---|
| Phone <-> laptop lock | The Android app has no lock plugin at all. The desktop one only has a peer on other desktops. | no match for lock packets or DevicePolicyManager in kdeconnect-android f59aade |
| Laptop unlock is unsafe | A `setLocked=false` packet unlocks the session with no further check. Adding phone support as is would let any paired phone unlock without a fingerprint. | `kdeconnect-kde/plugins/lockdevice/lockdeviceplugin.cpp:102` |
| Lock result (suspected bug) | `lockedHint()` is read right after `Lock()`, before the session has had time to lock, so it can report "Remote lock failed" on success. | same function |
| Battery | Upstream now stops mDNS discovery on a timeout and releases the multicast lock. The old drain cause may be fixed already; measure first. | Android `backends/lan/MdnsDiscovery.kt` |
| Battery, remaining | Keepalive on an idle link: first probe after 30 s, then every 10 s. Candidate for tuning. | Android `backends/lan/LanLinkProvider.kt:704` |
| Clipboard on GNOME | Uses KSystemClipboard, which needs a data-control protocol that Mutter does not appear to offer. Likely fix: a small GNOME Shell extension. Unconfirmed. | `plugins/clipboard/clipboardlistener.cpp` |
| Clipboard on Android | Background apps cannot read the clipboard. Phone -> laptop needs a tap or a workaround. | KDE bugs 428167, 436329 |
| Remote input | Uses the RemoteDesktop portal and saves a restore token, so approval should be needed once. | `plugins/mousepad/waylandremoteinput.cpp:178` |
| Android UI | Half migrated: 25 files with Compose, 34 XML layouts. | kdeconnect-android |

## This laptop
GNOME 51.2 Wayland, GDM, ufw active. Bluetooth is currently soft-blocked. No fprintd.
Wi-Fi card reports P2P modes. Android SDK 37, NDK and JDK 17 present.
Build packages missing: kpeople, modemmanager-qt, qt6-connectivity, libfakekey,
plasma-wayland-protocols, sshfs (some may be optional).

## Fingerprint for sudo: existing projects
All are weeks to months old with almost no users, so none should be trusted blindly with PAM.
| Project | Transport | Licence | Note |
|---|---|---|---|
| D3SOX/syauth | Bluetooth LE | MIT | Has Arch packages; screen unlock targets KDE, not GNOME |
| 7emotions/fingerkey | LAN, TLS | MIT | Signed decisions; falls through to password at once if phone absent |
| burtvadr/remote-biometric-authenticator | LAN, TLS | 0BSD | Most careful protocol; GDM and polkit; Android side in progress |
| ndenissov/pam_bio | LAN | Apache-2.0 | Most stars (9) |

Proposed: own KDE Connect plugin + small PAM module, borrowing the signed-challenge design:
key held in Android Keystore, usable only after a fingerprint; laptop sends a fresh
one-time challenge including the user and command; phone signs; laptop verifies.
Password always remains as fallback. Installed first on a throwaway PAM service, then sudo.
Boot login stays on password: without it the GNOME keyring would stay locked.

## Hard limits
- No normal Android app can unlock a secure lock screen. The only route is adb entering
  the PIN, so the laptop must hold the PIN and adb must be connected. Needs testing.
- Bluetooth cannot carry the mirror video; it carries control, fingerprint and notifications.
- Wireless adb resets when the phone reboots.

## Phases
0. Build stock desktop + Android, install, record what fails and a battery baseline.
1. Fix reliability and battery; clipboard on GNOME; `mirrored` start/stop from the app.
2. Lock/unlock both ways + fingerprint for sudo, polkit and screen unlock.
3. New desktop UI and phone UI.
4. Wi-Fi Direct for mirroring without a shared network; dev actions.
