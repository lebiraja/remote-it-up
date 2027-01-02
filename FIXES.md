# Fixes

## 2027-01-02 Away said "This phone has no internet" on a phone with internet
- Cause: a relay that is not found, for example while a network still remembers that the name did not exist, counted as no internet.
- Fix: Android is asked whether the network reaches the internet. If it does, the relay is what does not answer.
- Test: `CarrierProblemTest`, which fails without the fix.

## 2027-01-02 After "Hang up", the next call from away needed no fingerprint
- Cause: the phone's goodbye got lost in three places: the phone cancelled the line with the goodbye still waiting, the carrier dropped the connection before reading it, and did not tell the service. So it looked like a broken line, which may return for 60 s. Found before any release.
- Fix: all three, and a call now says whether its line broke. A new one always needs a finger, whatever got lost.
- Test: `hangingUpEndsThePermission`, `aNewCallNeedsAFinger`, `a_goodbye_is_heard_even_if_the_phone_is_gone_at_once`, and 8 rounds on an emulator.

## 2027-01-02 Opening a page ended the connection from away
- Cause: KDE Connect reports "look for devices again" as a network change, and leaves out mobile data.
- Fix: Away watches the phone's default network itself, only during a call.
- Test: by hand on an emulator, Wi-Fi to mobile data and back. No automatic test.

## 2026-12-31 The phone approved `sudo` for a laptop far away on the same network
- Cause: every private address counted as nearby, so on a large Wi-Fi another building did too. The fingerprint was still needed.
- Fix: the phone wants a live Bluetooth link, the USB cable or its own hotspot. The laptop says "turn on its Bluetooth" and keeps asking.
- Test: `ApproverNearTest`, which fails without the fix, `ProximityTest`, `only_a_users_answer_is_final`.

## 2026-12-31 "Allow" could accept a key that never signed
- Cause: while the laptop asked about one key of the paired phone, a new request replaced it, and Allow kept the new one. Found before any release.
- Fix: a new request takes the question back, and the answer counts for the signed key only.
- Test: `laptopscreenplugintest`, `allowingNeverKeepsAKeyThatHasNotSigned`.

## 2026-12-31 Zooming the laptop's screen clicked on the laptop
- Cause: the first finger of a pinch was passed on, and GNOME ends a withdrawn touch like a tap. FreeRDP also sent the withdrawal in a form that GNOME ignores.
- Fix: the first finger waits up to 70 ms for a second one. The withdrawal goes out in the right form.
- Test: `GesturesTest`.

## 2026-12-31 The pairing key could be read from the process list
- Cause: `phonesudo pair` gave the link with the channel key to `adb` as an argument, which every user on the laptop can read. The key can ring the phone, not approve.
- Fix: the command goes to `adb shell` on standard input.
- Test: `pairing_key_is_not_in_the_arguments`, and old against new on an emulator with a watcher on the process list.

## 2026-12-31 "Report a bug" went to KDE
- Cause: upstream's addresses were still in both apps.
- Fix: they lead to this repo. The website and donation buttons are gone from the phone's About page.
- Test: `AboutLinksTest`.

## 2026-12-27 Switching the camera ended the webcam in a call
- Cause: scrcpy was stopped and started again. The driver gives the webcam up in between, and Brave then drops it for good.
- Fix: the script goes on and holds the device with the driver's `keep_format` while scrcpy starts again.
- Test: `mirrorprocesstest`, `turnsWhileAnAppIsWatching`.

## 2026-12-26 No sound in any new app after stopping a mirror
- Cause: `MirrorProcess::stop()` waited for the script, not for scrcpy. A scrcpy that hung stayed forever, four of them at once, and WirePlumber waited for it and answered nobody else. Ending the first one brought the sound back.
- Fix: the whole process group is ended, by force after 1.5 s, also when the script dies. `mirrored` ends a scrcpy that lost all its connections, and starts without sound if the sound server does not answer.
- Test: `mirrorprocesstest`.

## 2026-12-26 Service crashed on the first approval after sleep
- Cause: before sleep the Bluetooth provider is deleted together with its sockets, but the links that use them stayed. The approval relay sends on every link. No notifications or mirror until something started the service again, once for three hours.
- Fix: `ConnectionMultiplexer` notices that its socket is gone and closes the link. A link cut in the middle of a message now goes away too.
- Test: `bluetoothlinktest`, which crashed the same way before.

## 2026-12-26 Notifications late or never shown
- Cause: a notification waited for its icon without a limit, and so did every later one with the same icon.
- Fix: shown after 3 s without the icon, which is added when it comes. An icon the phone did not send no longer leaves an empty file.
- Test: `notificationicontest`.

## 2026-12-26 Picture and sound stuttered on a busy laptop
- Cause: CachyOS' ananicy rules run `kdeconnectd` at idle priority, and scrcpy inherited it.
- Fix: scrcpy starts at normal priority; `package/zz-remote-it-up.rules` does the same for the service.
- Test: `mirrorprocesstest`.

## 2026-12-26 Album covers and laptop notification pictures did not reach the phone
- Cause: browsers delete the cover before it is sent ("error when opening the input to upload"). The laptop's own pictures were never written because of a wrong `&&`.
- Fix: the cover is opened at once, and an open file can be uploaded. The picture is saved.
- Test: `sendfiletest`, `notificationicontest`, `bluetoothlinktest`.

## 2026-12-26 Unclear mirror errors
- Fix: "This laptop is not on a network" instead of "No default gateway", scrcpy's own error is included, and a connection ended by the phone says so.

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
