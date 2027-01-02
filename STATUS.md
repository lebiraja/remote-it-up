# Status

## [2027-01-02 14:28] — 0.9.0 is on both devices
**What:** Phone app and GNOME extension updated. The laptop package stays at 0.8.0-1, because the service did not change.
**Why:** Asked for by Lebi.
**State:** The app starts and is linked to the laptop, and the laptop waits at the relay. The extension loads at the next login. Nothing new was used on the real devices yet.
**Next:** Try the Away button and the laptop's screen on mobile data.

## [2027-01-02 14:24] — 0.9.0: a button for Away, and the laptop's screen on a slow line
**What:** "Away" on the GNOME desktop panel switches it on and off. On a slow line the phone pauses the laptop's output and asks for one picture at a time. New in the bar: "Save data" and the data used.
**Why:** The two parts of Away that were missing most in daily use.
**State:** Measured on an emulator through the whole Away path, full-screen scrolling, in ms behind the laptop, before and after: 8 Mbit/s 3820 and 233, 4 Mbit/s 9295 and 600, 2 Mbit/s 16264 and 1371, 1 Mbit/s 23334 and 2592. Without a limit it stays at 13 pictures a second or comes back to that. Save data: 1200 down to 51 kB/s. The last change always arrived. 244 phone tests pass (3 more are skipped without the lab), the simulation in `pace_test.c`, 38 extension checks. The button was clicked in a headless GNOME. Not tried: a real phone, a real slow line.
**Next:** Install on both devices, then sound and picture quality (#28).

## [2027-01-02 13:49] — 0.8.1: version number, a wrong message, test tools
**What:** The phone app shows the project's version. "No internet" only when there is none. `ws` in the relay's test tools is pinned to a version without known holes.
**Why:** Left over from the first day with Away.
**State:** 242 phone tests pass (3 more are skipped without the lab), and 22 relay tests. The laptop's code did not change.
**Next:** 0.9.0: switch Away on with a button, and the laptop's screen on a slow line.

## [2027-01-02 13:43] — 0.8.0 installed, README rewritten
**What:** Package 0.8.0 and the newer GNOME extension are on the laptop. The phone already had the newest app. The README covers everything there is now. `docs/build.md` names the two Away programs that have to be built before packing.
**Why:** Asked for by Lebi.
**State:** Everything built from `main` and tested: 20 laptop suites, 239 phone tests, helper 8, carrier 13, guardian 16, relay 22, extension. Installed files checked, the laptop waits at the relay, the phone is linked. The extension loads at the next login. `sudo` with Bluetooth off still not tried on the real phone.
**Next:** A button to switch Away on, then picture steps for a slow line.

## [2027-01-02 13:32] — Away and "`sudo` only near" are merged
**What:** PR #41 merged with Lebi's approval. It contains PR #36. All merged branches are deleted, here and on GitHub. `SECURITY.md` and `docs/architecture.md` now cover Away.
**Why:** Lebi tried Away on the real phone and it works.
**State:** Code is the same as in the last full test run. `sudo` with Bluetooth off was not tried on the real phone. The old branches are in a git bundle on the laptop.
**Next:** A button to switch Away on, then picture steps for a slow line.

## [2027-01-02 13:31] — Away works on the real phone
**What:** Lebi used the laptop from mobile data, with the laptop on another network, through the relay at Cloudflare. New: `docs/away/guide.md` for everyday use, and `docs/away/setup.md` as a full guide for anybody's own Cloudflare account, with example names.
**Why:** Stage 2 of `docs/away/`.
**State:** Seen in the laptop's log: call to open in 3 s including the finger, two screen sessions, unlocking from away, hanging up and signing in again. Lebi says everything works. Not tried: a campus network, a slow line, 30 minutes at a stretch, the guardian on a real Wi-Fi, the sign in the real top bar (the installed extension is older).
**Next:** Lebi's OK to merge PR #41. Then a button to switch Away on, and picture steps for a slow line.

## [2027-01-02 13:03] — The relay is online, and both devices have the new version
**What:** Relay deployed on its subdomain, certificate rule in place, laptop's certificate signed. New package on the laptop, new app on the phone.
**Why:** Stage 0 and steps 3 to 8 of `docs/away/setup.md`.
**State:** Tried from the laptop: no certificate and a foreign one are stopped by Cloudflare's rule, the laptop's own gets through to the relay. The relay still refuses everybody, because its settings wait for the phone's certificate. Nothing of Away was used on the real phone yet.
**Next:** Set up Away on the phone, sign its certificate, open the relay, then try it on mobile data.

## [2027-01-02 12:50] — Away works from end to end, on an emulator
**What:** The phone's and the laptop's side of Away: setup, two Keystore keys, sign-in by fingerprint, the rules, the page, files from the laptop, the laptop's screen through the relay, a guardian for the Wi-Fi.
**Why:** Stages 2 to 5 of `docs/away/`.
**State:** Tried with the real app on an emulator, the real service, carrier and relay code, and a stand-in for Cloudflare's door that asks for certificates. Works: setup, wrong and right finger, files both ways with equal checksums, a 40 MB file over a cut, screen, touch and typing, Wi-Fi to mobile data and back. 20 laptop suites and 239 phone tests pass. Not tried: Cloudflare itself, a real phone, a slow line, the sign in a real GNOME, the guardian on a real Wi-Fi. One open question: the very first picture on a fresh test desktop was incomplete, and it did not happen again.
**Next:** Lebi's approval, then the real phone and `docs/away/setup.md`.

## [2026-12-31 21:47] — `sudo` is approved only when the laptop is near
**What:** The phone wants a live Bluetooth link, the USB cable or its own hotspot before it shows a `sudo` request. Before, any private address was enough. The laptop says "turn on its Bluetooth" and keeps asking for 25 s. Unlocking the screen is unchanged.
**Why:** Stage 1 of `docs/away/`. On a campus Wi-Fi another building counted as near.
**State:** 208 phone tests and 8 helper tests pass. The refusal is tested end to end with a stand-in laptop. The interface name of the real phone's hotspot was read and fits. Not tried on the real phone, not installed, not merged.
**Next:** Lebi tries it and approves the PR.

## [2026-12-31 22:01] — Relay merged, pause until January
**What:** PR #39 merged with Lebi's approval. Work goes on on 4 or 5 January 2027.
**Why:** The next steps need the campus Wi-Fi and Lebi.
**State:** Relay not deployed. PR #36 is open: tests pass, not tried on the phone, not installed.
**Next:** `HANDOVER.md`, step 6.

## [2026-12-31 21:59] — The relay works on the laptop
**What:** `away/relay/`: two seats, client certificates, newest call wins, nothing from an old link reaches a new one. A picture of the whole design in `docs/away/architecture.svg`.
**Why:** Stage 0 of `docs/away/`.
**State:** 22 tests pass in Cloudflare's local engine: strangers, wrong settings, takeover, limits, and TLS 1.3 from device to device through the relay. Not deployed. The certificate check itself is Cloudflare's and was only simulated. No carrier yet, so neither app uses it. `npm audit` reports two problems in `ws`, which only the test tools use.
**Next:** Lebi's approval, then deploying to a subdomain and measuring.

## [2026-12-31 21:53] — Design changed: an own relay on a subdomain
**What:** `docs/away/` now uses a small relay in Lebi's Cloudflare account instead of Cloudflare Mesh. `tools/away-check` only needs TCP 443 now, and can try the own subdomain.
**Why:** Lebi's idea. No second app and no VPN on the phone.
**State:** Design only, not reviewed by anybody else. Checked in Cloudflare's documentation: client certificates work on every plan, and the free limits are enough for one relay. Nothing was created on the domain.
**Next:** Build and test the relay on the laptop.

## [2026-12-31 22:30] — Design for other networks, over Cloudflare Mesh
**What:** `docs/away/`: architecture, network, features and rights, security, about 60 failures, setup, stages. `tools/away-check` tests whether a network lets the Mesh through. The "no relay, no account" rule now has this one exception. Replaces `docs/remote-access.md`.
**Why:** Asked for by Lebi, who also chose Cloudflare.
**State:** Design only. An earlier version with an own tunnel and server was tested in a simulated network and reviewed by two other models; the Cloudflare version was not. Nothing has run over Cloudflare. `away-check` was run on a phone hotspot (both ways open, 33 to 43 ms) and without a network. The old prototype is in `~/.local/share/remote-it-up/away-proof/`.
**Next:** Stage 0 with Lebi, then stage 2.

## [2026-12-31 18:40] — Plan for using everything from another network
**What:** `docs/remote-access.md`: one WireGuard tunnel for all features, the problem and fix for each feature, 17 problems, error messages, edge cases, stages.
**Why:** Asked for by Lebi.
**State:** Plan only, no code changed. Two copies of the laptop service were linked through a tunnel in a sealed test network: works up to 600 ms of delay, fails at 1000 ms, and does not come back after 50 s without signal. The phone app was read, not tested. The scripts are in `~/.local/share/remote-it-up/tunnel-proof/`.
**Next:** Lebi's five decisions in section 12, then stage 0: can the laptop be reached from outside at all?

## [2026-12-31 18:05] — Laptop screen opens with one tap
**What:** No fingerprint for each session any more. The phone signs with a new Keystore key that only works while the phone is unlocked. Package 0.7.1-1 is installed.
**Why:** Lebi wants it to open like `mirrored`.
**State:** Works on the real phone: opened twice in a row, each within about 3 seconds, and nothing was asked. 18 of 18 laptop test programs and 202 phone tests pass. PR #32 merged with Lebi's approval.
**Next:** Sound and picture quality. Still to watch in use: battery, a phone call or a locked laptop during a session.

## [2026-12-31 17:55] — Laptop screen works on the real phone, merged, 0.7.0 installed
**What:** PR #30 merged after Lebi tried it. Package 0.7.0-1 and the new phone app are installed, the service was restarted.
**Why:** Asked for by Lebi.
**State:** On the phone's hotspot: about 51 pictures a second with a moving test window, 11 ms network delay, about 10% of one laptop core, no open port during the session. Lebi tested it and it works. Not measured: touch position on the real phone (the try was in touchpad mode), delay from finger to picture, battery. Not tried: a real lock screen, a phone call, an external monitor.
**Next:** Log out and in once for the new panel button. Then sound and picture quality.

## [2026-12-31 17:45] — The laptop's screen is in both apps
**What:** Stages 2 to 5 of the laptop screen, and most of 6. A Screen button on the phone's laptop page, fingerprint for each session, one question on the laptop the first time, touch, touchpad mode, zoom, keyboard with extra keys, look only, lock, unlock and go on. Stop in the notification, the laptop app and the desktop panel. Package version 0.7.0.
**Why:** Asked for by Lebi: one app for everything, and better than the trial.
**State:** Works end to end between a headless GNOME and an emulator, also after 5 s of airplane mode, a killed server, lock and sleep (login service played by a stand-in). All 18 laptop test programs pass. Not merged: the sign-in needs Lebi's approval. Not tried: a real phone, its video chip, delay over Wi-Fi, battery, a real lock screen, an external monitor. Not built: sound, picture quality.
**Next:** Lebi's approval, then the real phone.

## [2026-12-31 16:50] — Laptop screen on the phone: the first trial works
**What:** Stage 1 of the plan. `gnome-remote-desktop` in a private network, a gate that only lets the paired phone in, and FreeRDP in a bare Android test app. Design, numbers and traps in `docs/laptop-screen.md`. No code in the apps yet.
**Why:** Asked for by Lebi: see and control the laptop from the phone, and only from the paired phone.
**State:** Works between a headless GNOME and an emulator: right picture, exact touch, 31 to 39 ms without Wi-Fi, 42 to 45 pictures a second. All break-in tries were refused. Not tried: a real phone, locking during a session, battery.
**Next:** The same test app on Lebi's phone, then the laptop plugin.

## [2026-12-31 16:00] — Ready to be a public repo
**What:** One licence for everything and the Lucide notice, bug and source links that lead here instead of to KDE, the pairing key out of the process list, README warnings, `SECURITY.md`, a note on top of both forks' READMEs. The desktop panel picture is gone, because of its wallpaper. Package 0.6.1-1, built, not installed.
**Why:** Lebi wants the project to be open source.
**State:** Phone 164, laptop 16, helper 8 tests and the widget checks pass. gitleaks found nothing in all commits. Pairing opened on an emulator with the new helper. Not tried: a full pairing and approval on the real phone with 0.6.1. The old panel pictures are still in the git history.
**Next:** Install 0.6.1 and the new phone app. A new panel picture with a wallpaper of our own.

## [2026-12-27 22:50] — Webcam page in the app, and a mirrored picture
**What:** The app has one Webcam row, in place of the two that turned a camera on. Its page has the live picture, on and off, back or front, turn and mirror. Mirror is in the camera window and the top-bar menu too. Remembered for each camera. Package 0.6.0-1.
**Why:** Asked for by Lebi: mirror the picture, and have it all in the laptop app.
**State:** All 15 laptop test programs and the widget checks pass. The page was clicked through with a stand-in service. The live picture was tried on the real driver next to another reader. Not tried: mirroring with the real phone, the page inside the running app.
**Next:** Install 0.6.0 and restart the service; it keeps running the old version otherwise.

## [2026-12-27 22:30] — Turn the webcam's picture during a call
**What:** A turn button in the camera window and the widget, and a top-bar menu while the webcam is on (turn, switch, off). Remembered for each camera. Package 0.5.0-1.
**Why:** Asked for by Lebi: the picture is sideways when the phone stands upright.
**State:** All 15 laptop test programs and the widget checks pass. Brave kept the webcam through three changes with a stand-in for scrcpy. With the real phone: all four positions of the back camera and three of the front gave full 1920x1080 pictures, a quarter apart. Menu tried in a headless GNOME. Not tried: a real call with the real phone, and how long its picture stands still while turning.
**Next:** Install 0.5.0, log out and in for the menu.

## [2026-12-26 23:50] — Mirror, sound, notifications and the Bluetooth crash repaired
**What:** Six bugs found in the logs and fixed, each with a test, see `FIXES.md`. Package 0.4.1-1, installed. Also on the laptop itself, outside this repo: `balanced-at-boot.service` never ran (ordering loop), `mac-spoof.service` ran before the Wi-Fi card was there.
**Why:** Lebi: mirroring, speakers and notifications worked only sometimes.
**State:** All 15 laptop test programs and the widget checks pass. With the real phone over Wi-Fi: mirror opened and stopped three times, a frozen scrcpy ended, one notification with its picture. Not tried: a real sleep and wake with Bluetooth linked, the webcam, album covers on the phone. Why scrcpy hangs in the first place is not known; it did not happen in a private sound server with a headset coming and going.
**Next:** Use it for a day. If the webcam ends by itself again, the message now has scrcpy's own reason.

## [2026-12-24 13:15] — Wi-Fi Direct tried with the real phone
**What:** It works: a separate link beside the laptop's Wi-Fi, no root, no pop-up seen, 50 to 130 Mbit/s. Not possible while the phone's hotspot is on. Findings and build steps in `docs/wifi-direct.md`.
**Why:** Asked for by Lebi. Lebi's rule: everything has to work over the phone's hotspot, as it does today.
**State:** Research only, no code. The laptop on another Wi-Fi during the link is not tested.
**Next:** Later. First test that missing case, then build.

## [2026-12-24 12:50] — Tasks from the notes, and Wi-Fi Direct looked into
**What:** The laptop takes the list under "Action items" or "To do" out of each summary. The widget shows the three newest open tasks above the notes, the Notes page all of them with "Show done". Ticks are kept on the laptop only. Package 0.4.0-1. `docs/wifi-direct.md` has the Wi-Fi Direct findings; nothing of it is built.
**Why:** Asked for by Lebi.
**State:** Tested with made-up notes in a headless GNOME: ticking and undoing in both places, both follow each other. Not tried with a real note: Lebi's phone answered, but had no finished note to send.
**Next:** Install 0.4.0, log in again, finish one note in Edge Notes. Wi-Fi Direct needs a trial with the real phone.

## [2026-12-24 12:35] — The mirrored screen looks like a phone
**What:** Round corners with the radius of Lebi's phone, a thin black body, no title bar. A bar with close, minimize, back, home and recent apps shows near the top. Package 0.3.1-1 and the extension.
**Why:** Asked for by Lebi, in the style of iPhone Mirroring.
**State:** Extension files installed, loads at the next login. Tested in a headless GNOME with a stand-in window made with scrcpy's toolkit (SDL 3): every button, moving, resizing, fullscreen, sideways, overview. Not tried with scrcpy and the real phone.
**Next:** Install 0.3.1, log in again and open the phone's screen.

## [2026-12-24 11:55] — Notes from Edge Notes on the laptop
**What:** The laptop copies finished notes (transcript, speakers, summary, recording) when the phone connects or a note is finished. Notes page in the app with search, a transcript that plays from a clicked line, and a small widget at the bottom left. Package 0.3.0-1. The Edge Notes side is merged into its `main`.
**Why:** Asked for by Lebi. Lebi's rules: only finished notes, the diary never, deleted notes stay on the laptop.
**State:** Both phone apps installed on the phone. End to end on an emulator with the real service: copy, rename, finished later, summarized again, deleted, moved to the diary, deleted from the diary while the laptop was away. Notes were marked finished by hand there, not by a real summary. Laptop package installed, the service not restarted yet. Not tried between the real phone and laptop.
**Next:** Log in again, then compare the notes on both.

## [2026-12-24 11:15] — Live camera window
**What:** `remote-it-up-camera`, opened from the widget (eye button beside Webcam) or "See its camera" in the app. It turns the camera on, shows it live, switches front and back, and turns it off when closed. Calls can use the webcam at the same time.
**Why:** Asked for by Lebi.
**State:** Tested against the real webcam driver with a test pattern in place of the phone, with real pointer clicks in a headless GNOME. Not tried with the phone's camera. Needs the next laptop package.
**Next:** Notes from Edge Notes on the laptop (branch `feat/notes`).

## [2026-12-24 10:55] — Phone panel in the style of the Ship Console widgets
**What:** Three glass panes instead of one, 290px wide, with the teal colours, corners and type of `ship-console@lebi`. The battery is a segmented ring like the T-minus clock (`ring.js`); Lebi did not like the first version, a fuel tank. Buttons are regrouped to fit.
**Why:** Asked for by Lebi, so both sides of the desktop are one set.
**State:** Installed, loads at the next login. Checked in a headless GNOME beside the real Ship Console, with a stand-in phone.
**Next:** Lebi looks at it after logging in.

## [2026-12-24 10:50] — Phone panel moved to the left edge
**What:** 30px from the left and 60px from the top, the same margins as Lebi's own widgets on the right (`ship-console@lebi`, a separate project).
**Why:** Asked for by Lebi after seeing it on the real desktop.
**State:** Installed, loads at the next login. Position checked in a headless GNOME.
**Next:** The right side is already taken by Lebi's own widgets, so the clock, music, calendar and to-do idea needs a new decision.

## [2026-12-24 10:40] — Phone panel on the desktop
**What:** GNOME extension `gnome/remote-it-up@lebi`: battery, link line, last 3 notifications, and buttons for screen, webcam, ring, clipboard and files. Quick Settings shapes, our graphite and lime.
**Why:** Asked for by Lebi, for the empty desktop.
**State:** Installed for the user, loads at the next login. Tested in a separate headless GNOME 51 with a stand-in phone service and the desktop icons extension; reading was also checked against the real service.
**Next:** Lebi looks at it after logging in. Then the right side: clock, now playing, calendar, to-do.

## [2026-12-24 01:50] — Lock and power, mirroring and webcam, walk-back ring
**What:** Phone: "Lock laptop" and "Sleep or shut down" (`plugins/power`). Laptop app: "See its screen" and webcam from the back or front camera (`plugins/mirror`, script now in `mirror/mirrored`). After a walk-away lock, the returning phone is rung for a fingerprint (`phonesudo returned`, started by a systemd socket). Package 0.2.0-1.
**Why:** Asked for by Lebi. Issues 1, 2 and 3.
**State:** Built. Tested on an emulator and with stand-ins only: logind, the webcam driver, the lock state and Bluetooth were not the real ones.
**Next:** Package 0.2.0 is installed and the walk-back change is approved and merged. Try each one on the real devices.

## [2026-12-24 01:15] — Project moved into one private repo, with docs
**What:** Both forks, the approval helper, the package and the design now live in one repo. Upstream was committed untouched first, our changes after it. Added README, CLAUDE, HANDOVER, DECISIONS, VERSIONS, BLOCKERS and `docs/`. The phone build with the new touchpad and media pages was installed on the phone and reconnected.
**Why:** Nothing was committed or backed up before.
**State:** DONE
**Next:** Test the touchpad and speakers page on the real phone, then redo the commands and settings pages.

## 2026-12-24: touchpad and media pages redesigned (phone)

- Touchpad: `TouchpadView.kt` draws the pad, a line that follows each finger, and a lit edge while a drag is held. Hints come from the user's own tap settings (`gestureHints`). Left, Middle and Right are joined to the pad and stay above the keyboard.
- Media: `LaptopScreenView.kt` shows the cover on the laptop's screen. One row of controls, player name beside shuffle, stop and repeat, a page for "nothing is playing", and scrolling when the screen is short. "Devices" tab is now "Speakers".
- Tests: Android 150/150 (new `GestureHintsTest`). On an emulator, by eye and against the laptop service: next, previous, pause, stop, mute, speaker volume, choosing a player, hold and let go, landscape. Screenshots in `design/`.
- Not checked: real phone, real mouse movement on GNOME, two-finger gestures, switching the default speaker. Commands and settings pages still have the old layout.

## 2026-12-24: new design, phone and laptop

- Direction: two devices on one desk, graphite with one lime accent, IBM Plex Sans/Mono. The link line shows the real route: solid Wi-Fi, dotted Bluetooth, broken out of reach.
- Phone: new laptop page (`LinkScene.kt`, `PluginsScreen.kt`), device list, pairing and out-of-reach pages, app icon. Palette in `KdeTheme.kt` and `values*/colors_riu.xml` (keep in sync). Wallpaper colours are no longer used. `Device.linkNamesFlow` feeds the line. Fingerprint moved from the menu to the page.
- Laptop: `app/theme/` (palette, fonts, icons), `LinkScene.qml`, `LinkMark.qml`, `DevicePage.qml`, `Main.qml`, `WelcomePage.qml`. Opens straight to the phone when there is only one. Package 0.1.0-6.
- Tests: Android 148/148, KDE 8/8. Checked by eye on an emulator and a private X server; screenshots in `design/`.
- Not done: inside pages (touchpad, media, commands, settings) only inherit colours and type. Only English text was renamed. Bluetooth line and the real phone not looked at yet.

## 2026-12-24
- One phone app (`dev.remoteitup`, KDE Connect fork) and one laptop package (`package/`, `remote-it-up`) now hold everything. The separate Phone Sudo app is gone; `phonesudo/android` is only its old source.
- New: fingerprint approval as a KDE Connect plugin (`plugins/approve` on both sides), sent over Wi-Fi and Bluetooth at once; Bluetooth backup without scanning; screen locks when the phone leaves Bluetooth range (off switch: `lock_when_phone_leaves=false` in `~/.config/kdeconnect/config`).
- Firewall: ports 1714-1764 open to private addresses only.
- Rebuild: `ninja -C kdeconnect-kde/build`, `./gradlew assembleRelease` in `kdeconnect-android`, then `makepkg -f` in `package`.
- Tested on the phone: approval over KDE Connect, deny, two sudos, app restart, encrypted ping over Bluetooth with Wi-Fi dropped. Tested on an emulator: ping, battery, files both ways, text, clipboard to phone, SMS both ways, calls, notifications, ring, keyboard, run command, SFTP read.
- Lock-screen finger unlock and finger sudo confirmed by Lebi's own use (journal, 2026-12-24).
- Open: walking away for real, touchpad, media control, clipboard from the phone, mounting phone files, a day of battery use.

## 2026-12-23 (later)
- phonesudo fault tolerance: plain password prompt until the phone is reached, retry on lost links, queue for parallel sudos, `status` command, system log. Cases listed in `phonesudo/README.md`.
- Tested on the Nothing Phone (2): app dead, phone returning, 14 s of dropped packets, two sudos, deny, no terminal, forced deep sleep, missing PAM module.
- Open: lock-screen retry after opening the lid, lock-screen unlock with a real finger after the login-screen fix, a day of battery use.

## 2026-12-23
- phonesudo works on Lebi's Nothing Phone (2): sudo by fingerprint, lock-screen unlock. Login-screen unlock fixed, see FIXES.md.
- Open: fingerprint unlock from the login screen on the real phone after the fix, phone asleep for hours, battery over a day.
