"""Locate test contract usages before changing interfaces; no source lines or user data in output.

Run from any working directory in a checked-out repository:
  python3 scripts/inventory_test_doubles.py CustomMangaRepository SyncService
With no arguments, report likely anonymous implementations, mocks and named fakes.
This is a lexical preflight, not a Kotlin parser or proof of complete coverage.
"""
import argparse
import re
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
SOURCE_SETS = {"test", "androidTest", "commonTest", "jvmTest", "testFixtures", "androidUnitTest"}
CANDIDATE = re.compile(
    r"\bobject\s*:\s*|\b(?:mockk|spyk|mockkClass|mockkObject|mockkStatic)\s*(?:<|\()"
    r"|\b(?:class|object)\s+\w*(?:Fake|Stub|Mock|TestDouble)\w*"
)


def test_sources(root):
    for path in sorted(root.rglob("*")):
        if path.suffix not in {".kt", ".java"} or not path.is_file():
            continue
        parts = path.relative_to(root).parts
        if any(part in {".git", ".gradle", "build", "node_modules"} for part in parts):
            continue
        if any(a == "src" and b in SOURCE_SETS for a, b in zip(parts, parts[1:])):
            yield path


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("symbols", nargs="*", help="Exact contract names, e.g. SyncService")
    args = parser.parse_args()
    pattern = re.compile(r"\b(?:" + "|".join(re.escape(s) for s in args.symbols) + r")\b") if args.symbols else CANDIDATE
    files = list(test_sources(ROOT))
    total = matched = 0
    for path in files:
        matches = []
        for number, line in enumerate(path.read_text(encoding="utf-8").splitlines(), 1):
            if pattern.search(line):
                matches.append(number)
        if matches:
            matched += 1
            total += len(matches)
            print(f"{path.relative_to(ROOT)}: {','.join(map(str, matches))}")
    print(f"Scanned {len(files)} test sources; {matched} candidate files; {total} matching lines.")
    print("Inspect full declarations, imports, DI and call sites; compilation remains required.")


if __name__ == "__main__":
    main()
