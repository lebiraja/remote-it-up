# Security

This project can approve `sudo` and unlock a laptop. It is a personal project: no independent security review, and only the newest version on `main` gets fixes.

## Reporting a problem
Please do not open a public issue. Use **Security > Report a vulnerability** on this repo's GitHub page. Say what an attacker needs and what they gain. There is no bounty and no promised reply time.

Problems that are also in unchanged KDE Connect belong to KDE: https://kde.org/info/security/

## What should always hold
- Only a signature from the phone's Keystore, made after a fingerprint, approves or unlocks. Being paired in KDE Connect is not enough, and neither is being near.
- The laptop service relays approvals but cannot make them.
- The password always works, whatever breaks.

A way around any of these is a vulnerability.

## Known limits
- A program that already runs as you can start `sudo` and make the phone ring. Read the command before you touch the reader.
- Pairing trusts adb and your user account at that moment. Pair on a laptop you trust.
- Anyone whose fingerprint is enrolled on the phone can approve.
- Copied notes are ordinary files on the laptop, not encrypted by this project.

More in [phonesudo/README.md](phonesudo/README.md#security-notes).
