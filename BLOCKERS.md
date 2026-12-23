# Blockers

Nothing blocks work right now.

## Needs Lebi
- Try the touchpad on the real phone: mouse movement, two-finger scroll and tap. GNOME may ask once to allow remote control.
- Walk away with the phone once, to confirm the screen locks.
- Use it for a day and compare battery.

## Risks
- The phone app is signed with `~/.android/debug.keystore`, which exists only on the laptop. Back it up: without it the app cannot be updated, only reinstalled.
- `mirrored` lives in `~/.local/bin`, outside this repo, and is newer than the copy in the scrcpy repo.
