"""Check a signed upgrade, fresh install and system-managed rollback on a new CI emulator."""
import ipaddress
import json
import os
import re
import shlex
import subprocess
import time
import xml.etree.ElementTree as ET
from pathlib import Path

from r7a_device_check import ACTIVITY, EVIDENCE, PACKAGE, adb, captured, foreground, install, main as compare, shell, start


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


def traffic_delta(before, after):
    """Do not interpret missing, reset or stale counters as proof that the app is offline."""
    if not before or not after or not after["rows"] or before["rows"] > after["rows"]:
        return None
    delta = {key: after[key] - before[key] for key in ("rxBytes", "txBytes")}
    return delta if min(delta.values()) >= 0 else None


def socket_summary(lines):
    # /proc/net on the little-endian test images stores each 32-bit word in host order.
    counts = {}
    for line in lines.splitlines():
        transport, pair = line.split()
        if transport not in ("tcp", "tcp6", "udp", "udp6"):
            raise ValueError("Unrecognised transport")
        host, port = pair.split(":")
        raw = bytes.fromhex(host)
        if len(raw) != (16 if transport.endswith("6") else 4) or len(port) != 4:
            raise ValueError("Unrecognised address format")
        peer = ipaddress.ip_address(b"".join(raw[i:i + 4][::-1] for i in range(0, len(raw), 4)))
        peer = getattr(peer, "ipv4_mapped", None) or peer
        if peer.is_unspecified or not int(port, 16):
            continue
        scope = "loopback" if peer.is_loopback else "global" if peer.is_global else "other"
        key = transport + "-" + scope
        counts[key] = counts.get(key, 0) + 1
    return {"connected": sum(counts.values()), "byScope": counts}


def sample_app_sockets(uid):
    # Only this synthetic package's peers leave the disposable AVD. Never retain addresses or ports.
    if not re.fullmatch("[0-9]+", uid) or int(uid) < 10000:
        return None
    try:
        rows = shell(
            "for net in tcp tcp6 udp udp6; do "
            "while read -r slot local_addr peer state queue timer retrans owner tail; do "
            f'if [ "$owner" = "{uid}" ]; then echo "$net $peer"; fi; '
            "done < /proc/net/$net || exit 1; done",
        )
        return socket_summary(rows)
    except (ValueError, subprocess.SubprocessError):
        return None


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


# A DB fixture is created only after fresh() and two clean installs on a disposable CI AVD.
# This does not require application test hooks or access to a physical device.
LIBRARY = f"/data/user/0/{PACKAGE}/databases/tachiyomi.db"
SEED = """
BEGIN IMMEDIATE;
WITH RECURSIVE ids(n) AS (VALUES(1) UNION ALL SELECT n+1 FROM ids WHERE n<1805)
INSERT INTO mangas(_id,source,url,title,status,favorite,initialized,viewer,chapter_flags,
                   cover_last_modified,date_added,notes)
SELECT 900000+n,798887,'/ci/'||n,'CI '||n,0,1,1,0,0,0,1700000000000,'baseline' FROM ids;
INSERT INTO categories(_id,name,sort,flags,manga_order) VALUES(991,'Signed CI',1,0,'');
INSERT INTO mangas_categories(manga_id,category_id)
SELECT _id,991 FROM mangas WHERE _id BETWEEN 900001 AND 901805;
WITH RECURSIVE
  titles AS (SELECT _id,url,_id-900000 AS t FROM mangas WHERE _id BETWEEN 900001 AND 901805),
  lengths AS (SELECT _id,url,1+(448195*t*t)/(1805*1805)-(448195*(t-1)*(t-1))/(1805*1805) AS last FROM titles),
  pages(n) AS (VALUES(1) UNION ALL SELECT n+1 FROM pages WHERE n<500)
INSERT INTO chapters(_id,manga_id,url,name,read,bookmark,last_page_read,chapter_number,source_order,date_fetch,date_upload)
SELECT _id*1000+n,_id,url||'/'||n,'Chapter '||n,n%3=1,n%11=2,n%25,n,last-n,1700000000000,1700000000000
FROM lengths CROSS JOIN pages WHERE n<=last;
INSERT INTO history(chapter_id,last_read,time_read)
-- Pin the first two history rows away from the first library grid entries.
SELECT _id,1700000000000+CASE manga_id WHEN 901805 THEN 120000 WHEN 900873 THEN 60000 ELSE 0 END,37000
FROM chapters WHERE manga_id BETWEEN 900001 AND 901805 AND chapter_number=1;
COMMIT;
"""
VERIFY = """
PRAGMA quick_check;
PRAGMA foreign_key_check;
SELECT count(*),count(distinct m._id),count(distinct c._id),count(distinct h._id),
       min(m.notes),max(m.notes)
FROM mangas m JOIN chapters c ON c.manga_id=m._id
JOIN mangas_categories x ON x.manga_id=m._id JOIN categories k ON k._id=x.category_id
LEFT JOIN history h ON h.chapter_id=c._id
WHERE m._id BETWEEN 900001 AND 901805 AND m.favorite=1 AND m.source=798887
  AND m.title='CI '||(m._id-900000) AND m.url='/ci/'||(m._id-900000)
  AND k._id=991 AND k.name='Signed CI' AND c.chapter_number BETWEEN 1 AND 1+
      (448195*(m._id-900000)*(m._id-900000))/(1805*1805)-
      (448195*(m._id-900001)*(m._id-900001))/(1805*1805)
  AND c._id=m._id*1000+c.chapter_number AND c.url=m.url||'/'||CAST(c.chapter_number AS INTEGER)
  AND c.read=(c.chapter_number%3=1) AND c.bookmark=(c.chapter_number%11=2)
  AND c.last_page_read=c.chapter_number%25
  AND ((c.chapter_number=1 AND h.time_read=37000 AND
        h.last_read=1700000000000+CASE m._id WHEN 901805 THEN 120000 WHEN 900873 THEN 60000 ELSE 0 END)
    OR (c.chapter_number!=1 AND h._id IS NULL));
"""


# On both fresh and upgraded installations check the trigger inside a discarded transaction.
# Keep older APK and rollback observations compatible with the old schema.
VERIFY_BOOKMARKS = """
BEGIN IMMEDIATE;
SELECT count(*) FROM chapters WHERE manga_id BETWEEN 900001 AND 901805 AND bookmark_version=0;
UPDATE chapters SET bookmark=1 WHERE _id=901805001;
SELECT bookmark,bookmark_version,version,last_page_read FROM chapters WHERE _id=901805001;
UPDATE chapters SET last_page_read=2 WHERE _id=901805001;
UPDATE chapters SET last_page_read=3 WHERE _id=901805001;
SELECT bookmark,bookmark_version,version,last_page_read FROM chapters WHERE _id=901805001;
UPDATE chapters SET bookmark=0 WHERE _id=901805001;
SELECT bookmark,bookmark_version,version,last_page_read FROM chapters WHERE _id=901805001;
ROLLBACK;
SELECT bookmark,bookmark_version,version,last_page_read FROM chapters WHERE _id=901805001;
"""
BOOKMARK_EXPECTED = ["450000", "1|1|0|1", "1|1|2|3", "0|2|2|3", "0|0|0|1"]


def fixture_available():
    if shell("id", "-u") != "0" or shell("command -v sqlite3 || true") != "/system/bin/sqlite3":
        return False
    return shell(f"test -s {LIBRARY} && echo ready || echo unavailable") == "ready"


def wait_for_emulator_uid(expected):
    """A daemon restart can close the adb transport before its command returns."""
    for attempt in range(4):
        try:
            adb("wait-for-device")
            if shell("id", "-u") == expected:
                return
            adb("root" if expected == "0" else "unroot")
        except subprocess.SubprocessError:
            # Never retry a database write or installation, only the adbd transition.
            pass
        time.sleep(1 + attempt)
    adb("wait-for-device")
    if shell("id", "-u") != expected:
        raise RuntimeError("Emulator adbd did not reach UID " + expected)


def verify_library(result, stage, seed=False, mark=False):
    observe = stage in ("clean", "upgraded") and result["library"]["available"]
    if observe:
        uid = captured(r"\buid:(\d+)", shell("pm", "list", "packages", "-U", PACKAGE))
    else:
        shell("am", "force-stop", PACKAGE)
    if seed:
        result["library"] = {"available": shell("getprop", "ro.debuggable") == "1", "checked": []}
    if not result["library"]["available"]:
        return
    # Only an emulator built for debugging can inspect a non-debuggable package.
    # Keep all install, launch and rollback steps under ordinary adb shell permissions.
    try:
        wait_for_emulator_uid("0")
        if observe:
            # One snapshot after UI operations. Short connections can disappear between observations.
            result[stage + "Session"]["endSockets"] = sample_app_sockets(uid)
            shell("am", "force-stop", PACKAGE)
        if seed:
            result["library"]["available"] = fixture_available()
        inspect_library(result, stage, seed, mark)
    finally:
        wait_for_emulator_uid("2000")


def inspect_library(result, stage, seed, mark):
    if not result["library"]["available"]:
        return
    # Do not create a new empty DB when a restore lost the old one.
    if shell(f"test -s {LIBRARY} && echo yes || echo no") != "yes":
        raise RuntimeError("Library file lost at " + stage)
    sql = "PRAGMA foreign_keys=ON;\n" + (SEED if seed else "") + VERIFY
    if mark:
        # Distinguish the restored snapshot from merely retaining the newer version's data.
        sql += "UPDATE mangas SET notes='upgraded' WHERE _id BETWEEN 900001 AND 901805;\n" + VERIFY
    check_bookmarks = stage in ("clean", "upgraded", "reinstalled")
    if check_bookmarks:
        sql += VERIFY_BOOKMARKS
    rows = shell("sqlite3 -batch -bail " + LIBRARY + " " + shlex.quote(sql)).splitlines()
    baseline = ["ok", "450000|1805|450000|1805|baseline|baseline"]
    updated = ["ok", "450000|1805|450000|1805|upgraded|upgraded"]
    if check_bookmarks:
        if rows[-len(BOOKMARK_EXPECTED):] != BOOKMARK_EXPECTED:
            raise RuntimeError("Independent bookmark and progress check failed at " + stage)
        rows = rows[:-len(BOOKMARK_EXPECTED)]
        result["library"].setdefault("bookmarkVersions", []).append(stage)
    if rows != (baseline + updated if mark else baseline):
        raise RuntimeError("Library snapshot mismatch at " + stage)
    result["library"].update(titles=1805, chapters=450000, history=1805)
    result["library"]["checked"].append(stage)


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


def visible_fixture_ids(xml):
    """Only synthetic labels in this app count. Never include the raw hierarchy in evidence."""
    tree = ET.fromstring(xml)
    labels = set()
    for node in tree.iter("node"):
        if node.get("package") != PACKAGE or node.get("visible-to-user") == "false":
            continue
        for field in ("text", "content-desc"):
            for match in re.finditer(r"\bCI\s+([1-9]\d{0,3})\b", node.get(field, "")):
                value = int(match[1])
                if value <= 1805:
                    labels.add(value)
    return labels


def wait_for_screen(expected=None):
    # Compose transition timing varies by device. Inspect labels, never navigate by fixed coordinates.
    location = "/data/local/tmp/takimisu-signed-fixture.xml"
    deadline = time.monotonic() + 20
    observed = set()
    while time.monotonic() < deadline:
        try:
            # Only the XML goes over this pipe, into memory. Delete the temporary emulator file on exit.
            xml = shell(f"rm -f {location}; uiautomator dump {location} >/dev/null 2>&1 && cat {location}; rm -f {location}")
            current = visible_fixture_ids(xml)
        except (ET.ParseError, subprocess.SubprocessError):
            time.sleep(0.5)
            continue
        if expected is not None and current == {expected}:
            return "verified"
        if expected is None and {1805, 873}.issubset(current):
            return "verified"
        observed.update(current)
        time.sleep(0.5)
    return "unexpected-fixture" if observed else "not-observed"


def exercise_library(result, stage, expected_version):
    """Run only on the emulator fixture. Do not accept an activity launch as proof of navigation."""
    report = result.setdefault("signedOperations", {})[stage] = {}
    if not result["library"]["available"]:
        report["status"] = "fixture-unavailable"
        return
    # The explicit shortcut opens the library item without changing app settings or permissions.
    for index, number in enumerate((1805, 873), 1):
        # A cold activity may report resumed before registering its intent listener.
        # Repeat only navigation, never installation or database mutation.
        for _ in range(2):
            status = shell("am", "start", "-W", "-n", ACTIVITY, "-a", "eu.kanade.tachiyomi.SHOW_MANGA",
                           "--el", "manga", str(900000 + number))
            if "Status: ok" not in status or "Error:" in status:
                raise RuntimeError("Failed to open the signed fixture at " + stage)
            foreground()
            report[f"card{index}"] = wait_for_screen(number)
            if report[f"card{index}"] == "verified":
                break
        if report[f"card{index}"] != "verified":
            break
    if report.get("card2") == "verified":
        shell("input", "keyevent", "KEYCODE_BACK")
        foreground()
        start("eu.kanade.tachiyomi.SHOW_RECENTLY_READ")
        foreground()
        report["history"] = wait_for_screen()
    complete = all(report.get(key) == "verified" for key in ("card1", "card2", "history"))
    report["status"] = "verified" if complete else "incomplete"
    (EVIDENCE / "signed-navigation.json").write_text(json.dumps(result["signedOperations"], indent=2))
    if installed()[0] != expected_version:
        raise RuntimeError("Unexpected installed version during signed navigation")
    crash = adb("logcat", "-d", "-b", "crash")
    if re.search(r"Process: " + re.escape(PACKAGE) + r"\b|>>> " + re.escape(PACKAGE) + r" <<<", crash):
        raise RuntimeError("Crash while navigating the signed fixture at " + stage)
    if report["status"] != "verified":
        print("::warning::Signed fixture navigation incomplete at " + stage, flush=True)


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
    before = privacy_snapshot()
    launch(candidate)
    time.sleep(3)
    result["clean"] = True
    result["cleanPrivacy"] = privacy_snapshot()
    result["cleanSession"] = {"launchDelta": traffic_delta(before["uidTraffic"], result["cleanPrivacy"]["uidTraffic"])}
    verify_library(result, "clean-seed", seed=True)
    launch(candidate)
    exercise_library(result, "clean", candidate)
    verify_library(result, "clean")
    result["cleanLibrary"] = result.pop("library")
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
    time.sleep(3)
    verify_library(result, "seed", seed=True)
    launch(base)
    exercise_library(result, "baseline", base)
    verify_library(result, "baseline")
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
    before = privacy_snapshot()
    launch(candidate)
    time.sleep(3)
    after = privacy_snapshot()
    result["upgradedSession"] = {"launchDelta": traffic_delta(before["uidTraffic"], after["uidTraffic"])}
    if installed() != (candidate, first, True):
        raise RuntimeError("Upgrade lost the installation or permission marker")
    exercise_library(result, "upgraded", candidate)
    verify_library(result, "upgraded", mark=requested)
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
            exercise_library(result, "rollback", base)
            verify_library(result, "rollback")
            result["rollback"] = "verified-install-and-permission"
            install(candidate)
        else:
            result["rollback"] = "not-granted"
    launch(candidate)
    if installed() != (candidate, first, True):
        raise RuntimeError("Final package check failed")
    if result["rollback"] == "verified-install-and-permission":
        exercise_library(result, "reinstalled", candidate)
        verify_library(result, "reinstalled")
    path.write_text(json.dumps(result, indent=2))
    print(json.dumps(result))
    # Compare like-for-like. If all AVD hierarchies are unavailable, evidence remains explicitly incomplete.
    reports = result.get("signedOperations", {})
    reference = reports.get("baseline", {})
    for stage, report in reports.items():
        if report.get("status") == "fixture-unavailable":
            continue
        for key in ("card1", "card2", "history"):
            if report.get(key) == "unexpected-fixture" or (
                    reference.get(key) == "verified" and report.get(key) != "verified"):
                raise RuntimeError("Signed navigation mismatch at " + stage + " / " + key)


if __name__ == "__main__":
    main()
