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

`why` is one of `user`, `lockout`, `nokey`, `timeout`, `closed`.
`sig` is ECDSA P-256 with SHA-256 over `"phonesudo-approve-v1\0"` + the exact request bytes.

## Local socket
`$XDG_RUNTIME_DIR/remote-it-up/<device id>`. Exists while the phone is connected. Accepts root only.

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

Log: `journalctl -t phonesudo`
