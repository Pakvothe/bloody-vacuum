#!/usr/bin/env bash
# emulator.sh: starts this app's Android 10 emulator without a window, on emulator-5590. Without KVM it is slow.
# The first run makes the AVD in .cache/avd. Arguments go to the emulator, e.g. for the scanner:
# -camera-back virtualscene -virtualscene-poster wall=code.png
set -euo pipefail
. "$(dirname "$0")/env.sh"
export ANDROID_AVD_HOME=$ROOT/.cache/avd ANDROID_SDK_ROOT=$SDK
AVD=$ANDROID_AVD_HOME/vac29
if [ ! -f "$AVD.ini" ]; then
  mkdir -p "$AVD.avd"
  printf 'path=%s\ntarget=android-29\n' "$AVD.avd" > "$AVD.ini"
  cat > "$AVD.avd/config.ini" <<INI
AvdId = vac29
PlayStore.enabled = false
abi.type = x86_64
hw.cpu.arch = x86_64
hw.cpu.ncore = 4
hw.ramSize = 2048
hw.lcd.width = 720
hw.lcd.height = 1560
hw.lcd.density = 280
hw.keyboard = yes
hw.gpu.enabled = yes
hw.gpu.mode = swiftshader_indirect
image.sysdir.1 = system-images/android-29/default/x86_64/
tag.id = default
disk.dataPartition.size = 2147483648
INI
fi
ACCEL=(-accel on); if [ ! -w /dev/kvm ]; then ACCEL=(-accel off); export ANDROID_I_WANT_MY_TCG=yes; fi
adb -s emulator-5590 get-state > /dev/null 2>&1 && exit 0
setsid nohup nice "$SDK/emulator/emulator" -avd vac29 -no-window -no-audio -no-boot-anim -no-snapshot "${ACCEL[@]}" \
  -gpu "$([ -w /dev/dri/renderD128 ] && echo host || echo swiftshader_indirect)" -port 5590 "$@" > "$ROOT/.cache/emulator.log" 2>&1 < /dev/null &
echo "$!" > "$ROOT/.cache/emulator.pid"
