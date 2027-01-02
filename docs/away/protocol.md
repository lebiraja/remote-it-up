# Away: the contract between the parts

What each part may rely on. Change it here first, then on both sides.

## 1. Carrier to carrier
Inside the relay's binary messages (`away/relay/src/index.ts`): 4 bytes link number, then bytes of one TLS 1.3 stream.
The phone is the TLS client. Both sides accept exactly the certificate saved when pairing, nothing else. Application protocol: `riu-away/1`.
A new link number means a new TLS connection. Everything before it is void.

Inside TLS there are frames. All numbers are big-endian.

| Bytes | Field |
|---|---|
| 1 | Type |
| 1 | 0 |
| 2 | Length of the content, at most 16384 |
| 4 | Stream. 0 is the connection itself. The phone opens odd ones, the laptop even ones, each number once and rising |

| Type | Name | Content |
|---|---|---|
| 1 | HELLO | JSON `{"v":1,"device":"<own KDE Connect id>"}`. First frame of both sides, stream 0 |
| 2 | OPEN | 2 bytes port, 1 byte kind: 0 link, 1 live (screen, mirror), 2 bulk (files). Port 0 only for kind 0 |
| 3 | DATA | Bytes |
| 4 | CREDIT | 4 bytes: so many more bytes may be sent on this stream. It starts with 1 MB in each direction |
| 5 | FIN | No more DATA from this side. The other direction stays open |
| 6 | RESET | 1 byte: 0 over, 1 refused, 2 broken |
| 7, 8 | PING, PONG | 8 bytes that come back unchanged |
| 9 | BYE | JSON `{"why":"off"}`: `off`, `sleep`, `shutdown`, `battery`, `near`, `hung-up`, `time`, `unused` |

- The phone opens stream 1 as the **link**: KDE Connect packets, one JSON per line. There is exactly one.
- OPEN with a port is answered only if the app on the other side **announced** that port for this link. Otherwise RESET 1. Each announcement works once and ends after its time.
- At most 32 streams. Broken rules (wrong length, unknown type, more data than the credit, a used number) end the connection.
- Order of sending: stream 0, then link, then live, then bulk. While a live stream is open, a bulk stream keeps at most 128 KB under way.
- PING every 5 s while something is in use, otherwise none: the relay's own `ping` every 60 s keeps the line open. No sign of life for 10 s in use, or 90 s idle: dead.

## 2. Laptop: service and carrier
`kdeconnectd` listens on `$XDG_RUNTIME_DIR/remote-it-up/away.sock` (folder 0700). The carrier `remote-it-up-away run` connects. JSON, one object per line.

First line of each connection: `{"role":"control","v":1}` or `{"role":"link","device":"<phone id>"}`. After the second one come the bytes of the link stream.

| Carrier says | Meaning |
|---|---|
| `{"ev":"state","state":"connecting"}` | `connecting`, `waiting` (in the seat, no phone), `connected`, `refused` (403), `limit` (429, 1027), `offline`, `not-set-up`. With `delay` (ms), `in`, `out` (bytes) when known |
| `{"ev":"bye"}` | The phone hung up. Its fingerprint counts no more. A line that only broke does not say this |
| `{"ev":"port","id":7,"local":41234}` | Answer to `connect`. `local` is 0 if it is not possible |

| Service says | Meaning |
|---|---|
| `{"do":"announce","port":1740,"kind":"bulk","seconds":30}` | The phone may open a stream to this local port, once |
| `{"do":"withdraw","port":1740}` | No longer |
| `{"do":"connect","id":7,"port":1741,"kind":"bulk"}` | Give me a local port that leads to this port of the phone. It works once, for 5 s |
| `{"do":"bye","why":"sleep"}` | Say goodbye and hang up. The seat is taken again at once, except after `off` |
| `{"do":"retry"}` | Another network: call the relay again now |

Files in `~/.config/remote-it-up/away/` (0700): `config.json` `{"host":"...","device":"<phone id>"}`, `laptop.key` (0600), `laptop.csr`, `laptop.pem`, `phone.csr`, `phone.pem`. The service adds `pairing.pem` (the phone's KDE Connect certificate) and `own-id` when it accepts a phone.

The service starts and stops the carrier as the user unit `remote-it-up-away.service`. An announcement may arrive up to 300 ms after the phone's OPEN, as they travel on different sockets.

## 3. Laptop: for the desktop
Session bus, `org.kde.kdeconnect`, path `/modules/kdeconnect/away`, interface `org.kde.kdeconnect.away`.

| Member | Type | Meaning |
|---|---|---|
| `configured` | `b` | Set up. Otherwise show nothing at all |
| `enabled` | `b` | Away is on |
| `state` | `s` | As the carrier's `state`, or `off` |
| `deviceName` | `s` | The phone's name |
| `open` | `b` | The phone gave its fingerprint for this connection: it can see and change things |
| `since` | `x` | When `state` began, in ms since 1970 |
| `changed()` | signal | Any of these changed. Read them again |
| `setEnabled(b)` | method | On or off |
| `hangUp()` | method | End this connection. Away stays on |

## 4. Phone: for the page
`org.kde.kdeconnect.away.AwayState` and `AwayActions` in `AwayState.kt`.

## 5. Packets
| Packet | From | Content |
|---|---|---|
| `kdeconnect.remoteitup.away.request` | Phone | `action`: near only: `enroll` with `key`, `csr`; `checks`. Through the relay only: `challenge`; `sign` with `signature` |
| `kdeconnect.remoteitup.away` | Laptop | `state`: near: `question`; `setup` with `host`, `certificate`; `checks` with `checks`, a list of `{"id","ok"}`. Through the relay: `locked`; `challenge` with `challenge`; `open`. Both: `closed` with `reason` |
| `kdeconnect.remoteitup.away.laptop` | Laptop | `charging`, `battery`, `locked`, `lidClosed` |

### Setup, near only
1. The phone makes two keys in its Keystore: one for the relay's door, and one that needs a fingerprint for every signature. It sends `enroll` with the public half of the second and a signing request for the first.
2. The laptop asks the person in front of it. After "Allow" it sends `setup`. `certificate` is empty until Lebi has signed the request at Cloudflare. The phone asks again each time it is near.
3. `closed` reasons: `not-set-up` (no subdomain on the laptop yet), `bad-request`, `declined`, `failed`.

Ids of the checks: `away-on`, `seated`, `charging`, `lid-open`, `no-restart-waiting`, `screen-allowed`. The phone adds its own hotspot.

### Sign-in, on the link through the relay
1. Both send their `kdeconnect.identity`. The phone adds `returning: true` only if the line broke during a call that was open.
2. The laptop says `locked`, or `open` if the phone is returning within 60 s. Until `open`, both sides refuse every other packet, and KDE Connect does not know about this link.
3. The phone asks for the finger first, then for a `challenge` (valid for 30 s, works once), and sends `sign`. The signature covers `"remote-it-up away v1\n"`, the challenge and the SHA-256 of both pairing certificates: P-256, SHA-256.
4. The laptop says `open`, or `closed` with `bad-signature`. Three wrong ones end the connection.

What a fingerprint allowed ends with hanging up, Away off, being near, 11 minutes without use, 4 hours, or 60 s without a connection. If the laptop was unlocked during that time, it is locked again.

After `open`, `AwayRules.kt` and `awayrules.cpp` decide about every packet. Both hold the same list.

### Laptop files
| Packet | From | Content |
|---|---|---|
| `kdeconnect.remoteitup.files.request` | Phone | `action`: `roots`; `list` with `root`, `path`; `get` with `root`, `path`, `transfer`, `offset`, and for going on also `size`, `modified`; `cancel` with `transfer` |
| `kdeconnect.remoteitup.files` | Laptop | `state`, see below. An answer to `list` or `get` repeats `root` and `path`, or `transfer` |

- `roots`: `roots`, a list of `{"id","name"}`. The id is a short name such as `downloads`, never a path.
- `list`: `entries`, a list of `{"name","folder","size","modified"}`, folders first, at most 2000, and `more` (bool) if there were others. `path` is relative to the root, with `/` between the names, empty for the root itself. `modified` is in ms since 1970.
- `file`: `transfer`, `size`, `modified`, `offset`. The payload is the file from `offset` to its end.
- `done`: `transfer`, `sha256` of the whole file, as hex. Sent after the payload. The phone says "done" only if it matches.
- `error`: `reason`: `not-found`, `not-allowed`, `changed` (size or date differ from those asked for: start again at 0), `unreadable`, `busy`.

Hidden names, links that lead out, and everything outside the roots are refused. Reading only.
