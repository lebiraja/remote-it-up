# Remote It Up

A public fork of KDE Connect (phone app and laptop service) with fingerprint `sudo`/unlock and its own design.
Read `HANDOVER.md` and the top of `STATUS.md` before changing code. Layout: `README.md`. How it works: `docs/architecture.md`.

## Hard rules
- Short range first, and everything there works without the internet. The only way in from other networks is our relay on a subdomain in Lebi's own Cloudflare account (`docs/away/`). No other relay, server or cloud account.
- What goes through Cloudflare must be sealed by our own encryption first. Cloudflare must never be able to read, change or approve anything.
- Idle cost stays near zero: no polling, no permanent wake locks, no Bluetooth or mDNS scanning loops.
- The password must always keep working for `sudo` and the lock screen, whatever breaks.
- Being paired in KDE Connect must never be enough to approve or unlock. Only a signature from the phone's Keystore is.
- Get Lebi's approval before merging changes to `phonesudo/`, either `plugins/approve`, `lockdevice` or PAM files.
- The repo is public. Issues, PRs, commits and logs are too.
- Never put phone serials, device ids, network addresses, passwords or pairing keys in the repo. The same goes for the relay's subdomain and certificate fingerprints.
- Nothing goes upstream. KDE does not accept merge requests that are mostly AI-written.

## Build and test
Full steps: `docs/build.md`. This project does not use Docker: PAM, BlueZ, GNOME and the phone need the real machine.

    ninja -C kdeconnect-kde/build
    cd kdeconnect-android && JAVA_HOME=/usr/lib/jvm/java-17-openjdk ANDROID_HOME=~/Android/Sdk ./gradlew assembleRelease testDebugUnitTest
    cd phonesudo/laptop && cargo test
    cd package && makepkg -f

Run the laptop tests on an isolated network. Next to a running service two of them abort (upstream's test setup):

    QT_QPA_PLATFORM=offscreen unshare -rn sh -c 'ip link set lo up; ctest --test-dir kdeconnect-kde/build -j1'

## Testing traps
- Do not tap, open or toggle anything on Lebi's phone without asking first. Use an emulator on a private network.
- The service ignores packets from loopback, so a test network needs a dummy interface with its own address.
- Three wrong passwords lock the account for 10 minutes. Keep wrong passwords out of tests.
- Bluetooth tests can switch the phone's Wi-Fi off. Ask first.
- After an update to GDM's PAM file, run `sudo phonesudo enable` again.

## Code
- Palette lives in three places that must match: `ui/compose/KdeTheme.kt`, `res/values*/colors_riu.xml`, `kdeconnect-kde/app/theme/*.colors`. One lime accent, IBM Plex, Lucide line icons as `riu_*.xml`.
- The laptop drawing is in `LinkScene.kt`, `LaptopScreenView.kt` and `LinkScene.qml`. Keep them alike.
- The wire format is in `phonesudo/laptop/src/proto.rs` and `plugins/approve/Channel.kt`. Change both together, and `docs/API.md`.
- Keep edits to upstream files small, so that upstream updates still merge. New code goes in new files.
- Only the English strings are ours. Other languages still have upstream's wording.
- Upstream's own rules for each fork: `kdeconnect-kde/AGENTS.md`.

## Logs
Prepend to `STATUS.md` after meaningful work and to `FIXES.md` after a bug fix. `DECISIONS.md` is append-only. Keep `BLOCKERS.md`, `VERSIONS.md` and `docs/` current.
Commits: conventional, Lebi is the only author, no AI attribution lines.
