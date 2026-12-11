#!/usr/bin/env bash
set -euo pipefail
export ANDROID_USER_HOME="$RUNNER_TEMP/r7a-android"
export ANDROID_EMULATOR_HOME="$ANDROID_USER_HOME"
export ANDROID_AVD_HOME="$ANDROID_USER_HOME/avd"
mkdir -p "$ANDROID_AVD_HOME"
sudo setfacl -m "u:$(id -un):rw" /dev/kvm
"$ANDROID_HOME/cmdline-tools/latest/bin/sdkmanager" --install emulator "$R7A_IMAGE"
"$ANDROID_HOME/cmdline-tools/latest/bin/avdmanager" create avd -n r7a -k "$R7A_IMAGE" -d pixel_6 -p "$ANDROID_AVD_HOME/r7a.avd" --force <<< no
test -s "$ANDROID_AVD_HOME/r7a.ini"
"$ANDROID_HOME/emulator/emulator" -list-avds | grep -Fx r7a
"$ANDROID_HOME/emulator/emulator" -avd r7a -no-window -no-audio -no-boot-anim -no-snapshot -gpu swiftshader -accel on > evidence/emulator.txt 2>&1 &
emulator_pid=$!
deadline=$((SECONDS + 420))
until [ "$(adb shell getprop sys.boot_completed 2>/dev/null | tr -d '\r')" = 1 ]; do
  if ! kill -0 "$emulator_pid" 2>/dev/null || (( SECONDS >= deadline )); then
    tail -60 evidence/emulator.txt
    exit 1
  fi
  sleep 3
done
adb shell input keyevent KEYCODE_WAKEUP
adb shell wm dismiss-keyguard
