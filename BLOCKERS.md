# Blockers

Nothing blocks work right now.

## Needs Lebi
- Install laptop package 0.3.0, log out and in, and check that the notes arrive.
- Merge the Edge Notes pull request for `feat/laptop-copy`, or the next Edge Notes build loses the copying.
- Try the touchpad on the real phone: mouse movement, two-finger scroll and tap. GNOME may ask once to allow remote control.
- Walk away with the phone once and come back, to confirm the lock and the ring.
- Use the phone as a webcam in a real call.
- Use it for a day and compare battery.

## Risks
- The phone app is signed with `~/.android/debug.keystore`, which exists only on the laptop. Back it up: without it the app cannot be updated, only reinstalled.
- `~/.local/bin/mirrored` is an older copy of `mirror/mirrored` and comes first in the terminal. The app uses the packaged one.
