# Laptop screen on the phone

See and control the laptop's display from the phone. Built in both apps, and works on Lebi's phone since 0.7.0.
This page has the design and what the first trial (31 December 2026) showed.

## Design
- The laptop runs `gnome-remote-desktop` (RDP) only during a session. The phone app has FreeRDP inside.
- The server listens on every network and has no setting against that. So it runs in a private network namespace, where only a loopback exists.
- One program, the **gate**, leads into that namespace. It is the only open port, and only during a session.
- The gate wants TLS 1.3 and the paired phone's own certificate. It takes one connection, waits 20 s, and closes after 3 failures.
- Every session also needs a signature from the phone's Keystore, by a key that only works while the phone is unlocked. It asks for no fingerprint. Each session gets its own password and server certificate.
- If the private network cannot be set up, the session does not start. There is no open-port fallback.
- Being paired is not enough, and nothing listens while idle.

## What the trial showed
Run between a headless GNOME 51 and an Android 16 emulator, both cut off from the real network.

| Question | Result |
|---|---|
| Picture | Right colours and shape, 1920x1200, H.264 |
| Touch | Real touch events, on the exact pixel at five of five points |
| Touch to changed picture | 31 to 39 ms, first one 75 ms; Wi-Fi not included |
| Moving picture | 42 to 45 per second, with the emulator decoding in software |
| Load on the laptop | About 7% of one core while moving, 0% while still |
| Size in the phone app | 4.5 MB compressed, 11 MB unpacked (arm64) |
| Server's port from outside | Not visible, neither on the laptop nor in the test network |

Refused by the gate: no certificate, another device's certificate, plain RDP, TLS 1.2, a second connection, a late one, and the right phone after 3 failures.
Refused later on: a wrong server certificate (by the phone) and a wrong password (by the server).
A killed server ended the session on both sides within a second.

## Needed by the build
- **Graphics card.** At its stock settings the server opens the NVIDIA card. It stays on Intel, with Intel's encoder, when it gets all of these:
  `CUDA_VISIBLE_DEVICES=` (empty), `__EGL_VENDOR_LIBRARY_FILENAMES` with Mesa's file, `VK_DRIVER_FILES` with Intel's file, `LIBVA_DRIVER_NAME=iHD`.
- **`WAYLAND_DISPLAY` must be set** for the server. Without it, it picks the first card it finds and encodes on the processor.
- **Settings.** `GSETTINGS_BACKEND=keyfile` and an own `XDG_CONFIG_HOME` keep it away from the user's GNOME settings.
- **Clipboard off.** The server mounts a FUSE folder for it, which fails in the namespace and ends the server.
- **FreeRDP 3.33.1** builds with NDK 28.2 and only OpenSSL, cJSON, uriparser and MediaCodec.
- **A crash in FreeRDP on x86.** `sse41_YUV420ToRGB_BGRX` loads 16 bytes of U and V where 8 belong to it, and runs past the last row.
  Loading them with `_mm_loadl_epi64` fixed it: two crashes in two tries before, none in 12 window changes after. The ARM code loads 8. So this matters for the emulator only.
- FreeRDP reaches the gate through a unix socket: a host name that starts with `/` is taken as a path.

## Not tried or built yet
- Battery, and the delay from finger to picture over Wi-Fi. On the real phone's hotspot it showed about 51 pictures a second. Other phones are said to show black or garbled pictures.
- Locking during a session on a real desktop. GNOME's code and the plugin both end remote sessions then; the headless test session has no lock screen.
- Emoji cannot be typed.
- Sound, picture quality choice, and a second monitor are not built yet.
