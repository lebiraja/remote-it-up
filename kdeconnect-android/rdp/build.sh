#!/usr/bin/env bash
# SPDX-FileCopyrightText: 2026 Lebi
# SPDX-License-Identifier: GPL-3.0-only
#
# Builds libriurdp.so, the remote desktop client inside the phone app, from pinned sources.
#   ./build.sh                 for phones (arm64-v8a)
#   ./build.sh x86_64          for the emulator
#   ONLY_LINK=1 ./build.sh     after a change in riu_rdp.c, uses what the last run left in work/
# The result goes to out/<abi>/, where the app's build picks it up. Without it the app still builds,
# only without "Laptop screen".
set -euo pipefail
cd "$(dirname "$0")"

FREERDP=3.33.1
FREERDP_SHA=0248c0d70cba3c2d2e1203eefff39c1bda369518d4cd1006c074461a9b9f7c49
OPENSSL=openssl-4.0.1
OPENSSL_SHA=2db3f3a0d6ea4b59e1f094ace2c8cd536dffb87cdc39084c5afa1e6f7f37dd09
URIPARSER=1.0.2
URIPARSER_SHA=7b2496f9622b4b201186a3d159d278605f1fb7262402a10cc1c0824889798b00
API=31

ndk=${ANDROID_NDK_HOME:-$(ls -d "${ANDROID_HOME:-$HOME/Android/Sdk}"/ndk/28.* | sort -V | tail -1)}
bin=$ndk/toolchains/llvm/prebuilt/linux-x86_64/bin
work=${RDP_WORK:-$PWD/work}
jobs=${JOBS:-$(($(nproc) / 2 + 1))}
mkdir -p "$work/src"

fetch() { # url sha256 folder
    local file=$work/src/${1##*/}
    if [ ! -f "$file" ] || ! echo "$2  $file" | sha256sum -c --quiet 2>/dev/null; then
        curl -fL --retry 3 -o "$file" "$1"
        echo "$2  $file" | sha256sum -c --quiet
    fi
    rm -rf "${work:?}/src/$3" && mkdir -p "$work/src/$3"
    tar -xf "$file" -C "$work/src/$3" --strip-components=1
}
if [ -z "${ONLY_LINK:-}" ]; then
fetch "https://pub.freerdp.com/releases/freerdp-$FREERDP.tar.xz" $FREERDP_SHA freerdp
fetch "https://github.com/openssl/openssl/releases/download/$OPENSSL/$OPENSSL.tar.gz" $OPENSSL_SHA openssl
fetch "https://github.com/uriparser/uriparser/releases/download/uriparser-$URIPARSER/uriparser-$URIPARSER.tar.xz" $URIPARSER_SHA uriparser
patch -d "$work/src/freerdp" -p1 <freerdp-sse-overread.patch
fi

for abi in "${@:-arm64-v8a}"; do
    case $abi in
    arm64-v8a) target=aarch64 ssl=android-arm64 ;;
    x86_64) target=x86_64 ssl=android-x86_64 ;;
    *) echo "unknown abi $abi" >&2 && exit 1 ;;
    esac
    build=$work/$abi prefix=$work/$abi/prefix
    if [ -z "${ONLY_LINK:-}" ]; then
    rm -rf "$build" && mkdir -p "$build/openssl" "$prefix"

    # Smaller than usual: only what TLS and the login need
    (cd "$build/openssl" && export PATH=$bin:$PATH ANDROID_NDK_ROOT=$ndk &&
        perl "$work/src/openssl/Configure" $ssl -D__ANDROID_API__=$API --prefix="$prefix" --libdir=lib \
            no-shared no-tests no-apps no-docs no-engine no-module no-comp no-cms no-ts no-ocsp no-srp no-psk no-dtls \
            no-quic no-ct no-idea no-seed no-camellia no-aria no-bf no-cast no-sm2 no-sm3 no-sm4 no-gost no-ssl3 no-weak-ssl-ciphers \
            -Os -ffunction-sections -fdata-sections -fvisibility=hidden >/dev/null &&
        make -j"$jobs" build_libs >/dev/null && make install_dev >/dev/null)

    common=(-G Ninja -DCMAKE_TOOLCHAIN_FILE="$ndk/build/cmake/android.toolchain.cmake" -DANDROID_ABI="$abi" -DANDROID_PLATFORM=android-$API
        -DCMAKE_BUILD_TYPE=Release -DBUILD_SHARED_LIBS=OFF -DCMAKE_INSTALL_PREFIX="$prefix" -DCMAKE_INSTALL_LIBDIR=lib
        -DCMAKE_FIND_ROOT_PATH="$prefix" -DCMAKE_PREFIX_PATH="$prefix" -DCMAKE_POSITION_INDEPENDENT_CODE=ON
        "-DCMAKE_C_FLAGS=-ffunction-sections -fdata-sections" -Wno-author)
    cmake -S "$work/src/uriparser" -B "$build/uriparser" "${common[@]}" \
        -DURIPARSER_BUILD_DOCS=OFF -DURIPARSER_BUILD_TESTS=OFF -DURIPARSER_BUILD_TOOLS=OFF >/dev/null
    ninja -C "$build/uriparser" -j"$jobs" install >/dev/null

    off=()
    for channel in AINPUT AUDIN CLIPRDR DISP DRIVE ECHO ENCOMSP GEOMETRY LOCATION PARALLEL PRINTER RAIL RDP2TCP RDPDR RDPECAM \
        RDPEMSC RDPEWA RDPSND REMDESK SERIAL SMARTCARD SSHAGENT TELEMETRY TSMF URBDRC VIDEO GFXREDIR; do
        off+=("-DCHANNEL_$channel=OFF" "-DCHANNEL_${channel}_CLIENT=OFF")
    done
    # Both FreeRDP and riu_rdp.c have a JNI_OnLoad, so FreeRDP's gets another name
    cmake -S "$work/src/freerdp" -B "$build/freerdp" "${common[@]}" "${off[@]}" \
        "-DCMAKE_C_FLAGS=-ffunction-sections -fdata-sections -DJNI_OnLoad=winpr_JNI_OnLoad -DJNI_OnUnload=winpr_JNI_OnUnload" \
        -DCHANNEL_DRDYNVC=ON -DCHANNEL_RDPGFX=ON -DCHANNEL_RDPEI=ON -DOPENSSL_ROOT_DIR="$prefix" -DOPENSSL_USE_STATIC_LIBS=ON \
        -DWITH_CLIENT=OFF -DWITH_CLIENT_COMMON=ON -DWITH_CLIENT_SDL=OFF -DWITH_SERVER=OFF -DWITH_SAMPLE=OFF -DWITH_MANPAGES=OFF -DBUILD_TESTING=OFF \
        -DWITH_JSON_DISABLED=ON -DWITH_AAD=OFF -DWITH_MEDIACODEC=ON -DWITH_FFMPEG=OFF -DWITH_SWSCALE=OFF -DWITH_OPENH264=OFF -DWITH_OPUS=OFF \
        -DWITH_INTERNAL_RC4=ON -DWITH_INTERNAL_MD4=ON -DWITH_INTERNAL_MD5=ON -DWITH_KRB5=OFF -DWITH_PCSC=OFF -DWITH_CUPS=OFF -DWITH_FUSE=OFF \
        -DWINPR_UTILS_IMAGE_PNG=OFF -DWINPR_UTILS_IMAGE_WEBP=OFF -DWINPR_UTILS_IMAGE_JPEG=OFF \
        -DWITH_VERBOSE_WINPR_ASSERT=OFF -DWITHOUT_FREERDP_3x_DEPRECATED=ON -DWITHOUT_WINPR_3x_DEPRECATED=ON >"$build/freerdp.log" 2>&1 ||
        { tail -40 "$build/freerdp.log" >&2 && exit 1; }
    ninja -C "$build/freerdp" -j"$jobs" install >>"$build/freerdp.log" 2>&1 || { tail -40 "$build/freerdp.log" >&2 && exit 1; }

    fi

    mkdir -p "out/$abi"
    "$bin/$target-linux-android$API-clang" -O2 -g0 -Wall -Wextra -Werror -std=c11 -D_GNU_SOURCE -fPIC -fvisibility=hidden -shared riu_rdp.c \
        -I"$prefix/include" -I"$prefix/include/freerdp3" -I"$prefix/include/winpr3" \
        -Wl,--version-script=exports.map -Wl,--gc-sections -Wl,--exclude-libs,ALL -Wl,-z,max-page-size=16384 -Wl,-s \
        -L"$prefix/lib" -Wl,--start-group -lfreerdp-client3 -lfreerdp3 -lwinpr3 -lssl -lcrypto -luriparser -Wl,--end-group \
        -llog -landroid -lmediandk -lm -ldl -lz -o "out/$abi/libriurdp.so"
    ls -l "out/$abi/libriurdp.so"
done
