"""Check a signed upgrade, fresh install and system-managed rollback on a new CI emulator."""
import json
import os
import re
import subprocess
import time
from pathlib import Path

from r7a_device_check import EVIDENCE, PACKAGE, adb, captured, foreground, install, main as compare, shell, start


def uid_counters(dump, uid):
    """Read untagged UID rows only. A missing or unknown dump is not evidence of zero traffic."""
    section = re.search(r"(?ims)^\s*UID stats:\s*(.*?)(?=^\s*UID tag stats:|\Z)", dump)
    if not section:
        return None
    total_rx = total_tx = 0
    rows = observed = 0
    selected = False
    for line in section[1].splitlines():
        if "uid=" in line:
            selected = bool(re.search(rf"\buid={uid}\b", line)) and not re.search(r"\btag=(?!0x0\b|0\b)", line)
        elif "ident=" in line:
            selected = False
        fields = dict(re.findall(r"\b(rb|tb)=(\d+)\b", line))
        if len(fields) == 2:
            rows += 1
            if selected:
                total_rx += int(fields["rb"])
                total_tx += int(fields["tb"])
                observed += 1
        elif selected and ("rb=" in line or "tb=" in line):
            return None
    if not rows:
        return None
    return {"rows": observed, "rxBytes": total_rx, "txBytes": total_tx}


def privacy_snapshot():
    # Netstats are cumulative per UID, including the original version on upgrade.
    # Export only counters and presence flags. Never upload the dump, account values or individual log lines.
    uid = captured(r"\buid:(\d+)", shell("pm", "list", "packages", "-U", PACKAGE))
    report = {"uidTraffic": None, "logLines": None}
    try:
        poll = shell("dumpsys", "netstats", "--poll")
        if "poll" in poll.lower() and "exception" not in poll.lower():
            report["uidTraffic"] = uid_counters(shell("dumpsys", "netstats", "detail"), uid)
    except subprocess.SubprocessError:
        pass
    try:
        logs = adb("logcat", "-b", "all", "-d", "--uid=" + uid, "-v", "brief")
        report["logLines"] = len(logs.splitlines())
        report["credentialPattern"] = bool(re.search(
            r"(?i)\b(?:authorization:\s*(?:bearer|basic)\s+\S{8,}|(?:access_token|refresh_token|api_key)=[^\s&]{8,})",
            logs,
        ))
        if report["credentialPattern"]:
            raise RuntimeError("Credential-shaped value in isolated app logs (value suppressed)")
    except subprocess.SubprocessError:
        pass
    return report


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
    result["upgradePrivacy"] = privacy_snapshot()
    path = EVIDENCE / "install-matrix.json"
    path.write_text(json.dumps(result, indent=2))
    uninstall_fixture()
    install(candidate)
    launch(candidate)
    time.sleep(3)
    result["clean"] = True
    result["cleanPrivacy"] = privacy_snapshot()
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
