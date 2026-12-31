# Security from away

## 1. What must always hold
1. Cloudflare can delay or cut the connection. It can never read, change or approve anything.
2. From away, being paired or having a seat at the relay is never enough. What sees or changes the laptop needs a fingerprint signature from the phone's Keystore. Only state, ping, ring, lock and Off are free.
3. `sudo` is never approved from away.
4. The password always works at the laptop.
5. If a check cannot be made, the answer is no.
6. A lost phone, laptop or Cloudflare account can be shut out from what is left (section 7).

## 2. Two things to fix first

| Weak spot | Where | Fix |
|---|---|---|
| The phone takes **every private address** for "nearby" when asked for an approval. On a campus that includes other buildings. It still needs Lebi's finger and the pairing key, so it is not an open door, but the "near" promise is wrong | `DirectListener.isNearby`, and `approve` sends over every link **[code]** | Stage 1: near needs a proof ([architecture.md](architecture.md)) |
| A campus Wi-Fi profile may not check the network's certificate | System setting, seen in many campus instructions | Section 3 of [network.md](network.md). Can be done before anything else |

## 3. Layers from outside to inside
| Layer | Stops |
|---|---|
| Client certificate, checked by a Cloudflare rule on this subdomain | Everybody without one of the two certificates, before our code runs |
| The relay checks the two fingerprints itself | A wrong or missing rule in the dashboard. Without its two settings the relay lets **nobody** in |
| TLS 1.3 between phone and laptop with the pairing certificates | The relay, Cloudflare, and a stolen certificate for the relay |
| Only ports that the app announced for this link | Docker ports, other services of the laptop |
| Place rules: away is closed at first | A stolen pairing alone |
| Fingerprint signature, bound to this connection | An unlocked phone in the wrong hands |
| The screen's gate and one-time password (as today) | Other programs, a second connection |

The local ports that the carrier hands out can be reached by other programs on the same device. So each works once, for a few seconds, and what runs inside still checks the other side's certificate.

## 4. Rights in situation A
The list is in [features.md](features.md), section 1. What is not listed is refused.

- The permission is a **new Keystore key** that needs a fingerprint for each use. The laptop sends a random number that names the phone, the laptop, this connection and what is asked for. It counts once.
- If the laptop is locked, the signature for unlocking, checked by the root helper as today, opens the connection too. One fingerprint, not two.
- "This connection" is one the laptop numbers itself. It survives a change of path. It ends with Off, 10 minutes without use, 4 hours, a restart of the service, or locking the laptop by hand.
- Sleep, restart, shutdown and unlock are signed one by one.
- It is not the `sudo` key and not today's screen key, which works without a fingerprint **[code]**.
- A new finger added to the phone destroys the key. It must be accepted again **on the laptop**.

## 5. Rights in situation B
Nobody can touch the phone, so the permission is given before leaving, with a finger:
- Switches: files, mirroring, notifications (read, answer), SMS (read, send), calls. All off at first.
- For 1, 7 or 30 days, or until the phone is near again. How it works: "Left behind" in [architecture.md](architecture.md).
- Mirroring shows and controls the whole phone. The switch says so.
- The laptop must be unlocked. Locking it closes the link in this direction, also running streams.
- **The phone enforces the switches**, not the laptop.

## 6. Keys and accounts
| What | Kept where | Who has it |
|---|---|---|
| Cloudflare account, with two-factor sign-in | Lebi | Lebi. It also holds the whole domain |
| Relay key of the phone | Keystore, cannot be read out. Only a signing request leaves the phone | Phone |
| Relay key of the laptop | File that only the carrier's user can read | Laptop |
| Fingerprints of both certificates | Secret settings of the relay | Not secret by nature, but not in the repo |
| Pairing certificates | As today | Both |
| Permission key | Phone's Keystore, cannot be read out | Phone; the laptop has the public half |
| Campus password | systemd credential on the laptop | Sign-in helper only |

The permission key is made while both devices are near and paired, after a fingerprint and an "Allow" on the laptop. No own ciphers.

## 7. If something is lost
| Lost | Danger | Do this |
|---|---|---|
| **Phone, locked** | Small | From any browser: revoke its certificate in the Cloudflare dashboard. Later on the laptop: "Remove phone" |
| **Phone, unlocked** | State is visible. Everything else asks for the finger | Same, soon. Revoking may not cut a connection that is already open, so the relay also has an off switch (`ENABLED`). How fast both act is measured |
| **Laptop, locked** | Without disk encryption, files can be read, also the relay key | Revoke its certificate. Change passwords, also the campus one |
| **Laptop, unlocked** | In B it may reach the phone | "Block this laptop" on the phone, and the same |
| **Cloudflare account** | Someone can cut the connection, replace the relay, or change the domain's other sites. They still lack the pairing keys and the finger | Change the password, end all sessions, deploy the relay again |

## 8. A laptop alone in a room
| Danger | Answer |
|---|---|
| Others see the screen during a session | Private screen if it works, else a clear warning before the first session in a new place |
| Others type during a session | They can. The phone shows it, one tap locks and ends |
| Session breaks while the laptop is unlocked | It locks after 60 s without the phone, if this session had unlocked it |
| Files land there | Never opened by themselves |
| Someone carries it away | Watch list, last network and time. No location tracking |
| Somebody else's phone or adb device is attached | Mirroring checks the device before every start |

## 9. What Cloudflare knows
Both internet addresses, when, how much, the size and rhythm of the messages, and that the two belong together. Not which feature is in use, no device names, no contents. The relay writes no logs of its own.

## 10. Rules for this work
- Every stage that touches sign-in, keys, `phonesudo`, `approve`, `lockdevice` or PAM waits for Lebi's approval before merging.
- Never in the repo: the subdomain, fingerprints, keys, account names, the campus's name, network addresses.
- No Cloudflare password, token or code goes through chat, scripts or logs. Lebi signs in by hand.
