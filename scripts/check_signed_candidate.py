"""Check a signed upgrade, fresh install and system-managed rollback on a new CI emulator."""
import json
import os
import re
import subprocess
import time
from pathlib import Path

from r7a_device_check import EVIDENCE, PACKAGE, adb, captured, foreground, install, main as compare, shell, start


def installed():
    dump = shell("dumpsys", "package", PACKAGE)
    return (int(captured(r"versionCode=(\d+)", dump)),
            captured(r"firstInstallTime=([^\n]+)", dump).strip(),
            bool(re.search(r"android.permission.POST_NOTIFICATIONS: granted=true", dump)))


def launch(expected):
    start()
    foreground()
    if installed()[0] != expected:
        raise RuntimeError("Wrong version after launch")
    crashes = adb("logcat", "-d", "-b", "crash")
    if re.search(r"Process: " + re.escape(PACKAGE) + r"\b|>>> " + re.escape(PACKAGE) + r" <<<", crashes):
        raise RuntimeError("Crash in signed installation scenario")


def fresh():
    # Never uninstall an app that predated this disposable CI run.
    if shell("pm", "list", "packages", "-u", PACKAGE).strip():
        raise RuntimeError("Expected a clean emulator with no prior installation")


def uninstall_fixture():
    if "Success" not in adb("uninstall", PACKAGE):
        raise RuntimeError("Could not reset the isolated fixture")
    fresh()


def main():
    if (os.environ.get("GITHUB_ACTIONS") != "true" or os.environ.get("ANDROID_SERIAL") != "emulator-5554"
            or shell("getprop", "ro.boot.qemu") != "1" and shell("getprop", "ro.kernel.qemu") != "1"):
        raise RuntimeError("Only runs on the disposable CI emulator")
    base = int(os.environ["R7A_BASE"])
    candidate = int(os.environ["R7A_CANDIDATE"])
    if candidate <= base:
        raise RuntimeError("The candidate must upgrade the baseline")
    fresh()
    compare()
    measurements = json.loads((EVIDENCE / "measurements.json").read_text())
    if measurements.get("baseline_measurement_error") or not measurements["verified_upgrade"]:
        raise RuntimeError("The baseline must have started before upgrade")
    result = dict(api=measurements["api"], pageBytes=measurements["page_size"], base=base,
                  candidate=candidate, upgraded=True, revision=os.environ["GITHUB_SHA"])
    path = EVIDENCE / "install-matrix.json"
    path.write_text(json.dumps(result, indent=2))
    uninstall_fixture()
    install(candidate)
    launch(candidate)
    result["clean"] = True
    path.write_text(json.dumps(result, indent=2))

    # Repeat with a permission marker and request an Android rollback snapshot.
    # An ordinary downgrade or reinstall after clearing data is not a rollback.
    uninstall_fixture()
    install(base)
    launch(base)
    shell("pm", "grant", PACKAGE, "android.permission.POST_NOTIFICATIONS")
    original, first, grant = installed()
    if original != base or not grant:
        raise RuntimeError("Could not seed the baseline permission")
    shell("am", "force-stop", PACKAGE)
    apk = Path(os.environ["RUNNER_TEMP"]) / f"{candidate}.apk"
    try:
        output = adb("install", "--no-incremental", "--no-streaming", "-r", "--enable-rollback", apk)
    except subprocess.CalledProcessError as err:
        output = err.output
    requested = "Success" in output
    if not requested:
        if installed() != (base, first, True):
            raise RuntimeError("Unexpected state after failed rollback request")
        install(candidate)
    launch(candidate)
    if installed() != (candidate, first, True):
        raise RuntimeError("Upgrade lost the installation or permission marker")
    result["permissionRetained"] = True
    result["rollbackRequested"] = requested
    result["rollback"] = "not-supported"
    if requested:
        try:
            response = shell("pm", "rollback-app", PACKAGE)
        except subprocess.CalledProcessError as err:
            response = err.output
        (EVIDENCE / "system-rollback.txt").write_text(response[:1200])
        if "Success" in response or installed()[0] == base:
            deadline = time.monotonic() + 30
            while installed()[0] != base and time.monotonic() < deadline:
                time.sleep(1)
            launch(base)
            if installed() != (base, first, True):
                raise RuntimeError("Rollback lost the installation or permission marker")
            result["rollback"] = "verified-install-and-permission"
            install(candidate)
        else:
            result["rollback"] = "not-granted"
    launch(candidate)
    if installed() != (candidate, first, True):
        raise RuntimeError("Final package check failed")
    path.write_text(json.dumps(result, indent=2))
    print(json.dumps(result))


if __name__ == "__main__":
    main()
