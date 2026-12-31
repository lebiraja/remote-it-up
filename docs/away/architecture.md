# Architecture: now and new

## Now
```text
 PHONE ───── same Wi-Fi, hotspot or Bluetooth ───── LAPTOP
 BackgroundService                                  kdeconnectd (user, after login)
  plugins                                            plugins
 Approver, DirectListener ───────────────────────── phonesudo (root, only while asking)
```
- The devices find each other by broadcast, mDNS or a known Bluetooth address.
- Each file or picture stream opens its own TCP connection. **The sender listens, the receiver connects** (ports 1739 to 1764) **[code]**. So both sides must be able to call each other.
- Many places take "linked over the network" for "nearby" **[code]**. Section "Near and away" fixes that.

## New
```text
 PHONE                                                   LAPTOP
 ┌─────────────────────────┐                ┌─────────────────────────────┐
 │ App pages, plugins      │                │ kdeconnectd, plugins        │ user
 ├─────────────────────────┤  sealed by us  ├─────────────────────────────┤
 │ Rules: near or away     │◄──────────────►│ Rules: near or away         │
 ├─────────────────────────┤  (TLS, pairing)├─────────────────────────────┤
 │ Cloudflare One Agent    │                │ warp-svc        Guardian    │ system services
 │ (own app, VPN slot)     │                │                             │
 └───────────┬─────────────┘                └──────────────┬──────────────┘
             │ UDP 443, else TCP 443         UDP 443, else TCP 443
             └──────────────►┌──────────────────┐◄─────────┘
                             │ Cloudflare Mesh  │  Lebi's own account,
                             │ phone ◄─► laptop │  two devices, two rules
                             └──────────────────┘
```

| Part | Job | Whose code |
|---|---|---|
| **Cloudflare Mesh** | Gives both devices a private address and carries TCP and UDP both ways **[doc]** | Cloudflare's |
| **Our own encryption** | As today: TLS between paired devices, plus the approval's own keys. Cloudflare is a postman | Exists |
| **Guardian** | Keeps the laptop online and awake, explains why it is not. It may do five things only: connect the saved network, restart that Wi-Fi driver, hold off sleep, restart `warp-svc` or our user service, start the sign-in helper | New, Rust |
| **Rules** | Decide what a near or an away link may do | New files in both apps |
| **Away page** | Address of the other device, state, connect, data used | New, both apps |

Cloudflare's laptop service starts before login **[guess]**. So after a restart the phone can perhaps still say "Laptop is on, nobody is logged in".

## Why Cloudflare, and what it costs us
| Design | Verdict |
|---|---|
| **Cloudflare Mesh** | **Chosen by Lebi.** No server to rent or look after, works over port 443, free. |
| `cloudflared`, the tunnel tool | Only the phone could call the laptop, not the other way **[doc]**, and it needs port 7844. Our files need both directions |
| Own path finder, WireGuard and a rented server | Direct paths and no company in between, but about 4 to 5 dollars a month and three programs to write and defend. **Kept as plan B**; a prototype linked two devices in a simulated network, also through strict routers and with UDP blocked |
| Tailscale | Has direct paths, otherwise like Mesh. The nearest replacement if Mesh disappoints |

The price of the choice:
- **No direct path.** Everything goes through Cloudflare **[doc]**, also when both are on the same campus. No internet, no link.
- **A second app on the phone**, which takes its only VPN slot. Our app cannot switch it on or off **[guess]**.
- **Arch Linux is not on Cloudflare's list.** The package comes from the AUR and repacks their Ubuntu version.
- **Terms.** They forbid using the services "to provide a virtual private network or other similar proxy services" without written permission **[source 9]**. Cloudflare itself offers Mesh for linking own devices on the free plan, so private use looks intended. That is a reading, not a promise.

**So the way in stays replaceable.** Remote It Up knows two things only: the name of the network interface and the other device's address on it. Nothing else in the code mentions Cloudflare.

## How a connection starts
1. Both devices are joined to the Mesh. The laptop always, the phone while its Cloudflare app is on.
2. Tap "Connect" on the Away page. The app sends the usual hello to the laptop's Mesh address. KDE Connect can already do that for addresses typed by hand **[code]**.
3. The laptop answers with a TLS connection, and both check the pairing certificate as today.
4. Both sides see that the link runs over the Mesh interface and apply the away rules.
5. One fingerprint opens the features ([features.md](features.md)).

No permanent hello: one after the tap, one when the network changed. Broadcasts do not cross the Mesh, so nothing finds the devices by chance.

## Near and away
A link has two separate properties: its **path** (Bluetooth, local network, Mesh) decides speed and data use, its **place** decides the rights.

| Place | Proof | Rights |
|---|---|---|
| **Near** | A live Bluetooth link between the two, the USB cable, or the laptop uses this phone's hotspot | As today |
| **Same network** | A direct link on a local network, but no proof of being near | As today, but no `sudo` approval, and what needs a fingerprint from away needs it here too |
| **Away** | Everything that came over the Mesh interface | [features.md](features.md) |

**The same Wi-Fi does not mean near.** On a campus network the laptop can be a kilometre away, and strangers share the network.
- With Bluetooth on, nothing changes at the desk: one tap opens the screen, `sudo` works.
- With Bluetooth off on a shared Wi-Fi, `sudo` approval is refused and the laptop says "turn on its Bluetooth". The password works as always. **This is stage 1.**
- Each side decides from what it sees itself: over which link the packet **arrived**. The sender's word does not count.
- KDE Connect keeps one network link per device **[code]**. A local link that still answers within 2 s is never replaced by one over the Mesh, or the two would push each other out.
- Bluetooth can be extended by an attacker with radio equipment. That is why near alone never approves anything: a fingerprint is always needed too.

## The phone left behind
Both devices may call each other over the Mesh, so this needs no extra signalling, only a phone that stays joined:
1. Switched on near, with a fingerprint, for 1, 7 or 30 days.
2. The phone's Cloudflare app stays on, with Android's "always-on" for it.
3. The laptop calls the phone's Mesh address. The phone checks the permission.
4. It ends after the chosen time, or when both are near again.

What a permanently joined phone costs in battery is unknown. Users report both heavy use and drops with the screen off. Stage 0 measures it.

## Where the code goes
| Where | What |
|---|---|
| `kdeconnect-android/.../away/` | Away page, link state, rules |
| `kdeconnect-kde/core/linkplace.*` | Near or away, asked by all plugins |
| `kdeconnect-kde/plugins/laptopfiles/`, same on the phone | Laptop files page |
| `away/guardian/` | Guardian and sign-in helper |

Small edits in upstream files: the link's place and time limits in both `LanLinkProvider`s, and one check each in notes, screen saver, share, laptop screen and mirror.

## What it costs when idle
| Device | Away off | Away on, not connected |
|---|---|---|
| Phone | Nothing, with the Cloudflare app off | Unknown while it is on. To measure |
| Laptop | Nothing | Cloudflare's own keepalives, and no sleep |

A screen session at 3 Mbit/s is about 1.35 GB an hour of the phone's mobile data.
