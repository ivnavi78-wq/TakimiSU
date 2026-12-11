"""Exercise the shipped builds on a disposable Android emulator. Store only fixture data."""
import json
import os
import re
import statistics
import subprocess
import time
from pathlib import Path

PACKAGE = "app.takimisu.dev"
ACTIVITY = f"{PACKAGE}/eu.kanade.tachiyomi.ui.main.MainActivity"
EVIDENCE = Path("evidence")


def adb(*args):
    return subprocess.check_output(["adb", *map(str, args)], text=True, stderr=subprocess.STDOUT, timeout=120).strip()


def shell(*args):
    return adb("shell", *args)


def captured(pattern, output):
    match = re.search(pattern, output, re.M)
    if not match:
        raise RuntimeError(f"Android output lacks {pattern!r}: {output[-700:]}")
    return match.group(1)


def start(action="android.intent.action.MAIN"):
    result = shell("am", "start", "-W", "-n", ACTIVITY, "-a", action)
    if "Status: ok" not in result or "Error:" in result:
        raise RuntimeError(result)
    return result


def foreground():
    deadline = time.monotonic() + 12
    while time.monotonic() < deadline:
        state = shell("dumpsys", "activity", "activities")
        if any(PACKAGE + "/" in line and "ResumedActivity" in line for line in state.splitlines()):
            return
        time.sleep(0.4)
    raise RuntimeError("Application did not reach resumed state")


def install(build):
    apk = Path(os.environ["RUNNER_TEMP"]) / f"{build}.apk"
    for attempt in range(2):
        try:
            result = adb("install", "--no-incremental", "--no-streaming", "-r", apk)
            if "Success" not in result:
                raise RuntimeError(result)
            return
        except subprocess.CalledProcessError as err:
            output = err.output or str(err)
            (EVIDENCE / f"install-{build}-{attempt}.txt").write_text(output)
            if attempt or not any(error in output.lower() for error in ("broken pipe", "device offline", "service package")):
                raise RuntimeError(output) from err
            time.sleep(5)
            adb("wait-for-device")
            shell("pm", "path", "android")


def measure(build):
    start()
    foreground()
    time.sleep(2)
    samples = []
    for _ in range(5):
        shell("am", "force-stop", PACKAGE)
        elapsed = int(captured(r"^TotalTime:\s*(\d+)", start()))
        foreground()
        time.sleep(1)
        memory = shell("dumpsys", "meminfo", PACKAGE)
        pss = int(captured(r"TOTAL PSS:\s*([\d,]+)", memory).replace(",", ""))
        stats = shell("dumpsys", "gfxinfo", PACKAGE, "framestats")
        (EVIDENCE / f"gfx-{build}-{len(samples) + 1}.txt").write_text(stats)
        frames = int(captured(r"Total frames rendered:\s*(\d+)", stats))
        missed = int(captured(r"Janky frames:\s*(\d+)", stats))
        samples.append({"cold_activity_ms": elapsed, "pss_kib": pss, "rendered_frames": frames, "janky_frames": missed})
    return {"samples": samples, "median_cold_activity_ms": statistics.median(s["cold_activity_ms"] for s in samples),
            "median_pss_kib": statistics.median(s["pss_kib"] for s in samples)}


def main():
    if shell("getprop", "ro.kernel.qemu") != "1" and shell("getprop", "ro.boot.qemu") != "1":
        raise RuntimeError("Requires an emulator created for this test")
    api = int(shell("getprop", "ro.build.version.sdk"))
    page = int(shell("getconf", "PAGE_SIZE"))
    if api != int(os.environ["R7A_API"]) or page != int(os.environ["R7A_PAGE"]):
        raise RuntimeError(f"Unexpected runtime API {api}, page size {page}")
    results = {"api": api, "page_size": page, "fingerprint": shell("getprop", "ro.build.fingerprint"), "builds": {}}
    installation = None
    base, candidate = os.environ["R7A_BASE"], os.environ["R7A_CANDIDATE"]
    for build in [base, candidate]:
        try:
            install(build)
        except RuntimeError as err:
            (EVIDENCE / "install-logcat.txt").write_text(adb("logcat", "-d", "-t", "900"))
            if build != base:
                raise
            results["baseline_install_error"] = str(err)[-1200:]
            (EVIDENCE / "measurements.json").write_text(json.dumps(results, indent=2))
            continue
        package = shell("dumpsys", "package", PACKAGE)
        version = int(captured(r"versionCode=(\d+)", package))
        installed = captured(r"firstInstallTime=([^\n]+)", package).strip()
        if version != int(build) or (installation is not None and installed != installation):
            raise RuntimeError("Package version or original installation time differs")
        installation = installed
        try:
            results["builds"][build] = measure(build)
        except (RuntimeError, subprocess.SubprocessError) as err:
            detail = getattr(err, "output", None) or str(err)
            print(f"Startup check for build {build}: {detail}", flush=True)
            (EVIDENCE / f"runtime-{build}-logcat.txt").write_text(adb("logcat", "-d", "-t", "1000"))
            if build != base:
                raise
            results["baseline_measurement_error"] = str(detail)[-1500:]
        (EVIDENCE / "measurements.json").write_text(json.dumps(results, indent=2))
    for action in ["SHOW_LIBRARY", "SHOW_RECENTLY_UPDATED", "SHOW_RECENTLY_READ", "SHOW_CATALOGUES"]:
        start("eu.kanade.tachiyomi." + action)
        foreground()
    shortcuts = shell("dumpsys", "shortcut")
    (EVIDENCE / "shortcuts.txt").write_text(shortcuts)
    for shortcut in ("show_library", "show_recently_updated", "show_recently_read", "show_catalogues"):
        if not re.search(r"\bid=" + shortcut + r"\b", shortcuts):
            raise RuntimeError(f"Launcher has no registered shortcut {shortcut}")
    for orientation in (1, 0):
        shell("settings", "put", "system", "accelerometer_rotation", "0")
        shell("settings", "put", "system", "user_rotation", str(orientation))
        time.sleep(2)
        foreground()
    shell("input", "keyevent", "KEYCODE_HOME")
    trim_result = shell("am", "send-trim-memory", PACKAGE, "RUNNING_CRITICAL")
    if "Error" in trim_result:
        raise RuntimeError(trim_result)
    start()
    foreground()
    shell("input", "keyevent", "KEYCODE_HOME")
    shell("am", "kill", PACKAGE)
    start()
    foreground()
    crashes = adb("logcat", "-d", "-b", "crash")
    if re.search(r"Process: " + re.escape(PACKAGE) + r"\b|>>> " + re.escape(PACKAGE) + r" <<<", crashes):
        (EVIDENCE / "crash.txt").write_text(crashes)
        raise RuntimeError("A tested build crashed")
    results["verified_upgrade"] = "baseline_install_error" not in results
    (EVIDENCE / "measurements.json").write_text(json.dumps(results, indent=2))
    print(json.dumps(results), flush=True)
    if not results["verified_upgrade"]:
        raise RuntimeError("Candidate checks completed, but the baseline could not be installed on this image")


if __name__ == "__main__":
    try:
        main()
    except subprocess.CalledProcessError as err:
        print(err.output, flush=True)
        raise
