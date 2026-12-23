# Fixes

## 2026-12-24 Touchpad always opened with the keyboard over half of it
- Cause: `MousePadActivity` defaulted `pref_mousepad_show_keyboard` to on, while the settings page shows it as off.
- Fix: both default to off. The setting still works.

## 2026-12-24 Phone audio played on the laptop
- Cause: with Bluetooth connected, the phone used the laptop as a speaker (A2DP sink).
- Fix: `package/50-remote-it-up.conf` removes the speaker and hands-free roles. Headphones and `mirrored` are not affected.

## 2026-12-24 Approvals failed for up to a minute after Wi-Fi died
- Cause: the dead Wi-Fi link was still preferred over Bluetooth.
- Fix: approval packets go over every link, numbered so that copies are ignored.

## 2026-12-24 Laptop clipboard never reached the phone on GNOME
- Cause: GNOME hides the clipboard from unfocused Wayland apps.
- Fix: the daemon runs on Xwayland under GNOME; the touchpad plugin keeps using Wayland.

## 2026-12-23: phone approval did not unlock the laptop from GDM's login screen
- **Symptom:** fingerprint accepted on the phone, laptop stayed on the password screen.
- **Root cause:** the password was asked on GDM's login screen (tty1), not the desktop's own lock screen (tty2). The code sent only logind `unlock-session`, so the display stayed on tty1. In the reproduction the hidden session also stayed locked.
- **Fix:** `loginctl activate` before `unlock-session`, `phonesudo/laptop/src/main.rs:306`.
- **Verified:** reproduced on this laptop with a transient GDM login screen. Unlock only: tty1, locked. Activate then unlock: tty2, unlocked. No automated test, since it needs a live GDM.
