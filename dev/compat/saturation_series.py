"""Saturation series: external observer clocks at 100..3200 (doubling) across
server jars in concentrated and distributed layouts.

Each (jar, layout) series stops after the first run whose sustained average
tick rate (gametime ticks elapsed / wall seconds over the 20 s window) falls
below 15 TPS, or whose run fails (build/boot overload is recorded as a
failure, never converted into a number). Missing higher counts are untested,
not zero.

Usage: saturation_series.py <out-root> <label=jar>...
Writes <out-root>/saturation.json with one record per attempted run.
"""
import json
import os
import subprocess
import sys
import time
from pathlib import Path

HERE = Path(__file__).resolve().parent
COUNTS = (100, 200, 400, 800, 1600, 3200)
STOP_TPS = 15.0


def run_one(jar, workdir, label, count, layout):
    env = dict(os.environ, EXT_SCENARIO="clocks", EXT_CLOCKS=str(count), EXT_LAYOUT=layout)
    started = time.time()
    proc = subprocess.run(
        [sys.executable, "-Bu", str(HERE / "external_bench.py"), str(jar), str(workdir), label],
        env=env, capture_output=True, text=True, timeout=1800)
    record = {"label": label, "jar": Path(jar).name, "clocks": count, "layout": layout,
              "run_wall_seconds": round(time.time() - started, 1), "status": "failed",
              "avg_tps_window": None, "result": None,
              "failure": (proc.stdout + proc.stderr)[-400:] if proc.returncode else None}
    result_path = workdir / "result.json"
    if proc.returncode == 0 and result_path.exists():
        result = json.loads(result_path.read_text())
        record["result"] = result
        elapsed, wall = result.get("gametime_ticks_elapsed"), result.get("wall_seconds")
        if elapsed is not None and wall:
            record["avg_tps_window"] = round(elapsed / wall, 2)
        record["status"] = "valid" if result.get("validity", {}).get("status") == "valid" else "invalid-fixture"
    return record


def main():
    out = Path(sys.argv[1]).resolve()
    pairs = [arg.split("=", 1) for arg in sys.argv[2:]]
    out.mkdir(parents=True, exist_ok=True)
    records = []
    summary_path = out / "saturation.json"
    for label, jar in pairs:
        for layout in ("concentrated", "distributed"):
            for count in COUNTS:
                workdir = out / f"{label}-{layout}-{count}"
                record = run_one(jar, workdir, f"{label}-{layout}-{count}", count, layout)
                records.append(record)
                summary_path.write_text(json.dumps(records, indent=2) + "\n")
                # Keep result.json + log; drop the disposable world payload.
                world = workdir / "world"
                if world.exists():
                    subprocess.run(["rm", "-rf", str(world)])
                print(json.dumps({k: record.get(k) for k in
                                  ("label", "layout", "clocks", "status", "avg_tps_window")}), flush=True)
                if record["status"] == "failed":
                    break
                if record["avg_tps_window"] is not None and record["avg_tps_window"] < STOP_TPS:
                    break
    print("SATURATION_DONE", flush=True)


if __name__ == "__main__":
    main()
