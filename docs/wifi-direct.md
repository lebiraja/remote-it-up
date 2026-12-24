# Wi-Fi Direct: what is possible

Research from 2026-12-24. Nothing is built yet.

## The question
Phone and laptop are near each other but on different Wi-Fi networks, or on none. Today only Bluetooth reaches across, which is too slow for the screen, the camera, files and recordings.

## What Lebi's devices report
| | Laptop (Intel, `iwlwifi`) | Phone (Android 16) |
|---|---|---|
| Wi-Fi and Wi-Fi Direct together | Yes, on up to two channels (`iw list`: one managed + one P2P, `#channels <= 2`) | Yes, one of each (`dumpsys wifi`, `availableCombinations`) |
| Wi-Fi and hotspot together | Yes, on one channel only | Yes |
| Starting a 5 GHz network itself | Marked `no IR`; some channels are `IR-CONCURRENT`, which allows it in limited cases | Not checked |

So both can stay on their own Wi-Fi and have a direct link beside it. The laptop has to share its radio between two channels then, so expect less than full speed.

## What is not known
- **Does the phone ask each time?** Android's reference does not say. It allows a group with a fixed name and password (`WifiP2pConfig.Builder`, Android 10 and later). A Briar commit says devices with these connect without a tap, which is not proof for this phone.
- **Which side should start the network.** The phone is the better host because of the laptop's 5 GHz limits. The laptop then has to join with a known password, without the WPS button step. `wpa_supplicant` can start saved groups again (`p2p_group_add persistent=`), not tried.
- Speed and battery use.

## How it would work
1. The Bluetooth link is there already. Opening the screen, the camera or a large file sends "start the direct link", with a random name and password, over the encrypted connection.
2. One side starts the group, the other joins, and the service finds the phone on the new interface as on any network.
3. A minute after the last use the group is closed. Nothing runs or scans in between.

The laptop side needs root for `wpa_supplicant`, so a small system helper. The phone needs the "Nearby devices" permission.

## First step
A one-hour trial with both devices, by hand: phone as host, then laptop as host. Note whether the phone asks, whether both keep their Wi-Fi, and the speed. Only then decide. It changes the phone's Wi-Fi, so Lebi has to agree first.

## Until then
The phone's hotspot does the same job. The laptop leaves its own Wi-Fi for it.

Sources: [WifiP2pManager](https://developer.android.com/reference/android/net/wifi/p2p/WifiP2pManager), [WifiP2pConfig.Builder](https://developer.android.com/reference/android/net/wifi/p2p/WifiP2pConfig.Builder), [wpa_supplicant README-P2P](https://web.mit.edu/freebsd/head/contrib/wpa/wpa_supplicant/README-P2P), [Briar commit](https://code.briarproject.org/briar/public-mesh-testbed/-/commit/253ff24304cc0b2c0c0ea8f86bf1d21ae3aec734.patch)
