# Handover, 2026-12-31

## What we're building
A phone and laptop link that works only at short range: control each one from the other, approve `sudo` and unlock with the phone's fingerprint, and lock when the phone leaves. Low battery use, reliable, with its own design.

## The journey
Started as a rebuild (`IDEA.md`), then became a fork of KDE Connect plus Lebi's `mirrored` script (`PLAN.md`). Fingerprint approval came first as a separate app, then moved into the fork. Bluetooth backup, walk-away lock and the new design followed. Reasons are in `DECISIONS.md`.

## Current state
- **Working on the real devices:** pairing over Wi-Fi and Bluetooth together, fingerprint `sudo`, fingerprint lock-screen unlock, Super+L, the laptop's screen on the phone.
- **Installed:** laptop package 0.7.1-1, the phone app with the notes plugin, Edge Notes with the notes provider, and the desktop widgets.
- **Tested on an emulator only:** copying notes; the redesigned touchpad, media and speakers pages.
- **Not tested for real:** mouse movement, two-finger gestures, switching speakers, walk-away lock, clipboard from the phone, mounting phone files, a day of battery.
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
6. **Everything from another network, `docs/away/`.** Built and tried on an emulator, branch `feat/away`, not merged:
   1. Lebi reviews and approves it. It touches keys and sign-in.
   2. Install the app on the phone with Lebi's OK. Try PR #36 too: `sudo` with Bluetooth on and off.
   3. Lebi picks the subdomain and signs in to Cloudflare. Then `docs/away/setup.md`, steps 3 to 9.
   4. On the campus: `tools/away-check` and the campus rules, then measure (`docs/away/roadmap.md`, section 2).
   5. Not built yet: picture steps for a slow line, the phone left behind, commands and power with a fingerprint per use, the sign-in helper.
7. Wi-Fi Direct for mirroring without a shared network. Tried and possible, see `docs/wifi-direct.md`.

## Cold-start context
Everything is in this repo; both forks are ordinary folders. Build with `docs/build.md`. The phone design pieces are `LinkScene.kt`, `TouchpadView.kt`, `LaptopScreenView.kt` and the `riu_*` resources; new pages should reuse them. Test on an emulator in a private network namespace, not on Lebi's phone, unless Lebi agrees first.
