#!/usr/bin/env python3
"""Summarize Gradle JUnit XML; distinguish case durations from build wall time."""
import argparse
import collections
import json
import math
from pathlib import Path
import xml.etree.ElementTree as ET

MODULES = ("domain", "core/common", "app")


def summarize(root):
    modules = {}
    classes = collections.defaultdict(lambda: {"cases": 0, "seconds": 0.0})
    for module in MODULES:
        files = sorted((root / module / "build/test-results/testDebugUnitTest").glob("TEST-*.xml"))
        totals = dict(files=len(files), cases=0, passed=0, skipped=0, failed=0, errors=0, case_seconds=0.0, suite_seconds=0.0)
        for path in files:
            suite = ET.parse(path).getroot()
            suite_elapsed = float(suite.get("time", "0"))
            if not math.isfinite(suite_elapsed) or suite_elapsed < 0:
                raise ValueError(f"Invalid suite duration: {path}")
            totals["suite_seconds"] += suite_elapsed
            for case in suite.iter("testcase"):
                elapsed = float(case.get("time", "0"))
                if not math.isfinite(elapsed) or elapsed < 0:
                    raise ValueError(f"Invalid case duration: {path}")
                totals["cases"] += 1
                totals["case_seconds"] += elapsed
                outcome = next((key for tag, key in (("error", "errors"), ("failure", "failed"), ("skipped", "skipped")) if case.find(tag) is not None), "passed")
                totals[outcome] += 1
                group = classes[(module, case.get("classname", suite.get("name", "unknown")))]
                group["cases"] += 1
                group["seconds"] += elapsed
        for key in ("case_seconds", "suite_seconds"):
            totals[key] = round(totals[key], 6)
        modules[module] = totals
    ranked = sorted((dict(module=m, class_name=c, **v) for (m, c), v in classes.items()), key=lambda x: (-x["seconds"], x["module"], x["class_name"]))
    for item in ranked:
        item["seconds"] = round(item["seconds"], 6)
    totals = {key: round(sum(module[key] for module in modules.values()), 6) for key in next(iter(modules.values()))}
    return {"modules": modules, "totals": totals, "classes_by_case_seconds": ranked, "complete_modules": all(v["passed"] > 0 for v in modules.values())}


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--root", type=Path, default=Path(__file__).resolve().parents[1])
    parser.add_argument("--require-all", action="store_true", help="Fail if any module has no passing cases or any case failed")
    args = parser.parse_args()
    result = summarize(args.root)
    print(json.dumps(result, indent=2))
    if args.require_all and (not result["complete_modules"] or any(v["failed"] or v["errors"] for v in result["modules"].values())):
        return 1
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
