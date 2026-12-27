#!/usr/bin/env bash
# Disposable emulator only. This intentionally kills a live instrumented WorkManager process.
set -euo pipefail
test "$(adb shell getprop ro.kernel.qemu | tr -d '\r')" = 1
package=app.takimisu.dev
suite=eu.kanade.tachiyomi.r7a.RestoreReplayTest
runner="$package.test/androidx.test.runner.AndroidJUnitRunner"
adb install --no-incremental --no-streaming -g "$(find apks/debug -name '*x86_64*.apk' -print -quit)"
tests=$(find apks/androidTest -name '*x86_64*.apk' -print -quit)
if [[ -z "$tests" ]]; then tests=$(find apks/androidTest -name '*universal*.apk' -print -quit); fi
if [[ -z "$tests" ]]; then
    mapfile -t all < <(find apks/androidTest -name '*.apk')
    test "${#all[@]}" -eq 1
    tests=${all[0]}
fi
adb install --no-incremental --no-streaming -g "$tests"
timeout 180 adb shell am instrument -w -r -e section invalid -e class "$suite#refuseInvalidRequests" "$runner" | tee evidence/invalid.txt
grep -Eq '^OK \(1 test\)' evidence/invalid.txt
for section in categories library feeds app_settings source_settings extension_stores portable_apply schedule completion changed_input changed_owner partial; do
    echo "Restart at $section"
    adb shell pm clear "$package" | grep -q Success
    adb shell pm grant "$package" android.permission.POST_NOTIFICATIONS
    adb logcat -c
    timeout 125 adb shell am instrument -w -r -e section "$section" -e class "$suite#pauseWorker" "$runner" > "evidence/$section-pause.txt" 2>&1 &
    job=$!
    ready=false
    for _ in $(seq 1 190); do
        if adb shell run-as "$package" cat files/replay-ready 2>/dev/null | tr -d '\r' | grep -Eq "^[0-9a-f-]{36} [0-9]+ $section$"; then
            ready=true
            break
        fi
        kill -0 "$job" 2>/dev/null || break
        sleep 0.5
    done
    if [[ "$ready" != true ]]; then
        cat "evidence/$section-pause.txt"
        exit 1
    fi
    adb shell am force-stop "$package"
    wait "$job" || true
    timeout 145 adb shell am instrument -w -r -e section "$section" -e class "$suite#recoverWorker" "$runner" | tee "evidence/$section-recover.txt"
    grep -Eq '^OK \(1 test\)' "evidence/$section-recover.txt"
    echo "$section PASS" | tee -a evidence/replay.txt
done
test "$(wc -l < evidence/replay.txt)" = 12
