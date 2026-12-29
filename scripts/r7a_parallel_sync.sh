#!/usr/bin/env bash
set -euo pipefail

# A separate SDK home avoids replacing any existing AVD. Never select adb's default device.
: "${ANDROID_HOME:?}" "${RUNNER_TEMP:?}"
export PATH="$ANDROID_HOME/platform-tools:$PATH"
export ANDROID_AVD_HOME
ANDROID_AVD_HOME=$(mktemp -d "$RUNNER_TEMP/r7a-pair.XXXXXXXX")
unset ANDROID_SERIAL
mkdir -p evidence
image='system-images;android-36;google_apis;x86_64'
sdk="$ANDROID_HOME/cmdline-tools/latest/bin"
ports=(5554 5556)
roles=(a b)
pids=()
cleanup() {
    for pid in "${pids[@]}"; do kill "$pid" 2>/dev/null || true; done
}
trap cleanup EXIT

{
    printf 'cpus=%s\n' "$(nproc)"
    grep -E '^Mem(Total|Available):' /proc/meminfo
    df -h "$ANDROID_AVD_HOME"
} | tee evidence/resources.txt
"$sdk/sdkmanager" --install emulator "$image"
df -h "$ANDROID_AVD_HOME" | tee -a evidence/resources.txt
adb start-server
if adb devices | grep -Eq '^emulator-(5554|5556)[[:space:]]'; then
    echo 'Expected free emulator ports 5554 and 5556' >&2
    exit 1
fi

select_apks() {
    local directory=$1
    app=$(find "$directory"/debug -name '*x86_64*.apk' -print -quit)
    tests=$(find "$directory"/androidTest -name '*x86_64*.apk' -print -quit)
    if [[ -z "$tests" ]]; then tests=$(find "$directory"/androidTest -name '*universal*.apk' -print -quit); fi
    if [[ -z "$tests" ]]; then
        mapfile -t all < <(find "$directory"/androidTest -name '*.apk')
        test "${#all[@]}" -eq 1
        tests=${all[0]}
    fi
    test -s "$app"
    test -s "$tests"
}

boot() {
    local port=$1 name="r7a_peer_$2" serial="emulator-$1" deadline pid
    "$sdk/avdmanager" create avd -n "$name" -k "$image" -d pixel_6 -p "$ANDROID_AVD_HOME/$name.avd" <<< no
    local config="$ANDROID_AVD_HOME/$name.avd/config.ini"
    sed -i -E '/^(disk\.dataPartition\.size|hw\.lcd\.(height|width|density))[[:space:]]*=/d' "$config"
    # The fixture exercises the database and HTTP client. A small framebuffer keeps software rendering cheap.
    printf '%s\n' 'disk.dataPartition.size=3G' 'hw.lcd.width=720' 'hw.lcd.height=1280' 'hw.lcd.density=320' >> "$config"
    "$ANDROID_HOME/emulator/emulator" -list-avds | grep -Fx "$name"
    # Each AVD opens KVM independently. The runner may have recreated the device since the first boot.
    sudo setfacl -m "u:$(id -un):rw" /dev/kvm
    test -r /dev/kvm && test -w /dev/kvm || exit 1
    "$ANDROID_HOME/emulator/emulator" -accel-check | tee -a evidence/resources.txt
    "$ANDROID_HOME/emulator/emulator" -avd "$name" -port "$port" -memory 2048 -cores 2 -partition-size 3072 \
        -no-window -no-audio -no-boot-anim -no-snapshot -gpu swiftshader -accel on > "evidence/$name-boot.txt" 2>&1 &
    pid=$!
    pids+=("$pid")
    deadline=$((SECONDS + 420))
    until [[ "$(timeout 10 adb -s "$serial" shell getprop sys.boot_completed 2>/dev/null | tr -d '\r')" == 1 ]] &&
        timeout 10 adb -s "$serial" shell pm path android 2>/dev/null | grep -q '^package:' &&
        timeout 10 adb -s "$serial" shell am get-started-user-state 0 2>/dev/null | grep -q RUNNING_UNLOCKED; do
        if ! kill -0 "$pid" 2>/dev/null || (( SECONDS >= deadline )); then
            tail -60 "evidence/$name-boot.txt"
            exit 1
        fi
        sleep 3
    done
    test "$(adb -s "$serial" shell getprop ro.build.version.sdk | tr -d '\r')" = 36
    test "$(adb -s "$serial" shell getconf PAGE_SIZE | tr -d '\r')" = 4096
    adb -s "$serial" emu avd name | tr -d '\r' | grep -Fx "$name"
    adb -s "$serial" shell input keyevent KEYCODE_WAKEUP
    adb -s "$serial" shell wm dismiss-keyguard
    local app tests
    select_apks apks
    if [[ "$2" == b && "${R7A_CLIENTS:-current}" == mixed ]]; then
        local current_app=$app
        select_apks previous
        if cmp -s "$current_app" "$app"; then
            echo "Mixed clients require different application binaries" >&2
            exit 1
        fi
    fi
    sha256sum "$app" "$tests" >> evidence/clients.txt
    adb -s "$serial" install --no-incremental --no-streaming -g "$app"
    adb -s "$serial" install --no-incremental --no-streaming -g "$tests"
    adb -s "$serial" reverse tcp:18673 tcp:18673
    adb -s "$serial" shell df -h /data >> evidence/resources.txt
}
# Stagger boot to bound CPU and disk pressure. Keep both devices running through the entire exchange.
for i in 0 1; do boot "${ports[i]}" "${roles[i]}"; done
python3 scripts/r7a_parallel_sync.py > evidence/server.txt 2>&1 &
pids+=("$!")
curl --silent --show-error --fail --retry 3 --retry-connrefused http://127.0.0.1:18673/waiting | grep -qx no

run_peer() {
    local serial="emulator-$1" role=$2 output="evidence/peer-$2.txt"
    local package=app.takimisu.dev method=interleavedExchange
    adb -s "$serial" shell log -t R7A-check "r7a-start-$method"
    timeout 540 adb -s "$serial" shell am instrument -w -r -e peer "$role" -e clients "${R7A_CLIENTS:-current}" \
        -e class "eu.kanade.tachiyomi.r7a.ParallelSyncTest#$method" "$package.test/androidx.test.runner.AndroidJUnitRunner" \
        > "$output"
    grep -Eq '^OK \(1 test\)' "$output"
    adb -s "$serial" logcat -b main -d -v raw | python3 scripts/r7a_sync_fixture.py --check-logs "$method" > "evidence/peer-$role-privacy.txt"
    adb -s "$serial" exec-out run-as "$package" cat files/peer-result.txt > "evidence/peer-$role-times.txt"
    grep -E "^peer=$role masks=64 repeat_ms=[0-9]+,[0-9]+,[0-9]+$" "evidence/peer-$role-times.txt"
}
run_peer 5554 a &
a=$!
run_peer 5556 b &
b=$!
failed=0
wait "$a" || failed=1
wait "$b" || failed=1
curl --silent --show-error --fail-with-body http://127.0.0.1:18673/verify | tee evidence/protocol.json || failed=1
if (( failed )); then
    tail -n 45 evidence/peer-{a,b}.txt
    exit 1
fi
