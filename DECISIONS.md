# Decisions

Append-only. Newest at the bottom.

## 2026-12-03 Short range only, no server
Same Wi-Fi, hotspot, Wi-Fi Direct, Bluetooth or USB. Losing the link when out of range is accepted.

## 2026-12-23 Build on KDE Connect instead of rebuilding
Replaces "rebuild, not wrap" in `IDEA.md`. Upstream already has the plugins; reliability, battery and design are what needed work.

## 2026-12-23 Own fingerprint approval, not an existing project
The existing projects were weeks to months old with almost no users. A small helper with a signed challenge was easier to trust with PAM.

## 2026-12-23 The password always works beside the fingerprint
Every failure ends at the plain password prompt. Boot login stays on password, because the GNOME keyring needs it.

## 2026-12-24 One phone app and one laptop package
Fingerprint approval became a KDE Connect plugin. The separate Phone Sudo app was retired.

## 2026-12-24 The service relays approvals but cannot make them
Keys stay with the root helper and the phone's Keystore. Remote unlock through the lock plugin was removed.

## 2026-12-24 Bluetooth on by default, without scanning
Scanning is why upstream turns it off. Calling known phones avoids that and gives a backup link and the walk-away lock.

## 2026-12-24 Phone audio stays on the phone
The laptop no longer offers itself as a Bluetooth speaker. Phone sound is only heard on the laptop in `mirrored`.

## 2026-12-24 Own design, not Material You colours
Two devices on one desk, graphite with one lime accent, IBM Plex. Wallpaper colours are not used.

## 2026-12-24 One private repo with both forks as plain folders
Chosen over submodules, which would need two more private repos. Pristine upstream is committed first, so our changes stay visible as a diff.

## 2026-12-24 A webcam through scrcpy, not our own camera code
scrcpy already streams the camera over adb. The driver loads at boot, because asking for a password each time is worse than an idle module.

## 2026-12-24 Coming back rings the phone, it never unlocks
Bluetooth nearness can be relayed. Only a signed fingerprint approval unlocks, as before.

## 2026-12-24 Desktop widgets as our own GNOME extension
eww and similar need the layer-shell protocol, which GNOME does not support.

## 2026-12-24 The desktop panel follows Ship Console, not the app
It shares the desktop with Lebi's own teal widgets, so it uses their look. Graphite and lime stay in the phone and laptop apps.

## 2026-12-24 Notes are copied through Remote It Up, and the diary never is
Lebi chose: the diary stays on the phone, deleted notes stay on the laptop. Edge Notes gives read access to our signing key only, so no other app on the phone can read the notes.

## 2026-12-24 The hotspot comes first, Wi-Fi Direct is for when there is none
Lebi wants everything to work on the phone's hotspot. The phone cannot run its hotspot and Wi-Fi Direct together, so the direct link must never switch the hotspot off.

## 2026-12-31 The repo is public
Replaces "one private repo" of 2026-12-24; the layout stays. Same licence as KDE Connect for everything. The history stays as it is: a scan of all commits found no secrets.

## 2026-12-31 The laptop's screen goes over RDP, behind our own gate
`gnome-remote-desktop` and FreeRDP already do video, touch and typing. The server cannot limit who reaches its port, so it runs in a private network and only the paired phone gets through the gate. Without that private network there is no session.

## 2026-12-31 Laptop screen: a fingerprint for every session, and the laptop asks once
No grace time after a session. Only a dropped connection of the same session may come back without a fingerprint, for 20 s. The accepted key is part of the pairing, so unpairing removes it. The sign-in key is not the one for `sudo`.

## 2026-12-31 Laptop screen: one tap, no fingerprint for each session
Replaces "a fingerprint for every session" of the same day. Lebi wants it to open like `mirrored`. The laptop still asks once, and the phone still signs each start with its Keystore key, which only works while the phone is unlocked. The price: whoever holds the unlocked phone can control the unlocked laptop. Unlocking the laptop and `sudo` keep the fingerprint.

## 2026-12-31 `sudo` is approved only near the laptop
A shared Wi-Fi can span a campus, so it no longer counts as near. Bluetooth, the cable or the phone's hotspot does. The phone decides, not the laptop. Lebi accepts the price: with Bluetooth off on a shared Wi-Fi, only the password works.

## 2026-12-31 Other networks go through Lebi's own Cloudflare Mesh
Changes "no relay, no server, no account". Lebi chose it over an own server and over Tailscale: nothing to rent or look after, and it works over port 443. The price: no direct path, a second app on the phone, a company in between, and terms that could change. Our own encryption stays inside, and the code only knows an interface and an address, so the way in can be replaced.

## 2026-12-31 An own relay on a subdomain, instead of Cloudflare Mesh
Replaces the Mesh decision of the same day. Lebi's idea: use a subdomain that only their phone can reach. No second app, no VPN slot, our app switches it on and off, and port 443 is enough. The price: we write the relay and the carrier. A client certificate guards the door, TLS between the paired devices guards the content.

## 2027-01-02 Away opens with one fingerprint, and only a broken line may return without one
KDE Connect learns about the connection only after the fingerprint, so nothing of it can act before. The price: "free" features such as locking the laptop need the finger too. A call that is started anew always needs it. Only a call whose line broke may come back for 60 s, and the phone has to say so.

## 2027-01-02 A slow line gets fewer pictures of the laptop's screen, not smaller ones
Replaces the four picture steps planned in `docs/away/features.md`. `gnome-remote-desktop` has a fixed quality and the monitor's size, and confirming pictures late does not slow it down enough: that was built, measured and dropped. Pausing its output does work, and it then keeps only the newest picture. The phone does it alone, without a reconnect or a change on the laptop. The price: one full picture of a busy screen has 100 to 300 kB, so below 2 Mbit/s it still takes more than a second.
