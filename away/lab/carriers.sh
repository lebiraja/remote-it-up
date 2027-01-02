#!/usr/bin/env bash
# SPDX-FileCopyrightText: 2027 Lebi
# SPDX-License-Identifier: GPL-2.0-only OR GPL-3.0-only OR LicenseRef-KDE-Accepted-GPL
#
# Both real carriers through the real relay code, on this laptop only. Options go to run.sh, such as
# --delay 40. Own folders everywhere: the real settings and keys are not touched.
set -euo pipefail
here=$(cd "$(dirname "$0")" && pwd)
root=$(cd "$here/../.." && pwd)
work=$(mktemp -d)
cleanup() {
    trap - EXIT
    kill $(jobs -p) 2>/dev/null || true
    wait 2>/dev/null || true
    rm -rf "$work"
}
trap cleanup EXIT
trap 'exit 130' INT TERM

make_id() { # name, curve
    openssl genpkey -algorithm EC -pkeyopt "ec_paramgen_curve:$2" -out "$work/$1.key" 2>/dev/null
    openssl req -new -x509 -key "$work/$1.key" -subj "/CN=$1" -days 2 -out "$work/$1.pem" -sha512
}
make_id phone P-384
make_id laptop P-256
make_id stranger P-256

mkfifo "$work/commands"
PHONE_PORT=0 LAPTOP_PORT=0 "$here/run.sh" "$@" < "$work/commands" > "$work/run.log" 2>&1 &
exec 8> "$work/commands" # run.sh reads commands from it and ends with it
for _ in $(seq 100); do [ "$(grep -o 'ws://[^ ]*' "$work/run.log" | sort -u | wc -l)" -ge 2 ] && break; sleep 0.1; done
phone_url=$(grep -o 'ws://[^ ]*seat=phone' "$work/run.log" | head -1)
laptop_url=$(grep -o 'ws://[^ ]*seat=laptop' "$work/run.log" | head -1)
[ -n "$phone_url" ] && [ -n "$laptop_url" ] || { cat "$work/run.log"; exit 1; }

export XDG_CONFIG_HOME="$work/config" XDG_RUNTIME_DIR="$work/run"
mkdir -p "$XDG_CONFIG_HOME/kdeconnect" "$XDG_RUNTIME_DIR/remote-it-up" && install -d -m 700 "$XDG_CONFIG_HOME/remote-it-up/away"
cp "$work/laptop.pem" "$XDG_CONFIG_HOME/kdeconnect/certificate.pem"
cp "$work/laptop.key" "$XDG_CONFIG_HOME/kdeconnect/privateKey.pem"
away="$XDG_CONFIG_HOME/remote-it-up/away"
cp "$work/phone.pem" "$away/pairing.pem"
echo laptop > "$away/own-id"
echo "{\"host\":\"$laptop_url\",\"device\":\"phone\"}" > "$away/config.json"
node "$here/carriers.mjs" "$XDG_RUNTIME_DIR/remote-it-up/away.sock" &
"$root/away/carrier/target/debug/remote-it-up-away" run &
unset XDG_CONFIG_HOME XDG_RUNTIME_DIR

cd "$root/kdeconnect-android"
RIU_LAB="$work" RIU_LAB_URL="$phone_url" JAVA_HOME=${RIU_JAVA_HOME:-/usr/lib/jvm/java-17-openjdk} ANDROID_HOME=${ANDROID_HOME:-$HOME/Android/Sdk} \
    nice ./gradlew --offline -q testDebugUnitTest --rerun --tests '*CarrierLabTest'
python3 - build/test-results/testDebugUnitTest/TEST-org.kde.kdeconnect.away.CarrierLabTest.xml <<'P'
import sys, xml.etree.ElementTree as E
t = E.parse(sys.argv[1]).getroot()
print({k: t.get(k) for k in ('tests', 'failures', 'errors', 'skipped', 'time')})
sys.exit(t.get('skipped') != '0')
P
