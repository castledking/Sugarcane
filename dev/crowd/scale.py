#!/usr/bin/env python3
"""Which parts of a region's tick grow faster than the number of players. For a result of crowd.py --profile with several sizes."""
import argparse
from concurrent.futures import ThreadPoolExecutor
import json
import math
from pathlib import Path
import re
import subprocess
import tempfile

HERE = Path(__file__).resolve().parent


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("result", type=Path, help="a folder like <out>/1-<name>")
    parser.add_argument("scene")
    parser.add_argument("--rows", type=int, default=45)
    parser.add_argument("--least", type=float, default=.2, help="leave out what takes fewer milliseconds than this with the most players")
    parser.add_argument("--match", default="", help="only methods that this expression finds")
    parser.add_argument("--self", action="store_true", help="only the time in the method itself, not in what it calls")
    args = parser.parse_args()
    cost = {}
    for step in json.loads((args.result / "result.json").read_text())["steps"]:
        rows = step["server"]
        if step["scene"] == args.scene and rows:
            cpu = sum(sum(v for k, v in r["threads"].items() if "Region" in k) * r["seconds"] for r in rows)
            cost[step["size"]] = 1000 * cpu / sum(r["ticks"] for r in rows)
    with tempfile.TemporaryDirectory() as classes, ThreadPoolExecutor(4) as pool:
        subprocess.run(["javac", "-d", classes, HERE / "Samples.java"], check=True)
        read = lambda size: subprocess.run(["java", "-cp", classes, "Samples", args.result / f"{args.scene}-{size}.jfr"], check=True, capture_output=True, text=True).stdout
        samples = dict(zip(sorted(cost), pool.map(read, sorted(cost))))
    table = {}
    for size, text in samples.items():
        total, *lines = text.splitlines()
        for line in lines:
            name, alone, within = line.split("\t")
            table.setdefault(name, {})[size] = int(alone if args.self else within) / int(total) * cost[size]
    sizes = sorted(cost)
    first, last = sizes[-3 if len(sizes) > 2 else 0], sizes[-1]
    print(f"{'ms of CPU per tick':>60}", *(f"{size:>8}" for size in sizes), "   grows by players to the power of")
    print(f"{'everything':>60}", *(f"{cost[size]:8.2f}" for size in sizes), f"{math.log(cost[last] / cost[first]) / math.log(last / first):8.1f}")
    rows = sorted(((ms.get(last, 0), name, ms) for name, ms in table.items() if ms.get(last, 0) >= args.least and re.search(args.match, name)), reverse=True)
    for most, name, ms in rows[:args.rows]:
        power = f"{math.log(most / ms[first]) / math.log(last / first):8.1f}" if ms.get(first) else "       -"
        print(f"{name[-60:]:>60}", *(f"{ms.get(size, 0):8.2f}" for size in sizes), power)


if __name__ == "__main__":
    main()
