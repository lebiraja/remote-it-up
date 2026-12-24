# Build and install

There is no Docker setup. PAM, Bluetooth, GNOME and the phone only exist on the real machine.

## Laptop
Needs the packages in `package/PKGBUILD`, plus `cmake ninja extra-cmake-modules plasma-wayland-protocols rust gcc`.

    cmake -S kdeconnect-kde -B kdeconnect-kde/build -G Ninja -DCMAKE_BUILD_TYPE=RelWithDebInfo \
          -DCMAKE_INSTALL_PREFIX=/usr -DBLUETOOTH_ENABLED=ON
    ninja -C kdeconnect-kde/build
    (cd phonesudo/laptop && cargo build --release &&
      gcc -O2 -Wall -fPIC -shared -o target/pam_phonesudo.so pam/pam_phonesudo.c -lpam)
    (cd package && makepkg -f)
    sudo pacman -U package/remote-it-up-*.pkg.tar.zst

`makepkg` only packs what is already built. The service starts at the next login.

The firewall needs ports 1714 to 1764, TCP and UDP, open to private networks.

## Desktop panel
    cp -r gnome/remote-it-up@lebi ~/.local/share/gnome-shell/extensions/
    gnome-extensions enable remote-it-up@lebi

Log out and in to load a new or changed version. Test: `gjs -m gnome/test.js`.

## Phone
Needs JDK 17 and the Android SDK.

    cd kdeconnect-android
    JAVA_HOME=/usr/lib/jvm/java-17-openjdk ANDROID_HOME=~/Android/Sdk ./gradlew assembleRelease
    adb install -r build/outputs/apk/release/kdeconnect-android-release.apk

Release builds are signed with `~/.android/debug.keystore`. A build signed with another key cannot update the installed app: it has to be uninstalled first, and paired again.

## First pairing
1. Pair phone and laptop in the app, on the same Wi-Fi.
2. Connect the phone by cable and run `sudo phonesudo pair`.
3. `sudo phonesudo test`, then `sudo phonesudo enable`.

## Tests
| Part | Command | Count on 2026-12-24 |
|---|---|---|
| Phone | `./gradlew testDebugUnitTest` in `kdeconnect-android` | 152 |
| Laptop | `QT_QPA_PLATFORM=offscreen unshare -rn sh -c 'ip link set lo up; ctest --test-dir kdeconnect-kde/build -j1'` | 13 |
| Helper | `cargo test` in `phonesudo/laptop` | 7 |

`lanipv6test` and `lanratelimittest` abort outside the isolated network when a running service is visible through Avahi. The tests skip a D-Bus type registration that the real service does in `core/daemon.cpp`.

## Taking changes from upstream
The forks are plain folders here, imported at these commits:

| Folder | Upstream | Commit |
|---|---|---|
| `kdeconnect-kde` | https://github.com/KDE/kdeconnect-kde.git | `e7e4ec99b7edb28c1b4d44433ea224c7524829df` |
| `kdeconnect-android` | https://invent.kde.org/network/kdeconnect-android.git | `f59aade12483fdf9b21956e371fee9d1d535b3a9` |

On Lebi's laptop their old git folders are in `.upstream/`. Elsewhere, clone upstream there with `git clone --bare`. To update one:

    git --git-dir=.upstream/kdeconnect-kde.git fetch origin
    git --git-dir=.upstream/kdeconnect-kde.git diff --binary <old commit> <new commit> \
      | git apply --3way --directory=kdeconnect-kde

Then update the table. All our changes to a fork: `git diff <import commit> HEAD -- kdeconnect-kde`.
