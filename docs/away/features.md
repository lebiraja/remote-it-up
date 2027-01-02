# Features from away

**A** = phone with Lebi, laptop alone. **B** = laptop with Lebi, phone left behind.
Rights: **free** = always, **1 fingerprint** = once per connection, **each time** = a fingerprint for every use, **switch** = allowed before leaving, **off**.
**This table is the only list of rights.** What is not in it is refused, in both directions, also for files waiting in the outbox.

## First version
Built so far, and stricter than the tables below:
- **Everything needs the one fingerprint**, also what is marked "free". Before it, the phone only sees the laptop's state.
- "Each time" does not exist yet, so sleep, restart and shut down are refused. So are commands and links. The phone says "This works only near the laptop".
- Clipboard: phone to laptop only.
- A session also counts as "unlocked here" if somebody unlocks the laptop by hand during it. It is locked at the end either way.

## 1. Existing features
| Feature | A | B | What changes |
|---|---|---|---|
| **Laptop screen** | 1 fingerprint | | Works through the relay. Adapts to the line, 60 s to come back instead of 20, own error texts instead of "no Wi-Fi". The first "Allow" on the laptop must be done near |
| **Unlock laptop** | each time | | Needed almost always: the laptop locks when the phone walks away. **The same fingerprint also opens the connection and the screen**, so the usual start is one tap and one fingerprint. 10 s to find the phone instead of 3 |
| **`sudo` approval** | **off** | **off** | Refused on both routes: over the link and directly at port 47123. The password still works |
| **Send file, phone to laptop** | 1 fingerprint | switch | Resume, 15 s instead of 1 s between files. Never opened by itself on the laptop |
| **Send file, laptop to phone** | from the new Laptop files page | switch | |
| **Browse phone files on the laptop** | off | switch | Unmounts after 60 s without contact, instead of a hanging file manager |
| **Mirror the phone** | off | switch | adb runs as a stream inside our own sealing, no searching on the network. **It must check that it is this phone** before using an adb connection that already exists **[code]** |
| **Phone as webcam** | off | switch | Lower bitrate |
| **Touchpad, keyboard** | 1 fingerprint | | Offered inside the laptop screen. Old moves, clicks and keys are thrown away after a break: a late click could hit another window |
| **Presenter** | 1 fingerprint | | |
| **Drawing tablet** | off above 100 ms | | |
| **Commands** | 1 fingerprint, only marked ones | | New: output on the phone |
| **Lock laptop** | free | | |
| **Sleep, restart, shut down** | each time | | Warning: "You cannot turn it on again from here" |
| **Clipboard** | 1 fingerprint, on a tap | switch, on a tap | No automatic copying: passwords would land on an unattended laptop |
| **Media, volume** | 1 fingerprint | switch | |
| **Phone notifications on the laptop** | off | switch | Reading and answering are two switches |
| **Laptop notifications on the phone** | 1 fingerprint | | They can hold private text, so an unlocked phone alone does not show them |
| **SMS** | off | switch | Reading and sending are two switches. Reading includes login codes, and the switch says so |
| **Call notice, pause music** | off | switch | |
| **Edge Notes** | texts only, 1 fingerprint | switch, texts only | Recordings wait until near. Today any network link counts as Wi-Fi **[code]** |
| **Contacts** | off | off | Wait until near |
| **Battery, signal, ping, ring** | free | free | Ringing the phone needs it reachable (B) |
| **Keep the screen unlocked while linked** | **off** | off | Would keep an empty laptop open **[code]** |
| **Walk-away lock** | Bluetooth only | | The relay never counts as "the phone is back" |
| **Shared mouse and keyboard, second monitor** | off | off | Made for devices side by side |
| **Pairing, changing Away settings** | off | off | Near only |

## 2. Files in both directions
**Today:** the phone cannot look into the laptop. It has a file server for the laptop, but there is no page for the other direction **[code]**.

**New plugin `laptopfiles`:**
1. The phone asks for a folder list. The laptop answers only for the folders Lebi chose (start: Downloads, Documents, Desktop, Pictures).
2. A tap fetches a file. A long press picks several.
3. The file travels in pieces with its size, date and a checksum. A break keeps the piece that arrived.
4. After a break the phone asks from the last good position. If size, date or checksum differ, it starts again.
5. "Done" appears only after the checksum of the whole file matches.

| Packet | Fields |
|---|---|
| `kdeconnect.remoteitup.files.request` | `action` (`list`, `get`, `cancel`), `root`, `path`, `transfer`, `offset` |
| `kdeconnect.remoteitup.files` | `state` (`roots`, `list`, `file`, `done`, `error`), `size`, `modified`, `sha256`, `reason` |

**On the phone:** saved in Downloads. Before the start it shows size, free space and the expected time. A running transfer has a notification, goes on with the screen off and during a call, and keeps the connection open.

Hidden files, links that lead out of the chosen folders, and everything outside them are refused. Reading only: deleting or renaming is not part of it.
`share` gets the same resume. A side with an older version gets the old way.

**Outbox:** a file sent while the other side is not reachable waits **on the sender**, marked "Waiting for your phone". It goes out at the next connection, for 7 days. Nothing is stored in between.
Above 20 MB on mobile data the phone asks first.

## 3. Laptop screen on a slow line
| Step | Picture | Rate | Used when |
|---|---|---|---|
| Sharp | 1920 | 30 | Direct and fast |
| Normal | 1280 | 30 | Start |
| Saving | 960 | 15 | Slow, or by choice |
| Still | One picture per change | | Very slow, for reading |

- Down after two bad measurements in a row, up after ten good ones. "Bad" means the delay is 150 ms above the best recent delay. RustDesk uses the same idea.
- Whether `gnome-remote-desktop` can change size and rate during a session is **not known**. If not, a step means a quick reconnect with the last picture shown.
- The data used is always visible, with a warning at 500 MB.

## 4. New features
| Priority | Feature | Use | Stage |
|---|---|---|---|
| **Must** | **Ready to leave**: one button that checks everything before going out | Most failures can be found at the desk | 3 |
| **Must** | **Laptop state card**: online, charger, battery, locked, last seen, why offline | Never guess again | 3 |
| **Must** | **Guardian**: reconnect, sign in, stay awake | The laptop is alone | 4 |
| **Must** | **Laptop files**, resume, outbox | Files from the hostel | 5 |
| **Should** | **Private screen**: the laptop's own display goes dark while controlled from away | Lab and hostel room mates | 6, needs a test with GNOME |
| **Should** | **Lock at the end**: a session that unlocked the laptop locks it again | Never leave it open | 6 |
| **Should** | **Someone is at your laptop**: a real key, mouse or touchpad was used during the session. Needs a test whether GNOME lets us tell it from the phone's own input | Lab. One tap to lock and end | 6 |
| **Should** | **Commands with live output**, and "tell me when it is done". The phone stays connected while such a job runs, which costs battery | Builds and trainings without the screen. Until then: open the app and look | 8 |
| **Must** | **Sign in the laptop's top bar**: "Away is on", who is connected, what this is, and Off | Fair to others in a lab, and an honest answer when someone asks | 3 |
| **Should** | **Watch list**: charger pulled, lid moved, USB plugged in, wrong password typed | Left in the lab. Shown at once if connected, else at the next connection | 8 |
| **Later** | **Open a laptop web page on the phone**: a local development server such as port 3000 | Testing own web apps | 8 |
| **Later** | **Sound** of the laptop on the phone | Already wanted for near | 8 |
| **Later** | **Alerts without a connection** | Needs Google's push service or a second permanent connection. Decision 5 | |
| **Later** | **Terminal page** | The screen already offers one. Own security decision | |
| **Later** | **Login after a restart**, through GNOME's own remote login | Solves the worst case, but opens the login screen to the relay. Own security decision | |
| **Not planned** | Reaching other devices on the laptop's network, exit through the laptop, several users | Would turn it into a general VPN | |

## 5. During use
- **"In use"** means: the screen is open, something was typed or tapped, a file is running, or a watched job runs. State updates do not count.
- The away link closes 10 minutes after the last use. The fingerprint counts until then, for 4 hours at most.
- **A phone call:** the picture pauses, the session waits up to 10 minutes, files go on, the laptop stays unlocked because the phone is still connected.
- **Away stays on** until Lebi switches it off, or after 30 days without being near. The phone warns 5 days before.

## 6. Time limits
| Where **[code]** | Near | Away |
|---|---|---|
| Hello and encryption of a new link, both timers | 1 s | 5 s |
| Data without an answer | 10 s on the laptop, 60 s on the phone | 30 s on both |
| Next file of several | 1 s | 15 s |
| Other side fetches a file | 10 s | 30 s |
| Mounting phone files | 10 s | 30 s |
| `phonesudo` finds the phone, unlock only | 3 s | 10 s |
| Laptop screen comes back | 20 s | 60 s |
| Encryption of the screen's gate | 5 s | 10 s |
