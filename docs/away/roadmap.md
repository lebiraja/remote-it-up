# Roadmap

## 1. Stages
Each stage is useful alone, is its own small set of PRs, and ends with a yes or no. Stages 1 to 6 touch sign-in, keys or passwords, so each waits for Lebi's approval before merging.

| # | Stage | Built | Done when |
|---|---|---|---|
| **0** | **Relay** | `away/relay/`, tested on the laptop first, then on the subdomain. Two small test programs instead of the apps | Tests pass, strangers are refused, the table in section 2 is filled in |
| **1** | **`sudo` only near** | The phone wants Bluetooth, cable or its hotspot | On a shared network without Bluetooth, `sudo` approval is refused on both routes, with a clear message |
| **2** | **Away** | Carrier on both sides, place of a link, the rights table, fingerprint permission, Away page, state card, sign in the laptop's top bar, "Ready to leave", time limits, all messages | Lebi's phone on mobile data for 30 minutes |
| **3** | **Guardian** | Reconnect, stay awake, sign in to the network, log | Router switched off for 1, 10 and 60 minutes: back each time without a hand. Three days on the charger, with one power cut |
| **4** | **Files** | Laptop files, resume, outbox | 1 GB each way with 5 breaks, checksums equal |
| **5** | **Screen from away** | Fewer pictures on a slow line, going on after a break, lock at the end, private screen | 30 minutes from class, with one dead spot |
| **6** | **Phone left behind** | "Left behind", its switches, `mirrored --away` over encrypted adb, notifications, SMS | Phone at home used from another network for a day |
| **7** | **Comfort** | Commands with output, watch list, local web pages, sound | Each on its own |

After stage 2 the basics work. After stage 3 the laptop can be left alone.

## 2. Stage 0: what to measure
| Question | How | Decides |
|---|---|---|
| Does TCP 443 reach Cloudflare and the subdomain from the campus? Is encrypted traffic opened? | `tools/away-check` | Whether it works at all |
| How does the login end: after a time or when unused? | `tools/away-check --watch` for two days | The sign-in helper |
| How long are the drops, and does it return by itself? | Same log | The guardian's steps |
| Speed and delay from end to end, with 100 MB each way | Test programs, one on mobile data | Whether the screen is usable |
| How often does Cloudflare cut a line that is open for a day? | Test program | Time limits |
| Delay and speed, and which Cloudflare city | `tools/away-check`, then a file | How the laptop's screen looks |
| How fast does revoking a certificate, and the off switch, cut a device off? | By hand | [security.md](security.md), section 7 |

**Stop if** port 443 does not reach it, or the campus rules forbid it. If only Cloudflare disappoints, look at plan B in [architecture.md](architecture.md).

## 3. Tests
| Level | What |
|---|---|
| **Unit** | Each rule in [security.md](security.md) packet by packet, near or away for every kind of link |
| **Lab** | Two private copies of the service, joined by both carriers and a local relay: loss 3 and 5%, delay 50 to 1000 ms, outages of 5, 50 and 600 s, small packets only, clock wrong by a year |
| **Login page** | A stand-in page: normal, keepalive needed, wrong password, changed form, wrong certificate, wrong host. Never against the real one in tests |
| **Must be refused** | `sudo` from away on both routes, pairing from away, a used signature, a port that was not announced, a third device at the relay, a relay that changes a byte, a path out of the chosen folders, a screen without a finger |
| **Emulator** | Restart, app stopped, forced deep sleep |
| **Real, with Lebi** | Cloudflare itself, campus, mobile data, a day of battery, lock, lid, charger |

Each lab run also contains a case that **must fail** (a filter with no way open), or a broken lab would look like a success.

## 4. Decided by Lebi on 31 December 2026
1. The rule "no relay, no account" now has one exception: an own relay in Lebi's Cloudflare account.
2. A relay on a subdomain, instead of an own server, Tailscale or Cloudflare Mesh. Only the phone and the laptop may use it.
3. `sudo` is approved only near: Bluetooth, cable or hotspot.
4. After the campus login the browser tab can be closed.
5. Only the laptop is registered on the campus Wi-Fi. The phone uses mobile data.

## 5. Still open
1. Do the campus rules allow VPNs, remote access and automatic sign-in? **Lebi checks.** Use on campus and the sign-in helper wait for it.
2. Is the login-page account the same as the Wi-Fi account?
3. How much mobile data is there per day? The laptop's screen takes about 1.35 GB an hour.
4. "Lab system": should the phone also control the lab computer, or only the laptop beside it?

Suggested unless Lebi says otherwise: the laptop stays awake while Away is on, on battery down to 20%. `sudo` never from away. No alerts while not connected, because that needs Google's push service.

## 6. Limits that stay
- An asleep, switched off or restarted laptop cannot be helped from away.
- A network that blocks both ways is respected.
- Everything through the internet has more delay than at the desk. Video and games will not feel local.
- Cloudflare is one point of failure, and its free plan and terms can change.
- An unlocked laptop in a shared room can be seen and touched by others.

## 7. Sources
Read on 31 December 2026, partly through summaries.
1. FortiGate: [login timeouts](https://community.fortinet.com/t5/FortiGate/Technical-Tip-Explanation-of-auth-timeout-types-for-Firewall/ta-p/189423), [keepalive page](https://community.fortinet.com/t5/FortiGate/Technical-Tip-Authentication-keepalive-page/ta-p/196620), [unknown applications](https://community.fortinet.com/t5/FortiGate/Technical-Tip-Traffic-blocked-by-unknown-applications/ta-p/305790)
2. [A public login script](https://gist.github.com/kshivang/01f0d1d2f7ef4fc3eafe2e8e3066be2c), a user's own, not official
3. NetworkManager 1.58.1: [sign-in retries](https://github.com/NetworkManager/NetworkManager/blob/1.58.1/src/core/devices/wifi/nm-device-wifi.c), [blocked connections](https://github.com/NetworkManager/NetworkManager/blob/1.58.1/src/core/nm-policy.c)
4. NetworkManager: [connection settings](https://networkmanager.dev/docs/api/latest/nm-settings-nmcli.html), [internet check](https://networkmanager.dev/docs/api/latest/NetworkManager.conf.html)
5. [PEAP without certificate check](https://sensepost.com/blog/2019/understanding-peap-in-depth/)
6. [Sleep at GNOME's login screen](https://bugzilla.redhat.com/show_bug.cgi?id=2190021), a bug report; [logind](https://www.freedesktop.org/software/systemd/man/latest/logind.conf.html); [stored credentials](https://man.archlinux.org/man/core/systemd/systemd-creds.1.en)
7. Android: [one VPN at a time](https://developer.android.com/develop/connectivity/vpn), [local network permission](https://developer.android.com/privacy-and-security/local-network-permission), [the WireGuard library's service](https://raw.githubusercontent.com/WireGuard/wireguard-android/master/tunnel/src/main/java/com/wireguard/android/backend/GoBackend.java)
8. Cloudflare: [relay with sleeping connections](https://developers.cloudflare.com/durable-objects/best-practices/websockets/), [limits and prices](https://developers.cloudflare.com/durable-objects/platform/pricing/), [place](https://developers.cloudflare.com/durable-objects/reference/data-location/), [client certificates](https://developers.cloudflare.com/ssl/client-certificates/) and [on which plans](https://developers.cloudflare.com/api-shield/security/mtls/), [Mesh](https://developers.cloudflare.com/mesh/concepts/)
9. [Cloudflare's terms](https://www.cloudflare.com/terms/), section 2.2.1
10. Tailscale: [how NAT traversal works](https://tailscale.com/blog/how-nat-traversal-works), [time limits in its code](https://github.com/tailscale/tailscale/blob/main/wgengine/magicsock/magicsock.go)
