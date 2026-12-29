#!/usr/bin/env bash
# shot.sh OUT.png: what the emulator (emulator-5590, or BLOODY_DEVICE) shows now.
set -euo pipefail
. "$(dirname "$0")/env.sh"; S=${BLOODY_DEVICE:-emulator-5590}
# Never a real device: the captures are public.
[ "$(adb -s "$S" shell getprop ro.kernel.qemu < /dev/null | tr -d '\r')" = 1 ] || { echo "$S is not an emulator" >&2; exit 1; }
mkdir -p "$(dirname "$1")"
adb -s "$S" exec-out screencap -p > "$1"
