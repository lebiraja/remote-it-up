# What can go wrong

How likely: **often**, **sometimes**, **rare**. These are estimates until stage 0 and real use.

## 1. The five that will hurt most
1. **The laptop goes to sleep after an hour**, also on the charger. That is GNOME's normal setting.
2. **The login page ends the laptop's internet** and nobody is there to sign in.
3. **The laptop restarted** and waits at the login.
4. **The campus blocks our subdomain**, for example as an unknown site.
5. **"Connected", but nothing usable:** relay reached, service hung, screen locked, or a file that looks sent and is not.

## 2. Laptop alone
| # | Failure | Likely | Noticed by | Repairs itself | Phone shows |
|---|---|---|---|---|---|
| L1 | Idle sleep | often | A goodbye, sealed and kept by the phone if linked at that moment | Prevented on the charger | "Asleep since 14:05. You cannot wake it from here". Without a goodbye only "Does not answer. Last seen 14:05" |
| L2 | Lid closed | sometimes | Lid signal | No | "Lid is closed: no picture. Files still work", or asleep |
| L3 | Charger loose, power cut | sometimes | Power signal | Sleeps at 20%, after a goodbye | "On battery, 62%" |
| L4 | Restarted (crash, update, battery) | sometimes | Seat empty: the carrier starts at login | No | "Does not answer. Last seen 14:05". It cannot be told from asleep |
| L5 | Service crashed or hung | sometimes | Carrier is there, no link after 20 s | Guardian restarts it after 5, 30 and 120 s, then every 10 minutes | "Restarting Remote It Up on the laptop" |
| L6 | GNOME hung, picture frozen | rare | No new picture, input without effect | Screen session restarts once | "The desktop does not react" |
| L7 | Whole system hangs | rare | Silence | No, unless a watchdog is on | "Offline since ..., no goodbye" |
| L8 | Wi-Fi driver hangs | rare | Joined, but no traffic | Steps 4 and 5 in [network.md](network.md) | Offline, then the log |
| L9 | Disk full | rare | Free space before a file | File refused before it starts | "Laptop has 300 MB left" |
| L10 | Wrong clock | rare | TLS certificate "not yet valid" | Pinned certificate does not depend on dates | |
| L11 | Update changed a part, old kernel modules gone | sometimes | Self-check at start | No updates by itself; "Ready to leave" warns of a pending restart | "Restart it before you leave" |
| L12 | Too hot | rare | Temperature | Screen session drops to Saving | "Laptop is hot" |
| L13 | Laptop's seat taken by an old, dead line | often | The newer call wins | Yes | |

## 3. Campus network
| # | Failure | Likely | Noticed by | Repairs itself | Phone shows |
|---|---|---|---|---|---|
| N1 | Wi-Fi drops | often | NetworkManager | Yes, section 2 of [network.md](network.md) | "Reconnecting", then "Offline since" |
| N2 | NetworkManager gave up | sometimes | Not connected, network visible | Yes, connects again for ever | Same |
| N3 | Login page | often | NetworkManager, or relay silent | Yes, if allowed | Offline meanwhile. Afterwards: "Signed in to the Wi-Fi again at 11:00" |
| N4 | Login page changed, captcha, code | rare | Form not understood | No | Offline, unless another way is left. Then: "Someone has to sign in" |
| N5 | Password changed or expired | sometimes | Rejected | No. Few, slow tries ([network.md](network.md)) | Offline. "Ready to leave" reminds of a changed password |
| N6 | Wrong device address after a restart | sometimes | Rejected or timeout | Sets the registered one from the profile | In "Ready to leave" |
| N7 | Campus blocks UDP | sometimes | | Does not matter: we only use TCP 443 | |
| N8 | Campus blocks both, or inspects encryption | sometimes | Neither answers, or wrong certificate | No, and no tricks | "This network does not allow it" |
| N9 | Laptop joins somebody's open hotspot instead | sometimes | Network name | Allowed list only while Away is on | Name of the network on the state card |
| N10 | Fake network with the same name | rare | Certificate check | Refuses, once the profile is fixed | Offline |
| N11 | Campus down | sometimes | | Waits, returns by itself | Offline |
| N12 | Lab cable without internet takes over | sometimes | Server silent on the cable | Agent tries each network | |
| N13 | Large packets get lost on the way | rare | Line opens, then silence | TCP handles most of it | "The line drops large packets" |
| N15 | IT asks about the traffic | sometimes | A person | | The honest answer: a private connection between two own devices, over an own subdomain |

## 4. Phone
| # | Failure | Likely | Noticed by | Repairs itself | Phone shows |
|---|---|---|---|---|---|
| P1 | No signal: lift, basement, train | often | No data 3 s | Yes | Last picture, darker, "Reconnecting" |
| P2 | Wi-Fi to mobile data | often | Android's signal | New call at once, files go on, the screen opens again | "Now on mobile data" |
| P3 | Phone on a Wi-Fi with its own login page | sometimes | Android says "no internet" | Uses mobile data beside it | "This Wi-Fi needs a login" |
| P4 | Another VPN or ad blocker is on | sometimes | Android ends ours | No fight | "Another VPN is on. Android allows one" |
| P5 | Android or the maker stops the app | sometimes | Service gone | Foreground notice, battery exception | Notice disappears; one tap |
| P6 | Mobile data used up, slow after the limit | sometimes | Slow, long delay | Steps down | "Slow line", data counter |
| P7 | Fingerprint fails, wet finger, new finger | sometimes | Android | | "Use the laptop, or try again later". No weaker way in |
| P8 | Phone empty | sometimes | | | Nothing. No second key exists |
| P9 | App updated on one side only | sometimes | Versions swapped at hello | Old features keep working | "Update the laptop to use this" |
| P10 | Weak signal, many lost packets | often | Measured delay | Lower picture quality | "Slow connection" |
| P11 | Certificate revoked, expired or deleted with the app's data | rare | Relay refuses with 403 | No | "This phone is no longer allowed in. Set up Away again near the laptop" |

## 5. Cloudflare
| # | Failure | Likely | Noticed by | Repairs itself | Phone shows |
|---|---|---|---|---|---|
| S1 | Outage at Cloudflare | rare | Both sides have internet, the relay is silent | Returns by itself | "Cloudflare does not answer. Nothing to do but wait" |
| S2 | Account closed, terms or free plan changed, domain not renewed | rare | Name not found, or refused | No | "Look at your Cloudflare account". Plan B is in [architecture.md](architecture.md) |
| S3 | Long detour, for example through another country | sometimes | Measured delay | No | Delay in numbers |
| S4 | Free daily amount used up | rare | Relay refuses with 429 or 1027 | At 00:00 UTC, which is 05:30 in India | "Daily limit reached. Back at 05:30" |
| S5 | Relay restarted or updated | sometimes | Both lines break | Both call again within seconds | "Reconnecting" |
| S6 | Relay and app do not fit together after an update | sometimes | Version in the first message | Old version keeps working for one release | "Update the relay" |
| S7 | The certificate rule is missing or wrong in the dashboard | sometimes | Setup tries a call without a certificate, which must fail | The relay still checks by itself | Setup: "The door is open. Fix the rule" |

## 6. Files and screen
| # | Failure | Likely | Noticed by | Repairs itself | Phone shows |
|---|---|---|---|---|---|
| F1 | Break in the middle | often | Size | Goes on from there | "60%, waiting" |
| F2 | File changed meanwhile | rare | Date, checksum | Starts again | "It changed. Starting again" |
| F3 | Says "sent", but is not | sometimes today | Checksum | "Done" only after it matches | |
| F4 | Several files, long pause | often today | | 15 s instead of 1 s | |
| F5 | A click arrives late and hits something else | rare | Age of the input | Thrown away after a break | |
| F6 | Key stays pressed after a break | sometimes | Break | All keys released on both sides | |
| F7 | Screen black: display off or no display | sometimes | No picture in 8 s | Wakes the display once | "The laptop's display is off" |
| F8 | First "Allow" never given | sometimes | Known in "Ready to leave" | No | "Allow it once at the laptop" |
| F9 | Laptop locks during the session | often | Known today | Unlock with a finger, goes on | "Laptop is locked" |
| F10 | GNOME's own remote desktop is on | rare | Known today | No | As today |

## 7. The silly ones
| # | Reason | Answer |
|---|---|---|
| X1 | Away was never switched on | "Ready to leave", and a hint when leaving with Away set up but off |
| X2 | The laptop used **this phone's hotspot** and went offline with the phone | Checked before leaving |
| X3 | Charger plugged in, switch at the wall off | Checks that it really charges |
| X4 | Somebody unplugged it to charge their own phone | Watch list |
| X5 | Laptop put into a bag "just for a minute", lid closed | Asleep, says so |
| X6 | Airplane mode since the last exam | "No internet on this phone" |
| X7 | Room mate shut it down "to be nice" | Goodbye note: "Shut down at 14:05" |
| X8 | Caps Lock, or another keyboard layout, while typing the password from away | State of Caps Lock and layout beside the password field |
| X9 | Bluetooth still links through the wall, so it counts as near while the laptop is next door | Fine: `sudo` and unlock still need the fingerprint |
| X13 | Bluetooth is off at the desk, so `sudo` on the phone is refused | The message says "Turn on Bluetooth" |
| X10 | Phone returns to the room, but the link still runs through the relay and uses data | Near wins: the app moves to the local link within 30 s |
| X11 | The guardian itself crashed | systemd restarts it. The carrier works without it |
| X12 | Everything works, but nobody trusts it | The state card always says what is going on and since when |

## 8. Rules for every message
- What happened, since when, and the one thing that helps. Never only "Error".
- "Offline" always has a reason or says "no word since".
- Nothing spins longer than 15 s without a sentence.
- In the apps the parts have plain names: "at your desk", "same Wi-Fi", "away, through Cloudflare".
- Never "try again" when trying again cannot help.
- A code for the log beside each text: `L1`, `N3` and so on, the same as in these tables.
