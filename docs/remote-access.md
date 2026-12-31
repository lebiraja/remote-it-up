# Using everything from another network

**Status: a plan. Nothing here is built.** It would change the "short range only" rule, so building it needs Lebi's yes.
Every claim is marked: **[tested]** in a sealed test network on 31 December 2026, **[code]** read in this repo, **[source]** from the linked page, **[to test]** not known yet.

## 1. The short version
- One private WireGuard tunnel joins the phone and the laptop. Every feature runs inside it. No feature gets its own tunnel.
- The phone calls the laptop directly. There is no relay, no company in between and no account.
- **It only works if the laptop can be reached from the internet.** Stage 0 checks that before anything is built.
- The service already links through such a tunnel without a code change **[tested]**. What breaks is around it: finding each other, reconnecting, time limits, mobile data, battery, and rules that assume "linked means nearby".
- Being far away gets stricter rules than being near. One tap is enough at the desk, not from another city.

## 2. Three situations
| | You have | Left behind | Useful there |
|---|---|---|---|
| **A** | Phone | Laptop | Laptop screen, touchpad, files from the laptop, commands, lock |
| **B** | Laptop | Phone (forgotten at home) | Mirroring, notifications, SMS, files from the phone, making it ring |
| **C** | Both, on different networks | Nothing | Everything, but a hotspot is simpler and faster |

A and B are different problems. In A someone can touch the fingerprint reader. In B nobody can, so the phone must have been prepared before.
Mirroring in situation A shows the phone in your hand on a laptop you are not at. It works, but has little use.

## 3. What was tested
Two copies of the real laptop service, each in its own network, joined only by WireGuard, with added delay and loss. A filter blocked every other path.
The phone app was **not** part of this. Its side comes from reading the code.

| Test | Result |
|---|---|
| No tunnel address configured (control) | No link. Broadcasts do not pass the tunnel |
| Address configured, 0 / 100 / 300 / 600 ms round trip | Linked after 0.3 / 0.8 / 1.8 / 3.4 s |
| 1000 ms round trip | **No link.** The service hangs up after 1 second |
| 100 ms with 3% loss (2 runs), 300 ms with 5% loss (3 runs) | Linked every time, after 0.8 to 2.3 s |
| Phone's address changes in the middle, as from Wi-Fi to mobile data | Same connection goes on |
| No signal for 5 or 20 s | Same connection goes on |
| No signal for 50 s | Link dropped after 35 s and **did not come back** in 25 s, although the tunnel worked again |
| Tunnel and a direct network at the same time | The link landed on either one, by chance |

One run each unless noted.

## 4. Design

### 4.1 The tunnel
| Part | Choice | Why |
|---|---|---|
| Protocol | WireGuard | In the Linux kernel, does not answer strangers, survives a change of network |
| Phone | The official library `com.wireguard.android:tunnel`, Apache 2.0 **[source 1]**, inside our app | One app, one switch |
| Laptop | Interface `riu0`, set up once by a root tool like `phonesudo enable` | Needs root once, not daily |
| Addresses | One private IPv4 address each, single-host routes (`/32`) | Mirroring and the approval check only know private IPv4 **[code]** |
| Address range | Picked at setup from `10.0.0.0/8`, checked against all current routes. Never `100.64.0.0/10` | Docker and hotspots use private ranges, mobile providers use `100.64.0.0/10` |
| Packet size (MTU) | 1280 | Mobile networks often carry less than 1500 |
| What goes through | Only the laptop's one address | The phone's other traffic stays outside |
| Port | One UDP port on the laptop, chosen at setup | The only thing visible from the internet |

All apps on the phone could reach the laptop's tunnel address. The laptop's firewall (4.5) limits what they find there. Limiting the tunnel to our app would break mirroring, because adb answers from another system process **[to test]**.

### 4.2 Setting it up
Only while both are near and paired:
1. Lebi runs the setup tool once with `sudo`. It makes the laptop's key, the interface and the firewall rules.
2. The phone asks for a fingerprint, and the laptop asks "Allow this phone from other networks?".
3. Both swap public keys and one extra shared key over the existing paired link.
4. The check in 4.7 runs from outside, over mobile data.

The laptop's key is readable by root only. The phone's key is encrypted with a Keystore key in the app's private storage, because WireGuard has to read it while running. Unpairing or "Forget" removes the other side's key.

### 4.3 Finding the laptop
The phone needs an address that works from outside. In this order:
1. **IPv6 address of the laptop.** Best case. The router must let the one UDP port in.
2. **Public IPv4 address** with one forwarded port.
3. **Neither:** the provider shares one IPv4 address between homes and blocks IPv6. Then there is no direct way in.

Home addresses change. Options:
| Option | Works when the address changes while away | Cost |
|---|---|---|
| **Remember the last address**, refreshed on every contact | No | Nothing |
| Fixed address from the provider | Yes | Usually a fee |
| A DNS name that the laptop keeps up to date | Yes | An account with a DNS provider. It sees the address, never the content |

Start with the first. The third touches the "no cloud account" rule, so it is Lebi's decision.
In situation B the phone calls the laptop as well. So the **laptop** must be reachable where it is, and in a college or café it usually is not.

### 4.4 When the tunnel runs
| Mode | Tunnel is up | Battery |
|---|---|---|
| **Off** | Never. The default until set up | None |
| **On demand** (default after setup) | From a tap on "Connect from away" until 10 minutes after the last use | Only while used |
| **Stay reachable** | Whenever the two are not near each other | A signal at least every 25 to 30 s |

A phone behind a provider's network is only reachable while it keeps sending; WireGuard has this off by default **[source 2]**. The service's own connection also checks every 30 s when idle **[code]**, which is 2,880 times a day. On Wi-Fi that is cheap. On mobile data it wakes the radio, against the "idle costs nothing" rule. So "Stay reachable" is a separate choice, by default only on Wi-Fi or while charging.
**Making the phone ring, notifications and situation B all need "Stay reachable".**

### 4.5 Firewall
On `riu0` the laptop accepts, from the phone's tunnel address only:
- TCP 1716 to 1764: the link, files, and the screen's gate (1730 to 1738)
- UDP 1716: the first hello

Everything else is dropped, and nothing is forwarded. This needs an own `nftables` table that acts before address translation: ports published by Docker otherwise pass by `ufw`. `ufw` additionally needs a rule for the UDP port and for `riu0`.

### 4.6 Near and away
The heart of the change. Today "linked over the network" means "nearby" in many places.
- Every link gets a kind: **near** (Wi-Fi, hotspot, Bluetooth) or **away** (its own address is on `riu0`). It shows as "Tunnel", not "LAN".
- **Near always wins.** A new near link replaces an away link. A new away link is refused while a near link answers. If the near link does not answer a ping in 2 s, the away link takes over.
- Both sides use the same rule, or they would swap links for ever.
- Once a near link holds for 30 s, the tunnel closes.
- An away link starts **closed**: only status, ping and ring pass. A fingerprint opens it (5.2).
- Each side checks this for the packets it **receives**. The sender's word does not count.

### 4.7 "Ready to leave" check
Most failures can be found at home, not on the road. One button checks:
| Check | If it fails |
|---|---|
| The laptop's internet is not the phone's own hotspot | "Your laptop gets its internet from this phone. It goes offline when you leave" |
| Laptop is on the charger | "It will run until the battery is empty" |
| Laptop will not go to sleep | Offers to keep it awake while charging |
| A real connection from mobile data, with the phone's Wi-Fi left out | Says which step failed: no public address, port closed, or wrong key |
| No system update waits for a restart | "After a restart it stays locked and out of reach until someone logs in" |

## 5. Security

### 5.1 What could go wrong
| Danger | Answer |
|---|---|
| Strangers scan the open port | WireGuard does not answer without a valid key. Nothing else is open |
| Someone breaks the tunnel's key | They still need the pairing certificate, and a signature for the screen |
| Phone stolen while unlocked | Away needs a fingerprint for everything that can see or change the laptop |
| Phone stolen, owner has no laptop at hand | Permission ends by itself after 30 days without being near. Erase the phone with Android's own service |
| Laptop stolen while unlocked | Phone → "Block this laptop". What a laptop may do from away is off by default (5.3) |
| Another device on the home network | Sees only the UDP port. The tunnel gives it nothing |
| Someone sits at the laptop while you use it from away | They see everything and can type. The laptop says so on screen, and locks when the session ends |
| A bad app on the phone uses the tunnel | It reaches only the ports in 4.5, which all ask for the pairing certificate |

### 5.2 Who may do what in situation A (phone away, laptop at home)
| Level | Features |
|---|---|
| **Always** | Battery, signal, ping, making a device ring, lock the laptop |
| **After one fingerprint** (until the tunnel closes, or 15 minutes unused) | Laptop screen, touchpad, keyboard, presenter, drawing tablet, clipboard, files, commands, media and volume, sleep |
| **Fingerprint every time** | Unlock the laptop, shut down, restart |
| **Never from away** | Approve `sudo`, pair a new device, change these settings |

Unlocking has to work from away: the laptop locks itself when the phone leaves, and a locked laptop shows no screen. It keeps today's signed approval. `sudo` stays near-only, because a wrong tap on the road should not give root. The password still works for it, also on the remote screen.

### 5.3 Situation B (laptop away, phone at home)
Nobody can touch the phone, so permission is given before: "This laptop may use this phone from other networks", off by default, switched on with a fingerprint, for 1, 7 or 30 days.
Mirroring, SMS, notifications and files are separate switches. Mirroring gives everything, so it says that.

## 6. Every feature
**Now** is what the code would do through a plain tunnel today.

### Screens and camera
| Feature | Now | Problem | Fix |
|---|---|---|---|
| **Laptop screen** | Should connect | Set for a local network, does not adapt to a slow one **[code]**. Ends when the laptop locks. Gives up after 20 s without connection. Says "no Wi-Fi" | Quality steps by measured speed; 60 s to come back; own messages; unlock and go on |
| **Mirroring** (phone on the laptop) | Partly | See P9 to P11 | `mirrored --away`: only the known address, small picture, no searching |
| **Phone as webcam** | Partly | Always 1920x1080 **[code]**. Same search as mirroring | Lower bitrate, same size, because apps cannot follow a change. Off on mobile data unless confirmed |
| **Camera window** | Same as webcam | Same | Same |
| **Second monitor** (upstream) | Unlikely | Opens another program with a bare address and port | Off from away |

### Control
| Feature | Now | Problem | Fix |
|---|---|---|---|
| **Touchpad and keyboard** | Works, late | Without the screen you type blind. Late moves arrive in a burst | Offer the laptop screen instead. Drop old moves, never keys or clicks |
| **Drawing tablet** | Works, late | Unusable with delay | Off above 100 ms, and say why |
| **Presenter** | Works | Next slide may be late | Leave as it is |
| **Typing and pointing on the phone from the laptop** | Works | Situation B only, types into a locked phone | Follows the mirroring switch |
| **Shared mouse and keyboard** | Works, late | Meant for two devices side by side | Off from away |
| **Commands** | Works | Can do anything on the laptop, nobody sees the result | Fingerprint; mark each command "also from away", off by default |
| **Lock, sleep, restart, shut down** | Works | After sleep, restart or shutdown the laptop is **gone** until someone is there | Warn, ask for the fingerprint, say "you cannot wake it from here" |
| **Media and volume** | Works | Plays in an empty room | Leave, after a fingerprint |

### Files and data
| Feature | Now | Problem | Fix |
|---|---|---|---|
| **Send files** | Works | No resume: a break starts from zero. Several files stop after a 1 s pause (P7). Costs mobile data | Resume by position; 15 s pause; ask above 20 MB on mobile data |
| **Browse phone files** | Works, slow | File manager hangs when the phone disappears, because it waits for a reconnect **[code]** | Give up after 60 s and unmount |
| **Clipboard** | Works | Copies every change by itself, also passwords | From away only on a tap |
| **Edge Notes** | Works | Takes every network link for Wi-Fi, so recordings go over mobile data (P6) | Texts only from away. Recordings wait until near |
| **Contacts** | Works | Full sync costs data | Only when near |

### Messages and calls
| Feature | Now | Problem | Fix |
|---|---|---|---|
| **Phone notifications on the laptop** | Works | In A they appear on an unattended laptop | Off in A, on in B |
| **Laptop notifications on the phone** (off by default) | Works | None beyond data use | Leave |
| **SMS** | Works | Pictures cost data. In B it can read login codes | Own switch in B; pictures on tap |
| **Calls: notice, and pause music** | Works | In A it stops the music at home for someone else | Off in A |

### Status and safety
| Feature | Now | Problem | Fix |
|---|---|---|---|
| **Battery, signal, ping** | Works | None | Send changes only |
| **Make the phone ring** | Only with the tunnel up | A lost phone does not switch it on | "Stay reachable". Say plainly that it does not replace Android's own finder |
| **Make the laptop ring** | Works | None | Leave |
| **Approve `sudo`** | **Would work from away** | The phone accepts any private address and calls it nearby **[code]**. The request also travels over every link | Phone refuses `sudo` requests that came through the tunnel, on both routes |
| **Unlock the laptop** | Would work | 3 s to find the phone **[code]**, too short on a slow line | 10 s through the tunnel, password always beside it |
| **Walk-away lock** | Works | Uses Bluetooth only, which is right | A tunnel link must never count as "the phone is back" |
| **Keep the screen on while linked** (off by default) | **Dangerous** | Would keep an empty laptop unlocked | Ignore away links |
| **Bluetooth link** | Not from away | Range | Leave |
| **Pairing** | Would work | Nobody should pair from away | Refuse in the tunnel |

## 7. Problems and fixes
Sorted by how badly they hurt.

### Must be solved, or it does not work
**P1. The laptop cannot be reached.** Shared IPv4 addresses and closed routers are common; reports about Indian providers differ by plan and city **[source 3]**. *Fix:* 4.3, decided by stage 0. Without a public address on either protocol this plan stops there.

**P2. The laptop's internet is the phone's hotspot.** It goes offline the moment the phone leaves. *Fix:* another connection for the laptop. The app detects it and warns (4.7).

**P3. The laptop falls asleep.** GNOME can suspend it even on the charger. A sleeping laptop cannot be woken through the tunnel. *Fix:* hold off sleep while from-away access is on **and** it is charging. On battery it may sleep. With a closed lid it sleeps too, unless Lebi chooses otherwise, because of heat in a bag.

**P4. The link does not come back after a dead spot [tested].** Nothing tries again until the network changes. *Fix:* after a loss with the tunnel up, the phone says hello again after 1, 2, 4 … up to 60 s. It stops when the tunnel closes, so there is no endless polling.
*Test:* the 50 s run of section 3 must link again within 5 s of the signal's return.

**P5. Neither side finds the other.** Broadcast and mDNS stop at the tunnel **[tested]**. *Fix:* when the tunnel comes up, the phone sends its hello to the laptop's tunnel address. The app already reacts to a new VPN network **[code]**. The address stays out of the list of custom devices.

### Would do damage
**P6. "LAN" is taken for "free and near".** Recordings and files would use up mobile data. *Fix:* the link kind of 4.6, and one question "may I use much data?" that features ask instead of looking at names.

**P7. Time limits for a local network [code].**
| Where | Now | From away |
|---|---|---|
| Laptop: hello and encryption of a new connection | 1 s | 5 s, for the tunnel address only |
| Laptop: data without an answer | 10 s | 30 s |
| Phone: next file of several | 1 s | 15 s |
| Phone: other side fetches a file | 10 s | 30 s |
| `phonesudo`: finding the phone | 3 s | 10 s |
| Laptop screen: come back after a break | 20 s | 60 s |

Near values stay. They keep `sudo` fast.

**P8. Two paths at once [tested].** The newest connection wins, and either path can be the newest. A picture could run over mobile data with the phone beside the laptop. *Fix:* "near wins" in 4.6.

**P9. Mirroring searches the wrong network [code].** If the known address fails, `mirrored` tries every device on the current network that offers wireless debugging, then scans 20,000 ports of the phone's address. After a success it remembers **the current network** as one where the phone lives. Started later from a terminal, it searches all devices there for adb. From away that would be a college's or café's network. *Fix:* `--away` uses the tunnel address and port 5555 only, and remembers nothing.

**P10. Mirroring needs adb, and adb is fragile.** "Wireless debugging" may switch itself off when the phone changes or leaves Wi-Fi **[source 4]**. The older way (`adb tcpip 5555`) should work without Wi-Fi **[to test]**, but ends with every restart of the phone and needs the cable again. *Fix:* the "Ready to leave" check looks at it, and the message says that a cable is needed.

**P11. `adb tcpip` listens on every network of the phone, not only on the tunnel.** Only adb's own key protects it there. *Fix:* offer to switch it off when mirroring from away is not wanted. A normal app cannot limit it to one network.

**P12. Android allows one VPN at a time [source 5].** Ours ends another one, and the other way round. *Fix:* say so before starting. If another VPN takes over, show "Another VPN is on" and do not fight for it.

### Makes it unpleasant
**P13. Slow pictures.** The upload speed at home sets the limit. *Fix:* three steps: sharp (1920, 30 pictures/s), normal (1280, 30), saving (960, 15). Start at "normal", go down when pictures queue up, go up slowly. For mirroring the start is `-m 1024 -b 2M --max-fps 30`.

**P14. Delay.** At home, touch to picture took 31 to 39 ms without Wi-Fi. The way through the internet is added in both directions. *Fix:* cannot be removed. Touchpad mode draws its pointer on the phone at once. The delay is shown.

**P15. Mobile data.** *Fix:* show what a session has used, warn at 500 MB, limit adjustable.

**P16. Some networks block UDP.** WireGuard has nothing else. *Fix:* a second port, UDP 443, on request. If that is blocked too, say so and suggest mobile data.

**P17. Restarts.** After a restart or a power cut the laptop waits at the login. The service does not run before that. *Fix:* none that is safe. Automatic login would leave the desktop open to anyone who is there.

## 8. What the app says when it fails
No failure may end in an endless spinner. Every message says what happened and what helps.

| Situation | How it is noticed | Message | What happens by itself |
|---|---|---|---|
| Phone has no internet | Android says so | "No internet on this phone" | Tries when it returns |
| No answer from the laptop | No tunnel handshake in 15 s | "Your laptop does not answer. It may be asleep, offline, or its address has changed" with the time it was last seen | 3 tries, then stops |
| Network blocks the tunnel | Internet works, both ports silent | "It may also be this network. Try mobile data" | Tries UDP 443 |
| Tunnel up, service silent | Handshake, but no link in 20 s | "Your laptop is on, but nobody is logged in, or Remote It Up is not running" | Tries for 2 minutes |
| Tunnel key refused | Cannot be told from "no answer" | Same as "no answer", with "or remote access was removed" | Nothing |
| Certificate does not match | The link's own check | "This is not your laptop" | Closes the tunnel. No "continue anyway" |
| Permission ran out | Laptop says so | "Bring both together once to renew it" | Nothing |
| Fingerprint cancelled | Android says so | "Closed without your fingerprint" | Tunnel closes after 2 minutes |
| Laptop locked | Known since 0.7.0 | "Laptop is locked", button to unlock | Session goes on after it |
| Laptop goes to sleep | It says goodbye | "Your laptop went to sleep. You cannot wake it from here" | Closes the tunnel |
| Signal lost in a session | No data for 3 s | Last picture, darker, "Reconnecting…" | 60 s, then "Lost the connection" |
| Line too slow | Pictures queue up | "Slow connection, showing less detail" | Goes one step down |
| Another VPN takes over | Android says so | "Another VPN is on. Android allows one" | Stops |
| File broke off | Size does not match | "Stopped at 60%", button to go on | Goes on when linked |
| Both come near again | A near link holds 30 s | Nothing, or "Now on Wi-Fi" | Tunnel closes |

## 9. Edge cases
| Case | Expected |
|---|---|
| Wi-Fi to mobile data during a session | Goes on. Seen with the tunnel alone **[tested]** |
| A lift or tunnel, under 20 s | Goes on |
| Phone call during the laptop screen | Picture pauses, comes back after it. As at home |
| Laptop changes its Wi-Fi | Phone finds it only if the address is known. Else "does not answer" |
| Home address changes while away | "Does not answer", unless a DNS name is used |
| Home and away use the same private addresses | No effect, `/32` routes are more exact. If the tunnel's own address is taken, the setup picks another, at home |
| Laptop joins the phone's hotspot during a tunnel | Near wins, tunnel closes |
| Two phones | Each has its own key and address. One laptop screen session at a time, as today |
| Phone restarts | Tunnel off, except in "Stay reachable", which starts after the first unlock |
| App is stopped by Android | Session ends within 60 s, the laptop locks if the session had unlocked it |
| Remote It Up is updated on one side only | Unknown packets are ignored. The older side has no from-away button |
| Unpaired while away | Works at once. Pairing again needs both together |
| Wrong clock on one side | WireGuard refuses a handshake that looks older than the last one. Message: "does not answer" |
| Laptop's disk is full | File is refused before it starts |
| Airplane mode with Wi-Fi | Works |
| VPN permission is refused | "Android needs your OK for the tunnel", and nothing starts |
| Abroad, mobile data is roaming | "On demand" asks first. "Stay reachable" pauses |

## 10. Order of work
Each stage stands alone and ends with a yes or no.

| Stage | Work | Done when |
|---|---|---|
| **0. Can it work here?** | Plain WireGuard app and `wg`, no code. Phone on mobile data, laptop on the internet it will really have | The laptop answers from outside. Delay, speed and battery are written into this file. **If not, stop here** |
| **1. Know near from away** | Link kind, "near wins", data question, `sudo` near-only, time limits, reconnecting. Useful at home too | Section 3 passes with 1000 ms and 50 s. `sudo` through the tunnel is refused |
| **2. The tunnel in the app** | Setup, keys, modes, firewall, "Ready to leave", messages | Set up in under 2 minutes, every row of section 8 seen once |
| **3. Situation A** | Fingerprint gate, laptop screen with quality steps, unlock, lock at the end, files with resume | 30 minutes over mobile data, with a dead spot and a change of network |
| **4. Situation B** | Permission with an end date, `mirrored --away`, webcam, notifications, SMS | Phone at home is mirrored from another network |
| **5. Polish** | "Stay reachable", data counter, DNS name if wanted | One day of battery compared with the tunnel off |

Stage 1 comes first because it holds the safety rules. A tunnel without it would let `sudo` be approved from anywhere.
Stages 1 to 4 change sign-in code, so each needs Lebi's approval before merging.

## 11. How to test it
- **Every build:** the sealed two-network test, with delay (0, 100, 300, 600, 1000 ms), loss (0, 3, 5%), gaps (5, 20, 50 s), a change of address, and both paths at once. It always includes the run without an address, which must fail.
- **Unit tests:** near or away for every kind of address; the table in 5.2, packet by packet; "near wins" from both sides; the pauses between retries.
- **Must be refused:** another key, another certificate, a closed port, a Docker port through `riu0`, `sudo` from away, pairing from away, a screen without a fingerprint, an expired permission.
- **Emulator:** the VPN permission, another VPN taking over, a restart, the app being stopped.
- **Real devices, with Lebi:** mobile data, a day of battery, real sleep and lock, mirroring without Wi-Fi.

## 12. Decisions for Lebi
1. **Change the "short range only" rule?** Suggested: "Direct connections only. No relay, no account. From another network only through our own tunnel, and with stricter rules."
2. **A DNS name for a changing home address?** Suggested: not at first. See how often the address changes.
3. **`sudo` from away?** Suggested: no.
4. **"Stay reachable" on mobile data?** Suggested: no, only on Wi-Fi or while charging.
5. **What internet will the laptop have when the phone leaves?** Stage 0 cannot start without this.

If stage 0 fails, the remaining ways need a computer in between, which the project rules out. This plan does not include one.

## Not known yet
- Whether mobile providers let the laptop call the phone over IPv6. That would help in situation B.
- How much upload the laptop screen needs at each step.
- Whether adb answers through an app's VPN, and whether port 5555 works with the phone's Wi-Fi off.
- Whether Android's local network permission covers a VPN address.
- What the tunnel costs in battery.

## Sources
1. [WireGuard tunnel library for Android](https://central.sonatype.com/artifact/com.wireguard.android/tunnel)
2. [WireGuard quick start, on keeping a connection open](https://www.wireguard.com/quickstart/)
3. User reports, not official: [Jio Fiber](https://dev.to/jagadeesh0074/exposing-services-behing-cgnat-my-home-lab-experience-with-jio-fiber-2ed2), [Airtel Fiber](https://techenclave.com/t/airtel-fiber-port-forwarding-over-ipv6/274228)
4. [Android Debug Bridge](https://developer.android.com/tools/adb)
5. [Android VPN guide](https://developer.android.com/develop/connectivity/vpn)
