# Security

This project can approve `sudo` and unlock a laptop. It is a personal project: no independent security review, and only the newest version on `main` gets fixes.

## Reporting a problem
Please do not open a public issue. Use **Security > Report a vulnerability** on this repo's GitHub page. Say what an attacker needs and what they gain. There is no bounty and no promised reply time.

Problems that are also in unchanged KDE Connect belong to KDE: https://kde.org/info/security/

## What should always hold
- Only a signature from the phone's Keystore, made after a fingerprint, approves or unlocks. Being paired in KDE Connect is not enough, and neither is being near.
- The laptop service relays approvals but cannot make them.
- The password always works, whatever breaks.
- From another network, nothing works before a fingerprint, and `sudo` is never approved.
- The relay can cut the connection. It cannot read, change or approve anything.

A way around any of these is a vulnerability.

## Known limits
- `sudo` is approved only near the laptop, which Bluetooth, the cable or the phone's hotspot has to show. Bluetooth can be extended with radio equipment, so this comes on top of the fingerprint, not instead of it. Unlocking the screen works on any shared network.
- A program that already runs as you can start `sudo` and make the phone ring. Read the command before you touch the reader.
- Pairing trusts adb and your user account at that moment. Pair on a laptop you trust.
- Anyone whose fingerprint is enrolled on the phone can approve.
- Copied notes are ordinary files on the laptop, not encrypted by this project.

## Laptop screen
Before a picture is sent, the phone must be paired on the same Wi-Fi, sign a fresh challenge with a Keystore key that only works while the phone is unlocked, and be allowed on the laptop the first time. The laptop then starts `gnome-remote-desktop` in a private namespace with a one-time password and certificate, behind a TLS 1.3 gate that accepts only that phone's pairing certificate and address. Nothing runs or listens while idle. There is no fingerprint for each session: whoever holds the unlocked phone can see and control the unlocked laptop. Unlocking the laptop and `sudo` still need the fingerprint. "Forget this phone's screen access" in the laptop app takes the permission back. What also remains is a program already running as your user on the laptop.

## Away, from other networks
Optional, and off until you set it up. Phone and laptop meet at a relay in your own Cloudflare account. It lets in two client certificates, whose keys stay on the two devices. Inside runs TLS 1.3 between the pairing certificates, so Cloudflare sees addresses, times and amounts, not contents. Each new call needs a signature from a Keystore key that wants a fingerprint every time. Only a call whose line broke may return without one, for 60 s. A list on both sides decides what may pass, and everything else is refused.

What remains: whoever controls your Cloudflare account can cut or replace the relay, and reach your other sites. Keep two-factor sign-in on. Anyone near the laptop sees its screen while you use it from away. Details: [docs/away/security.md](docs/away/security.md).

More in [phonesudo/README.md](phonesudo/README.md#security-notes).
