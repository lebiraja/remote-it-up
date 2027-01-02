# Handover, 2027-01-02

## What we're building
A phone and laptop link, short range first, and from other networks through an own relay: control each one from the other, approve `sudo` and unlock with the phone's fingerprint, and lock when the phone leaves. Low battery use, reliable, with its own design.

## The journey
Started as a rebuild (`IDEA.md`), then became a fork of KDE Connect plus Lebi's `mirrored` script (`PLAN.md`). Fingerprint approval came first as a separate app, then moved into the fork. Bluetooth backup, walk-away lock and the new design followed. Reasons are in `DECISIONS.md`.

## Current state
- **Working on the real devices:** pairing over Wi-Fi and Bluetooth together, fingerprint `sudo`, fingerprint lock-screen unlock, Super+L, the laptop's screen on the phone, and Away: all of `docs/away/guide.md` from mobile data.
- **Installed:** laptop package and phone app built from `main` on 2027-01-02 (the package still calls itself 0.7.1-1), the relay on Lebi's subdomain, Edge Notes with the notes provider, and the desktop widgets.
- **Tested on an emulator only:** copying notes; the redesigned touchpad, media and speakers pages.
- **Not tested for real:** `sudo` with Bluetooth off, Away on a campus network or a slow line, the guardian, the top bar sign, mouse movement, two-finger gestures, switching speakers, walk-away lock, clipboard from the phone, mounting phone files, a day of battery.
- **Old layout still:** commands and settings pages on the phone; inner pages of the laptop app.

## Locked decisions
See `DECISIONS.md`. Above all: short range first, an own relay as the only other way in, the password always works, being paired is never enough to unlock.

## Rules that bite
See "Hard rules" and "Testing traps" in `CLAUDE.md`.

## Plan location
`PLAN.md`

## Exact next steps
1. Laptop screen: sound and picture quality, issue #28.
2. With Lebi's go-ahead, test the touchpad and speakers page on the real phone.
3. Redo the commands page: `kdeconnect-android/src/main/java/org/kde/kdeconnect/plugins/runcommand/`.
4. Redo the settings pages: `ui/SettingsFragment.kt`, `ui/PluginSettingsActivity`.
5. Try package 0.3.0 on the real devices: notes, camera window, power, webcam in a call, walking away and back.
6. **Everything from another network, `docs/away/`.** Works on the real phone, set up on Lebi's account, merged:
   1. Try `sudo` with Bluetooth on and off.
   2. With Lebi's OK, update the GNOME extension on the laptop, for the sign in the top bar.
   3. On the campus: `tools/away-check` and the campus rules, then measure (`docs/away/roadmap.md`, section 2).
   4. Not built yet: a button to switch Away on, picture steps for a slow line, going on with a broken upload, the phone left behind, commands and power with a fingerprint per use, the sign-in helper.
7. Wi-Fi Direct for mirroring without a shared network. Tried and possible, see `docs/wifi-direct.md`.

## Cold-start context
Everything is in this repo; both forks are ordinary folders. Build with `docs/build.md`. The phone design pieces are `LinkScene.kt`, `TouchpadView.kt`, `LaptopScreenView.kt` and the `riu_*` resources; new pages should reuse them. Test on an emulator in a private network namespace, not on Lebi's phone, unless Lebi agrees first.
