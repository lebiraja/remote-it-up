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
 PHONE                                                       LAPTOP
 ┌──────────────────────────┐                ┌──────────────────────────┐
 │ App pages, plugins       │                │ kdeconnectd, plugins     │
 │ Rules: near or away      │                │ Rules: near or away      │
 ├──────────────────────────┤ many streams   ├──────────────────────────┤
 │ Carrier (in the app)     │◄══════════════►│ Carrier (user service)   │
 │  seals with pairing keys │ in one sealed  │  seals with pairing keys │
 └────────────┬─────────────┘ connection     └────────────┬─────────────┘   Guardian
              │ WebSocket, TCP 443                        │ WebSocket, TCP 443   (system)
              └───────────────►┌────────────┐◄────────────┘
                               │   Relay    │  subdomain in Lebi's
                               │ two seats  │  Cloudflare account
                               └────────────┘
```

| Part | Job | New code |
|---|---|---|
| **Relay** | Two seats, one for the phone, one for the laptop. Passes each message to the other seat. Stores nothing | About 150 lines of TypeScript on Cloudflare Workers with one Durable Object, `away/relay/` |
| **Carrier** | One on each side. Holds the connection to the relay, seals it, and carries many streams inside it | Kotlin in the phone app, Rust on the laptop |
| **Guardian** | Keeps the laptop online and awake, explains why it is not. It may do five things only: connect the saved network, restart that Wi-Fi driver, hold off sleep, restart our user service, start the sign-in helper | Rust, system service |
| **Rules** | Decide what a near or an away link may do | New files in both apps |
| **Away page** | Connect, state, data used | Both apps |

### Three locks, one inside the other
| Lock | Proves | Checked by |
|---|---|---|
| 1. Client certificate at Cloudflare's door | It is one of the two devices. The phone's key is made in its Keystore and cannot be copied out | Cloudflare, before our code runs, and again by the relay, which knows the two fingerprints |
| 2. TLS 1.3 between phone and laptop, inside the WebSocket, with the pairing certificates | It is the paired device, and nobody in between reads or changes anything | Phone and laptop |
| 3. A fingerprint | Lebi is holding the phone | The laptop |

Lock 1 keeps strangers away from the relay. **It is not what protects the content:** whoever controls the Cloudflare account can open lock 1, but not 2 or 3.

### Streams
KDE Connect opens a new TCP connection for each file and picture stream, in both directions **[code]**. The carrier turns each one into a stream:
- The side that wants to connect asks its carrier for a **local port**, uses it once, and the carrier opens a stream to the other side. Existing code for files, screen and mirror stays nearly unchanged.
- The other carrier connects only to ports that its own app has announced for this link. There is no general way to reach a port, or Docker services and others would be open.
- Each stream has a **credit**: at most 1 MB may be under way without an answer. Without it a large file would fill the relay's memory, because the relay cannot slow a sender down.
- Small pieces of 16 KB, and typing, touch and picture before files, so a download does not freeze the screen.

## Why this way
| Design | Verdict |
|---|---|
| **Relay on an own subdomain** | **Chosen.** Lebi's idea. No second app, no VPN slot, switched on and off by our app, both directions, plain port 443, no idle cost on the phone |
| `cloudflared` on the subdomain | Ready-made, but the laptop needs port 7844 **[doc]**, which a campus may block |
| Cloudflare Mesh | Chosen first, then replaced the same day. Ready-made, but a second app on the phone that takes its VPN slot, unknown battery use, not supported on Arch. **Plan B** |
| Own server with WireGuard | Direct paths, but about 4 to 5 dollars a month and a server to defend. A prototype worked in a simulated network |

The price of the choice:
- **We write the relay and the carrier**, and mistakes in them are ours. The sealing is standard TLS, not our own.
- **No direct path.** Everything goes through Cloudflare, also on the same campus. No internet, no link.
- **Delay.** Measured on a phone hotspot: 38 ms to Cloudflare and back, and 72 ms to Singapore, in case the relay ends up there. With 35 ms for the screen itself **[lab]** that makes about 0.1 to 0.2 s from touch to picture **[guess]**.
- **TCP only.** A lost packet stops everything behind it for a moment, so the laptop's screen will stutter more on bad signal.
- **Free limits:** 100,000 requests a day, where 20 messages count as one, and enough running time for one relay all day **[doc]**. At 16 KB a message that is about 30 GB a day. After that it stops until 00:00 UTC.
- **Terms.** They forbid using the services "to provide a virtual private network or other similar proxy services" without written permission **[source 9]**. A private relay between two own devices is probably not meant. That is a reading, not a promise.

![Phone and laptop: straight across when together, through the relay when apart](architecture.svg)

## How a connection starts
1. Away is on: the laptop's carrier sits in its seat. An empty message now and then keeps the line open. The relay sleeps meanwhile and costs nothing **[doc]**.
2. Tap "Connect" on the phone. Its carrier takes the other seat. Cloudflare and the relay check lock 1.
3. The relay tells both that the other one is there.
4. The phone starts TLS with the laptop through the relay. Both check the pairing certificate: lock 2.
5. The usual KDE Connect link runs as the first stream. Both sides mark it as **away**, because it came from the carrier.
6. One fingerprint opens the features ([features.md](features.md)): lock 3.

If a device connects again, its new call replaces the old one. The other side is told, and lock 2 starts afresh.

## Near and away
A link has two separate properties: its **path** (Bluetooth, local network, relay) decides speed and data use, its **place** decides the rights.

| Place | Proof | Rights |
|---|---|---|
| **Near** | A live Bluetooth link between the two, the USB cable, or the laptop uses this phone's hotspot | As today |
| **Same network** | A direct link on a local network, but no proof of being near | As today, but no `sudo` approval, and what needs a fingerprint from away needs it here too |
| **Away** | Everything that came from the carrier | [features.md](features.md) |

**The same Wi-Fi does not mean near.** On a campus network the laptop can be a kilometre away, and strangers share the network.
- With Bluetooth on, nothing changes at the desk: one tap opens the screen, `sudo` works.
- With Bluetooth off on a shared Wi-Fi, `sudo` approval is refused and the laptop says "turn on its Bluetooth". The password works as always. **This is stage 1.**
- Each side decides from what it sees itself: over which link the packet **arrived**. The sender's word does not count.
- KDE Connect keeps one network link per device **[code]**. A local link that still answers within 2 s is never replaced by an away link, or the two would push each other out.
- Bluetooth can be extended by an attacker with radio equipment. That is why near alone never approves anything: a fingerprint is always needed too.

## The phone left behind
1. Switched on near, with a fingerprint, for 1, 7 or 30 days.
2. The phone's carrier then keeps its seat at the relay, like the laptop. By default only on Wi-Fi or while charging.
3. The laptop calls. The phone checks the permission and answers.
4. It ends after the chosen time, or when both are near again.

This is the only mode in which the phone does something while idle. The battery cost is measured in stage 6.

## Where the code goes
| Where | What |
|---|---|
| `away/relay/` | Relay and its tests |
| `away/carrier/` | Laptop's carrier |
| `away/guardian/` | Guardian and sign-in helper |
| `kdeconnect-android/.../away/` | Phone's carrier, Away page, link state, rules |
| `kdeconnect-kde/core/linkplace.*` | Near or away, asked by all plugins |
| `kdeconnect-kde/plugins/laptopfiles/`, same on the phone | Laptop files page |

Small edits in upstream files: the link's place and time limits in both `LanLinkProvider`s, the local port for payloads, and one check each in notes, screen saver, share, laptop screen and mirror.

## What it costs when idle
| Device | Away off | Away on, not connected |
|---|---|---|
| Phone | Nothing | Nothing. It calls only after a tap. Exception: "Left behind" |
| Laptop | Nothing | One tiny message about every minute, and no sleep |
| Relay | Nothing | Sleeps |

A screen session at 3 Mbit/s is about 1.35 GB an hour of the phone's mobile data.
