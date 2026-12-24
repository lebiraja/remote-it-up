# Wi-Fi Direct: findings

Tried with Lebi's phone (Android 16) and laptop (Intel, `iwlwifi`, GNOME, NetworkManager) on 2026-12-24. It works. Nothing is built yet.

## Decision
Everything must keep working while the laptop is on the phone's hotspot. It does today: the hotspot is an ordinary network for the service. Wi-Fi Direct is only for when there is no shared network and the hotspot is off, and comes later.

## Results
| Tried | Result |
|---|---|
| Direct group while the phone's hotspot is on | Refused, "busy". The hotspot was not disturbed |
| Phone hosts a group with a fixed name and password (5 GHz), laptop joins as an ordinary Wi-Fi client | Group ready in 1.5 s, joined in 0.5 s. 551 Mbit/s to the laptop, 589 to the phone, replies in 3 ms. The laptop leaves its own Wi-Fi |
| Both sides connect with the button method, laptop through NetworkManager's `wifi-p2p` device | Linked 2.4 s after both had started, about 4 s more to find each other. 134 and 71 Mbit/s, replies in 4 ms. Own interface (`p2p-wlan0-0`), no root |
| The same, asking for 5 GHz | Linked in 4.5 s, still on 2.4 GHz (channel 1, 20 MHz). 51 and 118 Mbit/s |
| Laptop joins a group that the phone already hosts, button method | Fails at once |

No pop-up was seen on the phone and nothing waited for a tap. The test app ran as a foreground service without a window. The screen was looked at about once a second, not recorded.

Each number is from one run of 4 seconds in each direction, devices next to each other.

## Limits
- The phone's radio allows Wi-Fi + hotspot or Wi-Fi + Direct, never hotspot + Direct (`dumpsys wifi`, `availableCombinations`).
- The laptop's card reports one Wi-Fi + one Direct interface on up to two channels (`iw list`). It may not start a 5 GHz network itself (`no IR`), which is probably why the button method stays on 2.4 GHz.

## Not tested
- **The laptop on another Wi-Fi during the link.** The main reason to want this. No other usable network was in range.
- The phone on another Wi-Fi during the link.
- The service, mirroring or files over the link. The firewall on the laptop (`ufw`) may matter.
- Battery use, range, and what happens after the phone restarts.
- Joining the 5 GHz group with its password from the laptop's Direct interface. It would be fast and keep the laptop's Wi-Fi, but needs `wpa_supplicant` directly, so root.

## How to build it
1. Only if there is no shared network and the hotspot is off. Bluetooth is connected already and tells both sides to start, when the screen, the camera or a big file is opened.
2. Laptop: `StartFind` on NetworkManager's `wifi-p2p` device. Phone: `discoverPeers`.
3. Phone first: `connect` with the laptop's Direct address (`iw dev`, "P2P-device"), button method (PBC), `groupOwnerIntent` 15. Then the laptop activates a volatile `wifi-p2p` connection to the phone, PBC, `never-default`. If the laptop starts first the phone answers "busy".
4. The phone is 192.168.49.1 and the laptop gets an address from it. The service then finds the phone as on any network.
5. Close the group a minute after the last use. Nothing scans in between.

The laptop must be sure that the peer is the paired phone. Its Direct name is a random `Android_xxxx`, and neighbours' phones look the same. Send the name or address over Bluetooth, never guess.

The phone app needs `NEARBY_WIFI_DEVICES` (with `neverForLocation`), `CHANGE_WIFI_STATE` and a foreground service of type `connectedDevice`.

## Testing traps
- The hotspot has to be off, and it is the laptop's internet. Use USB tethering meanwhile; adb needs `adb kill-server` to see the phone again after that switch.
- Turning USB tethering off leaves the phone's USB mode unset; it was file transfer before.

Sources: [WifiP2pManager](https://developer.android.com/reference/android/net/wifi/p2p/WifiP2pManager), [WifiP2pConfig.Builder](https://developer.android.com/reference/android/net/wifi/p2p/WifiP2pConfig.Builder), [wpa_supplicant README-P2P](https://web.mit.edu/freebsd/head/contrib/wpa/wpa_supplicant/README-P2P)
