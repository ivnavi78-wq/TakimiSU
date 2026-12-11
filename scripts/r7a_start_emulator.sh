#!/usr/bin/env bash
set -euo pipefail
export ANDROID_USER_HOME="$HOME/.android"
export PATH="$ANDROID_HOME/platform-tools:$PATH"
export ANDROID_SERIAL=emulator-5554
echo "$ANDROID_HOME/platform-tools" >> "$GITHUB_PATH"
echo "ANDROID_SERIAL=$ANDROID_SERIAL" >> "$GITHUB_ENV"
export ANDROID_EMULATOR_HOME="$ANDROID_USER_HOME"
export ANDROID_AVD_HOME="$ANDROID_USER_HOME/avd"
mkdir -p "$ANDROID_AVD_HOME"
sudo setfacl -m "u:$(id -un):rw" /dev/kvm
"$ANDROID_HOME/cmdline-tools/latest/bin/sdkmanager" --install emulator "$R7A_IMAGE"
"$ANDROID_HOME/cmdline-tools/latest/bin/avdmanager" create avd -n r7a -k "$R7A_IMAGE" -d pixel_6 -p "$ANDROID_AVD_HOME/r7a.avd" --force <<< no
test -s "$ANDROID_AVD_HOME/r7a.ini"
config="$ANDROID_AVD_HOME/r7a.avd/config.ini"
sed -i '/^disk.dataPartition.size[[:space:]]*=/d' "$config"
echo 'disk.dataPartition.size=6G' >> "$config"
df -h "$ANDROID_AVD_HOME"
"$ANDROID_HOME/emulator/emulator" -list-avds | grep -Fx r7a
adb start-server
adb devices -l
"$ANDROID_HOME/emulator/emulator" -avd r7a -port 5554 -partition-size 6144 -no-window -no-audio -no-boot-anim -no-snapshot -gpu swiftshader -accel on > evidence/emulator.txt 2>&1 &
emulator_pid=$!
deadline=$((SECONDS + 420))
next_reconnect=$((SECONDS + 30))
until [ "$(adb shell getprop sys.boot_completed 2>/dev/null | tr -d '\r')" = 1 ]; do
  if ! kill -0 "$emulator_pid" 2>/dev/null || (( SECONDS >= deadline )); then
    adb devices -l
    tail -60 evidence/emulator.txt
    exit 1
  fi
  if (( SECONDS >= next_reconnect )); then
    adb devices -l
    adb reconnect offline
    next_reconnect=$((SECONDS + 40))
  fi
  sleep 3
done
adb shell input keyevent KEYCODE_WAKEUP
adb shell wm dismiss-keyguard
adb shell df -h /data | tee evidence/data-space.txt
