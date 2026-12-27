#!/usr/bin/env python3
"""Сверка исходников P-005 по объектам Git. Не открывает рабочие файлы и данные приложения."""
import argparse
import collections
import json
import pathlib
import re
import subprocess
import sys

REVISION = "HEAD"
EXCLUDED = {
    "edits.json": "DB-11", "edits.json.restore": "DB-11", "edits.json.owner": "DB-11",
    "takimisu_migration_journal.json": "migration-journal", "<uuid>.progress": "BK-03",
}
NOT_STORES = {"takimisu_backup_v3.json", "takimisu-diagnostics.json", "client_secrets.json"}
NON_JSON_ATOMIC = {"DownloadCache", "LibraryUpdateSelectionStore", "MemAutoFlushingLookupTable"}
EXPECTED = {
    "category_rules": "TakimiCategoryRuleEngine", "library_audit": "TakimiLibraryAudit",
    "marathon_queue": "TakimiMarathonStore", "chapter_bridge": "TakimiChapterBridgeStore",
    "page_bookmarks": "TakimiPageBookmarkStore", "scanlator_pins": "TakimiScanlatorPinStore",
    "banner_hashes": "TakimiBannerFilterStore", "download_rename_journal": "DownloadRenameJournal",
    "smart_ahead_state": "SmartAheadDownloadPlanner", "release_predictor_cache": "TakimiReleasePredictor",
    "radar_source_health": "RadarSourceHealth", "radar_cache": "SourceRadar",
}
FAILURE_SAMPLES = {"category_rules", "chapter_bridge", "library_audit", "radar_cache", "smart_ahead_state"}
EXPECTED = {"takimisu_" + k + ".json": v for k, v in EXPECTED.items()}


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--repo", default=".")
    parser.add_argument("--revision", default=REVISION)
    parser.add_argument("--json", action="store_true")
    args = parser.parse_args()
    git = ["git", "-C", args.repo]
    rev = subprocess.check_output(git + ["rev-parse", "--verify", "--end-of-options",
                                         args.revision + "^{commit}"], text=True).strip()
    files = subprocess.check_output(git + ["ls-tree", "-rz", "--name-only", rev]).decode().split("\0")
    source = [p for p in files if re.search(r"/src/(main|commonMain|androidMain)/.*\.(kt|java)$", p)]
    android = [p for p in files if "/src/androidTest/" in p and p.endswith((".kt", ".java"))]
    records = []
    warnings = []
    numbered = collections.Counter()
    samples = set()
    recovery = set()
    with subprocess.Popen(git + ["cat-file", "--batch"], stdin=subprocess.PIPE, stdout=subprocess.PIPE) as proc:
        for path in source + android:
            proc.stdin.write((rev + ":" + path + "\n").encode())
            proc.stdin.flush()
            header = proc.stdout.readline().split()
            if len(header) != 3 or header[1] != b"blob":
                raise ValueError(path)
            text = proc.stdout.read(int(header[2])).decode()
            if proc.stdout.read(1) != b"\n":
                raise ValueError(path)
            if "/src/androidTest/" in path:
                if path.endswith("/JsonStoreRecoveryTest.kt"):
                    recovery.update(re.findall(r'Store\("([a-z_]+)"', text))
                    recovery.update(re.findall(r'"([a-z_]+)" to \{', text))
                for k in re.findall(r'failWrite\("([a-z_]+)"\)', text):
                    if "takimisu_" + k + ".json" in EXPECTED:
                        samples.add(k)
                continue
            owner = pathlib.PurePosixPath(path).stem
            atomic = bool(re.search(r"\bAtomicFile\(", text))
            names = sorted(set(re.findall(r'"([\w-]+\.json)"', text)))
            if owner == "EditRestoreJournal" and atomic and 'base.path + ".restore"' in text:
                names.append("edits.json.restore")
            if owner == "EditRestoreJournal" and atomic and 'base.path + ".owner"' in text:
                names.append("edits.json.owner")
            if owner == "RestoreInputStore" and 'AtomicFile(File(directory, "$id.progress"))' in text:
                names.append("<uuid>.progress")
            if owner == "RestoreCheckpoint" and not all(k in text for k in (
                "file.openRead()", "file.writeVerified(", "Json.decodeFromString", "Json.encodeToString",
            )):
                warnings.append("Проверить восстановление контрольных точек " + path)
            if atomic and not names and owner not in NON_JSON_ATOMIC:
                warnings.append("Проверить AtomicFile без явного имени JSON " + path)
            for name in names:
                numbered[name] += 1
                if name in NOT_STORES:
                    continue
                if name in EXCLUDED:
                    kind = EXCLUDED[name]
                else:
                    kind = "P-005"
                    if EXPECTED.get(name) != owner:
                        warnings.append("Проверить имя и владельца " + name + " " + path)

                def line(pattern):
                    match = re.search(pattern, text)
                    return text.count("\n", 0, match.start()) + 1 if match else None

                direct = line(r"VerifiedPayloadWriter\.write\(")
                via = line(r"\.writeVerified\(")
                read = line(r"\.readFully\(")
                writer = "VerifiedPayloadWriter" if direct else "writeVerified" if via else None
                if kind == "P-005" and (not via or direct):
                    warnings.append("Проверить способ записи " + path)
                if kind == "P-005" and not all((atomic, read, writer, "encodeToString" in text,
                                                "decodeFromString" in text, ".filesDir" in text)):
                    warnings.append("Изменился путь чтения или записи " + path)
                records.append({"scope": kind, "name": name, "path": path, "readFully": read,
                                "writer": writer, "write": direct or via,
                                "bak_literal": '".bak"' in text, "new_literal": '".new"' in text})
        proc.stdin.close()
        if proc.wait():
            raise RuntimeError("git cat-file")
    for key in sorted(set(EXPECTED) | set(EXCLUDED)):
        if numbered[key] != 1:
            warnings.append(f"{key} найден в {numbered[key]} файлах")
    matrix = {"takimisu_" + k + ".json" for k in recovery}
    if matrix != set(EXPECTED):
        warnings.append("Проверить охват JsonStoreRecoveryTest " + str(sorted(matrix ^ set(EXPECTED))))
    if samples != FAILURE_SAMPLES:
        warnings.append("Изменился список failWrite " + str(sorted(samples ^ FAILURE_SAMPLES)))
    totals = collections.Counter(r["scope"] for r in records)
    publication = collections.Counter(r["writer"] for r in records if r["scope"] == "P-005")
    result = dict(revision=rev, production_sources=len(source), android_test_sources=len(android),
                  stores=records, totals=totals, writers=publication, failWrite_literals=sorted(samples),
                  recovery_matrix=sorted(recovery), warnings=warnings)
    if args.json:
        print(json.dumps(result, ensure_ascii=False, indent=2))
    else:
        print(rev, "production", len(source), "androidTest", len(android))
        for row in sorted(records, key=lambda it: it["name"]):
            print(row["scope"], row["name"], row["path"], row["readFully"], row["writer"], row["write"], sep="\t")
        print(dict(totals), dict(publication), "failWrite()", sorted(samples))
        print("JsonStoreRecoveryTest", len(recovery), "stores")
        for warning in warnings:
            print(warning, file=sys.stderr)
    return int(bool(warnings))


if __name__ == "__main__":
    sys.exit(main())
