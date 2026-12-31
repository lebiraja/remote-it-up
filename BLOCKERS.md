# Blockers

Nothing blocks work right now, except the approval and the real-phone trial of the laptop screen below.

## Needs Lebi
- Check that the notes arrive and how the mirrored screen looks.
- Try the touchpad on the real phone: mouse movement, two-finger scroll and tap. GNOME may ask once to allow remote control.
- Walk away with the phone once and come back, to confirm the lock and the ring.
- Use the phone as a webcam in a real call.
- Use it for a day and compare battery.
- Approve the sign-in of the laptop screen, so that it can be merged (since 2026-12-31).
- Say yes to trying the laptop screen on the real phone (since 2026-12-31). Its video chip decides whether FreeRDP stays.

## Risks
- The phone app is signed with `~/.android/debug.keystore`, which exists only on the laptop. Back it up: without it the app cannot be updated, only reinstalled.
- `~/.local/bin/mirrored` is an older copy of `mirror/mirrored` and comes first in the terminal. The app uses the packaged one.
