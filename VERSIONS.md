# Versions

SemVer. The laptop package and the phone app have the same number since 0.8.1. Before, the app showed upstream's, 1.37.8.

## 0.9.0 (2027-01-02)
- Switch Away on and off with a button on the GNOME desktop panel
- The laptop's screen stays close to what happens on a slow line: fewer pictures, never old ones. Needs the new phone app
- "Save data" for the laptop's screen, about 50 kB a second while things move. The data used is always visible, with a note every 500 MB from away

## 0.8.1 (2027-01-02)
- The phone app shows its own version
- Away no longer says "This phone has no internet" when only the relay cannot be found
- The relay's test tools use a `ws` without known security holes. They never run at Cloudflare

## 0.8.0 (2027-01-02)
- Away: reach the laptop from another network through an own relay, with a fingerprint. Screen, files, touchpad and keyboard, media, notifications. Needs the new phone app and the setup in `docs/away/setup.md`
- Look through the laptop's folders on the phone and fetch files. They go on after a break
- `sudo` is approved only near the laptop: Bluetooth, cable or the phone's hotspot. Needs the new phone app

## 0.7.1 (2026-12-31)
- The laptop's screen opens with one tap, without a fingerprint each time. Needs the new phone app, and one more "Allow" on the laptop

## 0.7.0 (2026-12-31)
- See and control the laptop's screen from the phone, after its fingerprint. Needs `gnome-remote-desktop`, GNOME and the new phone app
- Stop it from the notification, the app or the desktop panel

## 0.6.1 (2026-12-31)
- `phonesudo pair` no longer shows the channel key in the process list
- Bug and source links lead to this project, also in the phone app
- The licence texts are in the package

## 0.6.0 (2026-12-27)
- Webcam page in the app: live picture, on and off, which camera, turn, mirror
- Mirror the webcam's picture, also in the camera window and the top-bar menu
- The camera window says when another app is using the webcam

## 0.5.0 (2026-12-27)
- Turn the webcam's picture, also during a call: camera window, widget and a new top-bar menu
- Switching the camera no longer ends the webcam in a call

## 0.4.1 (2026-12-26)
- Stopping a mirror always ends it, so it can no longer block the laptop's sound
- No crash after sleep; notifications no longer wait for their icon
- Mirror and service run at normal priority
- Album covers and pictures of laptop notifications reach the phone

## 0.4.0 (2026-12-24)
- Tasks from the notes: a list to tick off in the desktop widget and on the Notes page

## 0.3.1 (2026-12-24)
- The mirrored screen looks like a phone: round corners, a thin body, and a bar that shows near the top. Needs the desktop extension of the same version

## 0.3.0 (2026-12-24)
- Notes from Edge Notes: copied when the phone connects, read in the laptop app, the newest on the desktop. Needs the new phone app and an Edge Notes with the notes provider
- Phone panel on the GNOME desktop (extension version 1, installed apart from the package)
- A window with the phone's camera live, switching between front and back

## 0.2.0 (2026-12-24)
- Lock, sleep, restart and shut down the laptop from the phone
- See the phone's screen, or use its camera as a webcam, from the laptop app
- The phone asks for a finger when it returns after a walk-away lock

## 0.1.0 (2026-12-24)
Package release 6. First version with everything in one place.
- Fingerprint `sudo` and lock-screen unlock, over Wi-Fi, Bluetooth or USB
- Bluetooth as a backup link, walk-away lock
- Clipboard sync on GNOME
- New design on phone and laptop; touchpad and media pages redone on the phone
