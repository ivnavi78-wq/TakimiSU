"""Check the historical inventory and list acceptance gaps without starting a build."""
import argparse
from collections import Counter
import subprocess

from report_audit_progress import ROOT, load

BASE = "15610e67e4a13e20f104bc515923ddcdc6a92fdc"
END = "7459f5c970b64d20efa20e79c4181d70af770b36"


def git(*args):
    return subprocess.check_output(["git", *args], cwd=ROOT, text=True).splitlines()


def inventory():
    raw = (ROOT / "audit/legacy-map.md").read_text(encoding="utf-8")
    rows = [line for line in raw.splitlines() if line.startswith("|")][2:]
    return [[cell.strip() for cell in row.strip("|").split("|")] for row in rows]


def validate(rows, history, files, ids):
    if not history or not rows:
        raise ValueError("Empty inventory or Git history")
    order = {sha: i for i, sha in enumerate(history)}
    if len(order) != len(history):
        raise ValueError("Ambiguous Git abbreviations")
    cursor = 0
    for name, first, last, features, paths, refs in rows:
        if not all((name, features, paths, refs)) or order.get(first) != cursor or order.get(last, -1) < cursor:
            raise ValueError(f"Gap, overlap or malformed inventory at {name}, {first}..{last}")
        for path in paths.split():
            if files[path] != 1:
                raise ValueError(f"Missing or ambiguous current source at {name}, {path}")
        if set(refs.split()) - ids:
            raise ValueError(f"Unknown package at {name}, {refs}")
        cursor = order[last] + 1
    if cursor != len(history):
        raise ValueError("Missing end of historical inventory")


def pending(packages, priority):
    # R10 is conditional and independent of the core acceptance decision.
    return [p["id"] for p in packages if p["stage"] != "R10" and p["priority"] == priority and not p["coverage"]["C"]]


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--require-acceptance", action="store_true", help="Fail if core acceptance remains open")
    args = parser.parse_args()
    packages = load()["packages"]
    rows = inventory()
    history = [sha[:9] for sha in git("rev-list", "--reverse", f"{BASE}..{END}")]
    tracked = git("ls-files", "app/src/main/", ".github/workflows/")
    anchors = {path for row in rows for path in row[4].split()}
    files = Counter(path for path in anchors for name in tracked if name.endswith("/" + path))
    validate(rows, history, files, {p["id"] for p in packages})
    print(f"Verified {len(history)} historical commits in {len(rows)} contiguous groups")
    blocked = False
    for priority in sorted({p["priority"] for p in packages}):
        open_ids = pending(packages, priority)
        blocked |= bool(open_ids)
        print(f"Core {priority} awaiting acceptance ({len(open_ids)}) {' '.join(open_ids)}")
    if args.require_acceptance and blocked:
        raise SystemExit("Core acceptance incomplete")


if __name__ == "__main__":
    main()
