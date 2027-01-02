# Interfaces

No HTTP API. These are the interfaces this fork adds. For the rest see upstream's packet types in each plugin.

## Packet `kdeconnect.remoteitup.approve`
Carries an approval stream between the root helper and the phone. Both directions, over all links at once.

| Field | Type | Meaning |
|---|---|---|
| `session` | string | UUID, made by the laptop |
| `number` | int | Counts from 0 per direction. Any other number than the next one is ignored |
| `data` | string | Base64 bytes of the stream. Empty in the first packet, which only opens the session |
| `close` | bool | Last packet of the session |

Limits: 8 sessions on each side, 4 requests served at once on the phone.

## Packets `kdeconnect.remoteitup.power.request` and `kdeconnect.remoteitup.power`
Phone to laptop: `action` is `lock`, `sleep`, `restart` or `shutdown`. Anything else is ignored. There is no unlock.
Laptop to phone: the same `action`, and `done` (bool), false if logind refused.

## Packets `kdeconnect.remoteitup.notes.request` and `kdeconnect.remoteitup.notes`
Notes of Edge Notes, read only. A note's `key` is `<id>-<createdAt>`: ids start again after a reinstall.

Laptop to phone, one at a time, by `want`:
- `list` with `held`, the keys the laptop has
- `note` with `key`
- `audio` with `key`, asked for over Wi-Fi only

Phone to laptop, by `kind`:
- `list` with `ok` true, `notes` (`key`, `status`, `revision`, `audioBytes`) and `withdrawn`, the held keys that are now in the diary or were deleted from there. With `ok` false, `why` is `missing`, `denied` or `failed`.
- `note` with `key`, `revision`, `title`, `createdAt`, `durationMs`, `status`, `summary` (left out if there is none) and `segments` (`start`, `end`, `speaker`, `language`, `text`)
- `audio` with `key` and the WAV as payload
- `gone` with `key`: it no longer exists or cannot be read
- `changed`: ask for the list again

`status` is `working`, `done`, `no_summary`, `no_text` or `failed`. A new `revision` means the copy is out of date. Only a `done` note is copied; `note` and `audio` answer `gone` for any other.

## Packets `kdeconnect.remoteitup.screen.request` and `kdeconnect.remoteitup.screen`
Phone to laptop (`kdeconnect.remoteitup.screen.request`), by `action`:

| `action` | Fields | Meaning |
|---|---|---|
| `start` | `key` | Ask to start a session. `key` is the base64 SubjectPublicKeyInfo EC P-256 public key |
| `sign` | `signature` | Base64 ECDSA P-256 SHA-256 signature of the challenge |
| `reconnect` | `session` | Ask to reopen the gate for an active session id after a dropped link |
| `stop` | | End the session or pending request |
| `unlock` | | Ring the phone via `/run/phonesudo-return.sock` to unlock a locked laptop |

Laptop to phone (`kdeconnect.remoteitup.screen`), by `state`:

| `state` | Fields | Meaning |
|---|---|---|
| `challenge` | `challenge` | Base64 32 random bytes, valid for 30 s |
| `question` | | Laptop is asking "Allow" or "Do not allow" in a notification (60 s) |
| `open` | `session`, `port`, `user`, `password`, `fingerprint` | Gate is open on `port` (1730 to 1738); `fingerprint` is the SHA-256 hex of the server's one-time certificate |
| `unlocked` | | Laptop was unlocked within 60 s of `unlock` |
| `ended` | `reason` | Session ended or could not start |

`reason` in `ended`:

| `reason` | Meaning |
|---|---|
| `not-gnome` | Desktop is not GNOME |
| `missing` | `gnome-remote-desktop-daemon` was not found |
| `locked` | Laptop session is locked |
| `busy` | Another screen session is already active |
| `gnome-sharing` | GNOME's own remote desktop is running |
| `mirroring` | Phone screen mirroring is active |
| `no-wifi` | No local IP address faces the phone |
| `declined` | User declined the key or the 60 s question timed out |
| `bad-signature` | Invalid key, expired challenge, or failed signature check |
| `port` | No free port in 1730 to 1738 |
| `server-failed` | Helper or `gnome-remote-desktop-daemon` failed to start or ended |
| `sleep` | Laptop is going to sleep |
| `stopped` | Stopped by user, phone, or plugin teardown |
| `lost` | Connection or link did not return within 20 s, gate closed, or unknown session |

Signed message: `"remote-it-up screen v1\n"` + 32-byte challenge + SHA-256 of the laptop's certificate (DER) + SHA-256 of the phone's certificate (DER), signed with SHA256withECDSA.

## Edge Notes provider `app.edgenotes.notes`
Where the phone app reads the notes. It needs `app.edgenotes.permission.READ_NOTES`, which Android gives only to apps signed with Edge Notes' key or ours: Edge Notes lists the SHA-256 of our certificate. `notes`, `notes/<key>` and `notes/<key>/audio` have the fields above; `call("withdrawn")` takes and returns `keys`. The diary does not exist there.

## Notes on the laptop
`~/Documents/Edge Notes/<date time title>/` holds `note.md`, `note.json` and `audio.wav`. The app and the widget read the index, `~/.local/share/remote-it-up/notes.json`: `state` (`idle`, `copying`, `missing`, `denied`, `failed`), `waiting` and `notes`. `kdeconnect-app --notes <key|todo|all>` opens them.

Each note in the index has `todos`, a list of `id` and `text`, taken from the list under "Action items" or "To do" in its summary. An `id` is the note's key, a slash and the first 16 hex digits of the text's SHA-256. `todos-done.json` beside the index holds `{"done": [ids]}`. The app and the widget both write it; the phone does not know about it.

## D-Bus `org.kde.kdeconnect.device.mirror`
At `/modules/kdeconnect/devices/<id>/mirror`. `toggle(mode)` with `screen`, `back` or `front`; `turnCamera()` turns the picture of the running webcam a quarter clockwise and remembers it for that camera; `flipCamera()` mirrors it, left to right, or back; property `flipped` lists the mirrored cameras; `openCamera()` opens the live camera window, `remote-it-up-camera --device <id>`; property `active` lists what is on. It runs `/usr/bin/mirrored` (`REMOTEITUP_MIRRORED` overrides the path for tests).

## D-Bus `org.kde.kdeconnect.device.laptopscreen`
At `/modules/kdeconnect/devices/<id>/laptopscreen`. Properties `active` (bool, whether this device has a session) and `allowed` (bool, whether a key is stored in the pairing record). Methods `stop()` and `forget()` (removes the stored key and stops any active session). Signal `activeChanged()`.

## Approval stream
Same bytes over TCP 47123 and over the packet above. Source of truth: `phonesudo/laptop/src/proto.rs`.

    phone -> laptop   16 random bytes, new for every connection
    then frames       u32 big-endian length | 12 byte IV | AES-256-GCM(JSON)
    AAD               "phonesudo/1/" + 'L' or 'P' + u32 frame index + the 16 bytes

| Laptop sends `t` | Phone answers |
|---|---|
| `ping` | `pong` |
| `pair` | `pub`: `pub` public key, `name` phone name |
| `auth`: request with `host`, `cmd`, `service` and a nonce | `shown` once visible, then `approve` with `sig`, or `deny` with `why` |

`why` is one of `user`, `lockout`, `nokey`, `noui`, `timeout`, `closed`, `cancelled`, `busy` or `far`. After `busy` and `far` the laptop asks again. `far`: only `service` `unlock` is answered without a sign that the laptop is beside the phone.
`sig` is ECDSA P-256 with SHA-256 over `"phonesudo-approve-v1\0"` + the exact request bytes.

## Local socket
`$XDG_RUNTIME_DIR/remote-it-up/<device id>`. Exists while the phone is connected. Accepts root only.

## Return socket
`/run/phonesudo-return.sock`, held by systemd. A connection from the paired user starts `phonesudo returned`, which rings the phone if the desktop is locked and fingerprint unlock is on. No data is read from it. Connecting proves nothing and cannot unlock.

## Pairing link
`phonesudo://pair?k=<32 byte key, base64url>&h=<laptop name>` opened over adb by `sudo phonesudo pair`. Nothing changes until Pair is tapped on the phone.

## Command line
| Command | Does |
|---|---|
| `sudo phonesudo pair` | Pair a phone over adb |
| `sudo phonesudo status` | Is it on, is the phone reachable |
| `sudo phonesudo test` | Ask once, change nothing |
| `sudo phonesudo enable` / `disable` | Add or remove the PAM lines |
| `sudo phonesudo unpair` | Disable and forget the phone |
| `phonesudo auth`, `phonesudo unlock` | Called by PAM, not by people |
| `phonesudo returned` | Called by systemd, not by people |

Log: `journalctl -t phonesudo`
