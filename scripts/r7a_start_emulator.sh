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
graphics=()
if [[ "$R7A_IMAGE" == *"android-37."* ]]; then
  # The API 37 ranchu mapper reads display buffers through the host DMA extension.
  # gfxstream advertises it when both direct memory and the shared-slot allocator are enabled.
  graphics=(-feature GLDirectMem,HasSharedSlotsHostMemoryAllocator)
fi
adb start-server
adb devices -l
"$ANDROID_HOME/emulator/emulator" -avd r7a -port 5554 -memory 4096 -cores 2 -partition-size 6144 -no-window -no-audio -no-boot-anim -no-snapshot -gpu swiftshader "${graphics[@]}" -accel on > evidence/emulator.txt 2>&1 &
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
# sys.boot_completed can be left set during a system_server restart on the 16 KiB image.
# Wait for the package service and unlocked user in a stable system_server before installing.
stable_since=$SECONDS
last_pid=""
limit=$((SECONDS + 180))
while (( SECONDS < limit )); do
  pid=$(adb shell pidof system_server 2>/dev/null | tr -d '\r' || true)
  if [[ -z "$pid" || "$pid" != "$last_pid" ]] || ! adb shell pm path android 2>/dev/null | grep -q '^package:' ||
     ! adb shell am get-started-user-state 0 2>/dev/null | grep -q RUNNING_UNLOCKED; then
    stable_since=$SECONDS
  elif (( SECONDS - stable_since >= 15 )); then
    break
  fi
  last_pid=$pid
  sleep 2
done
adb logcat -d -b crash > evidence/boot-crashes.txt
if (( SECONDS - stable_since < 15 )); then
  adb shell am get-started-user-state 0
  tail -30 evidence/boot-crashes.txt
  exit 1
fi
adb shell pm path android | grep -q '^package:'
adb shell input keyevent KEYCODE_WAKEUP
adb shell wm dismiss-keyguard
adb shell df -h /data | tee evidence/data-space.txt
