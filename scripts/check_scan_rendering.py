"""Validate the instrumentation capture and emit comparable, anonymous per-path data."""
import json
import sys
from pathlib import Path


def quantiles(numbers):
    values = sorted(numbers)
    return [values[(len(values) * q - 1) // 100] for q in (50, 95, 99)] if values else None


def summarize(report):
    width, height = report["width"], report["height"]
    assert (width, height) == (384, 513)
    samples = report["runs"]
    kernel = report["cpuKernelUs"]
    assert len(kernel) == 5 and min(kernel) > 0
    assert len(samples) == 12
    result = {"cpuKernelUs": quantiles(kernel), "pixels": width * height, "modes": {}}
    for mode in ("OFF", "CPU", "AGSL", "EFFECT"):
        rows = [row for row in samples if row["mode"] == mode]
        assert len(rows) == 3
        frames = [frame for r in rows for frame in r["framesNs"]]
        assert all(r["framesNs"] and r["lost"] >= 0 and r["firstUs"] > 0 and r["elapsedUs"] > 0 for r in rows)
        assert all(total > 0 and deadline > 0 for total, deadline, gpu in frames)
        memory = [pair for r in rows for pair in r["memoryKiB"]]
        assert len(memory) == 6 and all(pss > 0 for pss, _ in memory)
        errors = [r["quality"] for r in rows]
        assert all(0 <= e["aboveOne"] <= e["changed"] <= width * height for e in errors)
        assert all(0 <= e["max"] <= 255 for e in errors)
        # If the reference cannot be captured, do not attribute its error to an effect.
        if mode in {"OFF", "CPU"}:
            assert max(e["max"] for e in errors) <= 1, (mode, errors)
        result["modes"][mode] = {
            "frames": len(frames),
            "lost": sum(r["lost"] for r in rows),
            "late": sum(total >= deadline for total, deadline, _ in frames),
            "totalUs": quantiles(total // 1000 for total, _, _ in frames),
            "gpuUs": quantiles(gpu // 1000 for _, _, gpu in frames if gpu >= 0),
            "firstUs": [r["firstUs"] for r in rows],
            "commitsPerSecond": [round(36_000_000 / r["elapsedUs"], 2) for r in rows],
            "pssMaxKiB": max(m[0] for m in memory),
            "graphicsMaxKiB": max(m[1] for m in memory),
            "thermal": [r["thermal"] for r in rows],
            "maxError": max(e["max"] for e in errors),
            "pixelsAboveOne": max(e["aboveOne"] for e in errors),
        }
    viewport = report["zoom2x"]
    assert set(viewport) == {"control", "unfiltered", "shader", "effect", "tiles", "overlap"}
    for error in viewport.values():
        assert 0 <= error["aboveOne"] <= error["changed"] <= width * height
        assert 0 <= error["max"] <= 255
    assert viewport["control"]["max"] <= 1 and viewport["unfiltered"]["aboveOne"] > 0, viewport
    result["zoom2x"] = {k: {"maxError": v["max"], "pixelsAboveOne": v["aboveOne"]} for k, v in viewport.items()}
    return result


if __name__ == "__main__":
    print(json.dumps(summarize(json.loads(Path(sys.argv[1]).read_text())), indent=2))
