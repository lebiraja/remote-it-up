# Blockers

Nothing blocks work right now.

## Needs Lebi
- Find out whether the campus allows VPNs, remote access and automatic sign-in (since 2026-12-31). Use there and the sign-in helper wait for it.
- Run `tools/away-check` on the campus Wi-Fi (since 2026-12-31).
- Try PR #36 (`sudo` only near) on the real phone and approve it (since 2026-12-31).
- Review and approve Away (since 2027-01-02). It touches keys and sign-in, so it is not merged.
- Press "Set up" in Away on the phone and "Allow" on the laptop (since 2027-01-02). Then the phone's certificate can be signed.
- Check that the notes arrive and how the mirrored screen looks.
- Try the touchpad on the real phone: mouse movement, two-finger scroll and tap. GNOME may ask once to allow remote control.
- Walk away with the phone once and come back, to confirm the lock and the ring.
- Use the phone as a webcam in a real call.
- Use it for a day and compare battery.
- Use the laptop screen for a while: battery, a phone call during it, locking the laptop during it.

## Risks
- The phone app is signed with `~/.android/debug.keystore`, which exists only on the laptop. Back it up: without it the app cannot be updated, only reinstalled.
- `~/.local/bin/mirrored` is an older copy of `mirror/mirrored` and comes first in the terminal. The app uses the packaged one.
