"""Read the canonical v2 audit ledger; no user data, network, or third-party dependencies."""
import json
from collections import Counter
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
PHASES = ("audit", "implementation", "tests", "ci", "integration", "acceptance")
WEIGHTS = {"open": 0, "partial": 0.5, "done": 1}


def load():
    data = json.loads((ROOT / "AUDIT_PROGRESS_V2.json").read_text(encoding="utf-8"))
    assert data["schema_version"] == 2 and tuple(data["phases"]) == PHASES
    assert data["scoring"]["states"] == WEIGHTS
    packages = data["packages"]
    assert packages and len({p["id"] for p in packages}) == len(packages)
    for package in packages:
        assert set(package["phases"]) == set(PHASES), package["id"]
        assert package["detail"] in {"legacy_seed", "specific_tasks"}
        for phase in PHASES:
            tasks = package["phases"][phase]
            assert tasks and len({t["task"] for t in tasks}) == len(tasks), (package["id"], phase)
            for task in tasks:
                assert task["state"] in WEIGHTS and task["task"].strip()
                if task["state"] != "open":
                    assert task.get("evidence", "").strip(), (package["id"], phase, task["task"])
        assert set(package["coverage"]) == set("AIVC")
        assert all(v in (0, 1) for v in package["coverage"].values())
        if package["coverage"]["C"]:
            assert all(t["state"] == "done" for tasks in package["phases"].values() for t in tasks)
    return data


def phase_score(package, phase):
    tasks = package["phases"][phase]
    return sum(WEIGHTS[t["state"]] for t in tasks) / len(tasks)


def package_score(package):
    return sum(phase_score(package, phase) for phase in PHASES) / len(PHASES)


def report(label, packages):
    count = len(packages)
    if not count:
        return
    score = sum(package_score(p) for p in packages) / count
    totals = {key: sum(p["coverage"][key] for p in packages) for key in "AIVC"}
    print(f"{label}: tracked milestone score {score:.1%}; "
          + ", ".join(f"{key}={value}/{count}" for key, value in totals.items()))


def main():
    data = load()
    packages = data["packages"]
    print(data["snapshot"])
    print("Equal package and phase weights; partial=0.5; evidence score, not time-to-release.")
    report("Full plan", packages)
    report("Core (excludes conditional post-audit R10)", [p for p in packages if p["stage"] != "R10"])
    for stage in dict.fromkeys(p["stage"] for p in packages):
        report(stage, [p for p in packages if p["stage"] == stage])
    print("Phase scores:")
    for phase in PHASES:
        print(f"  {phase}: {sum(phase_score(p, phase) for p in packages) / len(packages):.1%}")
    detailed = [p for p in packages if p["detail"] == "specific_tasks"]
    counts = Counter(t["state"] for p in detailed for tasks in p["phases"].values() for t in tasks)
    print(f"Detailed decomposition: {len(detailed)}/{len(packages)} packages; {dict(counts)}")
    print("Legacy seeds are not fully decomposed. Integration and final acceptance require explicit evidence.")


if __name__ == "__main__":
    main()
