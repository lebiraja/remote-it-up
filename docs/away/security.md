# Security from away

## 1. What must always hold
1. Cloudflare can delay or cut the connection. It can never read, change or approve anything.
2. From away, being paired or being in the Mesh is never enough. What sees or changes the laptop needs a fingerprint signature from the phone's Keystore. Only state, ping, ring, lock and Off are free.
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
| Lebi's Cloudflare account: only one e-mail address may add devices | Strangers in the Mesh |
| Cloudflare rules: phone to laptop and laptop to phone on our ports, everything else blocked | Other devices, other services |
| Laptop firewall on the Mesh interface: only the phone's address, only our ports | The same, if the Cloudflare account is taken over. Also Docker ports |
| Pairing certificate and TLS (as today) | Cloudflare itself, and a stolen Mesh membership |
| Place rules: away is closed at first | A stolen pairing alone |
| Fingerprint signature, bound to this connection | An unlocked phone in the wrong hands |
| The screen's gate and one-time password (as today) | Other programs, a second connection |

**Checked per feature before it is switched on over the Mesh:** is every byte inside our own encryption? The links, file transfers, approvals and the laptop's screen are. The very first hello is not: it shows the device name and id. adb on port 5555 is not at all.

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
| Cloudflare account, with two-factor sign-in | Lebi | Lebi |
| Mailbox that receives Cloudflare's codes | Lebi | **Whoever has it can add devices.** Two-factor sign-in there too |
| Mesh membership of each device | Cloudflare's client | That device |
| Pairing certificates | As today | Both |
| Permission key | Phone's Keystore, cannot be read out | Phone; the laptop has the public half |
| Campus password | systemd credential on the laptop | Sign-in helper only |

The permission key is made while both devices are near and paired, after a fingerprint and an "Allow" on the laptop. No own ciphers.

## 7. If something is lost
| Lost | Danger | Do this |
|---|---|---|
| **Phone, locked** | Small | From any browser: remove it from the Cloudflare account. Later on the laptop: "Remove phone" |
| **Phone, unlocked** | State is visible. Everything else asks for the finger | Same, soon. How fast Cloudflare acts is not documented and gets measured. An open permission ends after 4 hours at most |
| **Laptop, locked** | Without disk encryption, files can be read | Remove it from the account. Change passwords, also the campus one |
| **Laptop, unlocked** | In B it may reach the phone | "Block this laptop" on the phone, and the same |
| **Cloudflare account or mailbox** | Someone can add a device or cut the connection. They still lack the pairing and the finger | Change the password, remove unknown devices |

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
Both internet addresses, both device names, the account's e-mail address, when, how much and on which ports. On the free plan it keeps network logs for 24 hours, and they can be switched off **[doc]**. Opening encrypted traffic ("TLS decryption") stays off. With the normal mode it also sees which names both devices look up.

## 10. Rules for this work
- Every stage that touches sign-in, keys, `phonesudo`, `approve`, `lockdevice` or PAM waits for Lebi's approval before merging.
- Never in the repo: Mesh addresses, team name, keys, account names, the campus's name, network addresses.
- No Cloudflare password, token or code goes through chat, scripts or logs. Lebi signs in by hand.
