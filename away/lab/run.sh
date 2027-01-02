#!/usr/bin/env bash
# SPDX-FileCopyrightText: 2027 Lebi
# SPDX-License-Identifier: GPL-2.0-only OR GPL-3.0-only OR LicenseRef-KDE-Accepted-GPL
#
# The relay and one bad line for each seat, all on 127.0.0.1. Ctrl-C ends all of it.
#   ./run.sh [options of line.mjs, for both lines]     e.g. ./run.sh --delay 40 --rate 3000
#   While it runs, type: stall 50 | cut | ok          with "phone" or "laptop" in front for one line
#   Fixed ports: RELAY_PORT, PHONE_PORT, LAPTOP_PORT
set -euo pipefail

here=$(cd "$(dirname "$0")" && pwd)
if [ ! -d "$here/../relay/node_modules" ]; then
  echo "First run: (cd $here/../relay && npm ci --ignore-scripts)" >&2
  exit 1
fi

tmp=$(mktemp -d)
pids=()
cleanup() {
  trap '' INT TERM HUP
  if ((${#pids[@]})); then kill "${pids[@]}" 2>/dev/null || true; fi
  wait 2>/dev/null || true
  rm -rf "$tmp"
}
trap cleanup EXIT
trap 'exit 130' INT
trap 'exit 143' TERM HUP

# Starts one part and waits for its "listening 127.0.0.1:<port>". Leaves the port in $port.
start() {
  local name=$1 in out address
  shift
  mkfifo "$tmp/$name.in" "$tmp/$name.out"
  exec {in}<>"$tmp/$name.in" {out}<>"$tmp/$name.out"
  node "$@" <&"$in" >&"$out" &
  pids+=($!)
  if ! read -r -t 60 -u "$out" _ address; then
    echo "$name did not start" >&2
    exit 1
  fi
  port=${address##*:}
  declare -g "${name}_in=$in"
}

start relay "$here/relay.mjs" --port "${RELAY_PORT:-0}"
relay=$port
start phone "$here/line.mjs" --name phone --to "127.0.0.1:$relay" --listen "${PHONE_PORT:-0}" "$@"
phone=$port
start laptop "$here/line.mjs" --name laptop --to "127.0.0.1:$relay" --listen "${LAPTOP_PORT:-0}" "$@"
laptop=$port

echo "phone  ws://127.0.0.1:$phone/v1?seat=phone"
echo "laptop ws://127.0.0.1:$laptop/v1?seat=laptop"

while read -r first rest; do
  case $first in
    phone) echo "$rest" >&"$phone_in" ;;
    laptop) echo "$rest" >&"$laptop_in" ;;
    *)
      echo "$first $rest" >&"$phone_in"
      echo "$first $rest" >&"$laptop_in"
      ;;
  esac
done
# No more commands: stay until a part ends or somebody ends this script.
wait -n "${pids[@]}"
