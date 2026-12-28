"""Inventory changes after 2.6.3 without exporting commit messages or inferring acceptance."""
import argparse
import json
from collections import defaultdict
from pathlib import Path
import re
import subprocess

ROOT = Path(__file__).resolve().parents[1]
START = "7459f5c970b64d20efa20e79c4181d70af770b36"
# One path may affect multiple flows. Each row has a concrete check in the revision.
RULES = (
    ("Канал обновлений и сборка", r"installerconsent|confirmedinstall|proguard|buildconfig|check_android_native|upgradecontract|workflow|buildsrc|gradle|appupdate|updater|applicationrelease|/release/|signed_candidate|publish_verified", "P-001 P-044 P-054", "GetApplicationReleaseTest PlatformContractsTest"),
    ("Копии, импорт и перенос", r"audit_json_stores|backup|restor|portable|nativepayload|tachibk|backupinput", "BK-01 BK-02 BK-03 P-003 P-004 P-005 P-006", "RestoreContractsTest NativeBackupBatchEncodingTest"),
    ("БД, история и ручные правки", r"reproduce_db11|sql|database|history|domain/manga/model/manga[.]kt|editreceipt|editrestorejournal|savecustomedits|bookmark|custommanga|transactioncontext|manga(manag|strict)|(?:get|update)manga|flatmetadata|insertfavorite|custommetadata|editownershipchecks|updateswithrelations|repository|snapshot", "DB-03 DB-06 DB-08 DB-09 DB-10 DB-11 DB-12", "CustomMetadataPolicyTest RestoreConflictPolicyTest"),
    ("Синхронизация и облако", r"sync|webdav|drive|credential", "P-009 SYNC-01 SYNC-02 SYNC-03 SYNC-04 SYNC-05", "SyncExchangeTest SyncHttpIntegrationTest"),
    ("Приватность и авторизация", r"privac|secret|token|auth|oauth|biometric|telemetry|logger|preference.inventory|logcat|logging\.kt|globalexception|crashlog|enhancedfileprinter|loglevel|analytics|discord|tracker|/track/|/login", "P-007 P-008 PRIV-01 PRIV-02", "PrivacyAndSyncTest BackupPreferencePolicyTest"),
    ("Сеть и обновление библиотеки", r"network|http|compare_library_updates|library(update|call|fetch|source|error|workload)|refresh|inflight|accelerator|cooldown|client|interceptor|fetchinterval|updatenotifier|notification", "NET-01 NET-02 P-010 P-011 P-012 P-013", "LibraryWorkloadTest LibrarySourceWorkersTest"),
    ("Идентичность, Радар и перенос", r"ehentaiupdatehelper|titleengine|worktitles|mangatype|radar|migrat|duplicate|bridge|alias|identity|matcher|matching|searchengine|merge|transfer|chapterrecognition|libraryintegrity", "P-014 P-015 P-016 P-017 P-018 P-019 P-020 P-021 P-022 P-023 P-024 RAD-01", "TransferContractsTest RadarDemandTest WorkIdentityIntegrationTest"),
    ("Загрузки и хранилище", r"download|storage|saf/|document|unifile|fileprovider|/disk|/file|archive|rename", "P-026 P-027 P-044", "DownloadRenameJournalTest StorageContractsTest"),
    ("Полки, планировщик, статистика", r"predict|schedul|automatic|library|shelf|shelve|categor|tag|freeze|statistics|/stats/|session|activitybucket|featureaudit|takimiv2", "P-025 P-028 P-029 P-030", "FeatureAuditTest LibraryIntegrityTest TakimiReleasePredictorTest"),
    ("Чтение и графика", r"reader|viewer|cruise|page|image|scan|cover|chapter|marathon|archive|cache|bitmap|banner|render|shader|decoder|epub", "P-031 P-032 P-033 P-034 P-035 P-036 P-037 P-038 P-039 ARCH-01 GPU-01 P-055", "ReaderArchiveTest ReaderControlsTest ScanRenderingTest"),
    ("Расширения, DI и платформа", r"source|extension|bilibili|ehconfigurator|webviewutil|service|domainmodule|inject|androidmanifest|platform|application|r7a_|compat|/di/|/core/|intent|/app\.|worker|job\.kt", "P-040 P-041 P-042 ARCH-02 P-043 P-045 P-047 P-048", "PlatformContractsTest ExtensionMatchingTest"),
    ("Интерфейс и доступность", r"/ui/|/presentation|setting|theme|shortcut|amoled|i18n|/res/|screen|route|navigation|dialog|widget|component|preferences|/view/|color|search", "P-046 P-051 UI-01", "LibrarySettingsTest SettingsSearchRankingTest AmoledColorSchemeTest"),
    ("Профиль нагрузки", r"framecapture|metric|timing|diagnos|benchmark|profile|battery|performance|jank|smoke|device_check", "P-049 P-050 PERF-01", "LibrarySourcePhaseTimingsTest LibraryWorkloadTest"),
    ("Методика и журнал", r"^\.gitignore|test_doubles|run_takimi|shellinterface|tester\.kt|debugcommands|debugfunctions|^audit|\.md$|^scripts/(check_audit|test_audit|report_audit|summarize_test|audit_history)", "P-002 P-052 P-053 P-054", "check_audit_history"),
)


def git(*args):
    return subprocess.check_output(["git", *args], cwd=ROOT, text=True)


def changes(revision):
    """Read every reachable commit, diff merges against their first parent."""
    end = git("rev-parse", "--verify", f"{revision}^{{commit}}").strip()
    subprocess.run(["git", "merge-base", "--is-ancestor", START, end], cwd=ROOT, check=True)
    span = f"{START}..{end}"
    log = git("log", "--reverse", "--topo-order", "--format=%x00%H", "--name-only", "--no-renames",
              "--diff-merges=first-parent", span)
    entries = {}
    for record in log.split("\0")[1:]:
        sha, *paths = record.splitlines()
        entries[sha] = [path for path in paths if path]
    if not entries or set(entries) != set(git("rev-list", span).splitlines()):
        raise ValueError("No history or missing commits")
    return end, entries


def inventory(revision):
    end, entries = changes(revision)
    ids = {p["id"] for p in json.loads(git("show", f"{end}:AUDIT_PROGRESS_V2.json"))["packages"]}
    tests = {Path(p).stem for p in git("ls-tree", "-r", "--name-only", end).splitlines()
             if p.endswith(("Test.kt", ".py"))}
    matches = defaultdict(list)
    paths = {p for files in entries.values() for p in files}
    for label, pattern, packages, checks in RULES:
        if set(packages.split()) - ids or set(checks.split()) - tests:
            raise ValueError(f"Invalid references for {label}")
        for path in paths:
            if re.search(pattern, path, re.I):
                matches[path].append(label)
    missing = paths - matches.keys()
    if missing:
        raise ValueError(f"Unmapped paths ({len(missing)}): {sorted(missing)}")
    groups = defaultdict(list)
    for sha, files in entries.items():
        labels = {tag for path in files for tag in matches[path]}
        for tag in labels or {"Пустая разница"}:
            groups[tag].append(sha)
    return end, entries, paths, groups


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("revision", help="Full candidate SHA or revision")
    parser.add_argument("--list", action="store_true", help="Print full hashes with their path-based groups")
    args = parser.parse_args()
    end, entries, paths, groups = inventory(args.revision)
    if args.list:
        for sha in entries:
            print(sha, " / ".join(name for name, hashes in groups.items() if sha in hashes))
        return
    print(f"От 2.6.3 (исключая её) до `{end}` включительно — {len(entries)} коммитов, {len(paths)} путей, "
          f"без изменений дерева — {len(groups.get('Пустая разница', []))}.")
    print("\n| Область по путям Git | Коммитов | Пакеты для сверки | Опорные проверки |")
    print("|---|---:|---|---|")
    for label, _, packages, checks in RULES:
        print(f"| {label} | {len(groups[label])} | {packages} | {checks} |")


if __name__ == "__main__":
    main()
