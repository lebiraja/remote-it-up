# phonesudo

> Since 2026-12-24 the phone side lives in `kdeconnect-android` (`plugins/approve`) and the laptop side is installed by `package/`. `android/` here is the old standalone app.

Approve `sudo` and unlock the laptop's lock screen with the fingerprint reader on your phone.
The password works at the same time; whichever comes first wins.

    sudo phonesudo pair      pair a phone over adb (cable or mirrored)
    sudo phonesudo status    is it on, and is the phone reachable
    sudo phonesudo test      ask the phone once, changes nothing
    sudo phonesudo enable    use it for sudo and the lock screen
    sudo phonesudo disable   back to password only
    sudo phonesudo unpair    disable and forget the phone

Typing the password takes the popup off the phone. Ctrl-C cancels.
`sudo -n` and `sudo -S` never ring the phone.

## How it works
1. For sudo, `pam_phonesudo.so` shows the password prompt and runs `phonesudo auth` beside it.
   For the lock screen, GDM's PAM file starts `phonesudo unlock` in the background when the password
   box opens; an approval unlocks the session through logind. There is no laptop daemon.
2. It finds the phone: last addresses, the default gateway (phone hotspot), mDNS, or `adb forward` over a cable.
3. It sends the exact command and a one-time nonce, encrypted with a key only the two devices have.
4. The phone approves `sudo` only near the laptop: linked by Bluetooth, on the cable, or the laptop on its hotspot.
5. The phone shows the command in the system fingerprint sheet. A fingerprint unlocks a Keystore key for one signature over that request.
6. The laptop verifies the signature. Anything else leaves the password prompt as it was.

The phone app waits in a blocked `accept()`: no polling, keepalives or held locks.

After a walk-away lock, the desktop service reports the returning phone on `/run/phonesudo-return.sock`.
systemd then starts `phonesudo returned`, which rings the phone in the same way. `disable` turns this off too.

## When something goes wrong
The password works from the first moment in every case below.

| Case | What happens |
|---|---|
| Phone off, out of range or on another network | Plain password prompt. It keeps looking for 25 s and adds "or touch your phone" if the phone appears |
| Same Wi-Fi, but Bluetooth is off or out of range | "phone: turn on its Bluetooth" in the prompt. It keeps asking for 25 s, so switching it on is enough. The lock screen does not need it |
| Lid just opened, Wi-Fi still connecting | The lock screen keeps trying for 40 s |
| Connection drops during a request | Noticed within about 10 s on both sides, then asked again |
| Two sudos at once | The second waits for the first |
| Denied, or too many wrong fingers | Stops asking and says why in the prompt |
| Pairing damaged, helper or module missing | Plain password prompt |
| No terminal (scripts, desktop launchers) | The phone is asked once, then sudo fails as usual |

Log: `journalctl -t phonesudo`

## Security notes
- Anyone whose fingerprint is enrolled on the phone can approve. Enrolling a new one kills the key: pair again.
- The channel key passes through adb while pairing. Knowing it lets someone ring the phone, not approve.
- Read the command before touching. sudo then skips asking for a few minutes in that terminal, as usual.
- A program with adb access to the phone could interfere with what it shows.

## Build
    (cd laptop && cargo test && cargo build --release)
    sudo install -m755 laptop/target/release/phonesudo /usr/local/bin/phonesudo
    gcc -O2 -Wall -fPIC -shared -o pam_phonesudo.so laptop/pam/pam_phonesudo.c -lpam
    sudo install -m755 pam_phonesudo.so /usr/lib/security/
    (cd android && gradle :app:assembleRelease)      # Gradle 9.3.1, JDK 17
    adb install -r android/app/build/outputs/apk/release/app-release.apk

## If sudo ever misbehaves
Type the password as usual. To undo by hand, remove the `phonesudo` line from `/etc/pam.d/sudo`
and delete `/etc/pam.d/gdm-password` (GDM then uses its own file in `/usr/lib/pam.d`);
the original is saved at `/etc/phonesudo/pam-sudo.backup`.

`/etc/pam.d/gdm-password` is a copy of GDM's file plus one line. After a GDM update that changes it,
run `sudo phonesudo enable` again.

Three wrong passwords lock the account for 10 minutes (Arch default, `faillock`).
