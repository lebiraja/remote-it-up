# Blockers

Nothing blocks work right now.

## Needs Lebi
- Find out whether the campus allows VPNs, remote access and automatic sign-in (since 2026-12-31). Use there and the sign-in helper wait for it.
- Run `tools/away-check` on the campus Wi-Fi (since 2026-12-31).
- Try `sudo` with the phone's Bluetooth on, then off: off must ask for the password (since 2026-12-31). Merged and installed, this part is only tested with stand-ins.
- Say whether the newer GNOME extension may be installed, for the "Away is on" sign (since 2027-01-02).
- Check that the notes arrive and how the mirrored screen looks.
- Try the touchpad on the real phone: mouse movement, two-finger scroll and tap. GNOME may ask once to allow remote control.
- Walk away with the phone once and come back, to confirm the lock and the ring.
- Use the phone as a webcam in a real call.
- Use it for a day and compare battery.
- Use the laptop screen for a while: battery, a phone call during it, locking the laptop during it.

## Risks
- If the relay's Cloudflare account is lost, Away stops and the domain is at risk. Two-factor sign-in belongs on it.
- The phone app is signed with `~/.android/debug.keystore`, which exists only on the laptop. Back it up: without it the app cannot be updated, only reinstalled.
- `~/.local/bin/mirrored` is an older copy of `mirror/mirrored` and comes first in the terminal. The app uses the packaged one.
