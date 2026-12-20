"""BetonQuest 3.4 on isolated 26.4.1. Inspect persisted objectives, tags and points."""
import argparse
import json
import os
from pathlib import Path
import re
import sqlite3
import subprocess
import sys

import yaml

import boot

HERE = Path(__file__).resolve().parent
PIN = "49d797c17bed13c7ecb7862bbd61ca47c3d5eb49dd566af3859899c5e157d691"
PACKAGE = """objectives:
  visit: "command /labvisit cancel actions:finish,score,reward,announce"
actions:
  finish: "tag add visited"
  score: "point merit 7"
  reward: "give gem:2"
  announce: "notify VisitComplete"
items:
  gem: "simple EMERALD"
"""


def run(root, phase, jars, delay, players):
    folder = root / "plugins/BetonQuest"
    if phase == "first":
        package = folder / "QuestPackages/lab"
        package.mkdir(parents=True)
        (package / "package.yml").write_text(PACKAGE)
    cmd = boot.BOX + [root, "/lab", "--chdir", "/lab",
                      "--ro-bind", HERE / "stock_players.py", "/test/stock_players.py",
                      "--ro-bind", HERE.parent / "region-tests/client.py", "/test/client.py",
                      "--ro-bind", HERE / "quest_players.py", "/test/players.py",
                      "python3", "-Bu", "/test/players.py", phase] + boot.JAVA
    log = root.parent / (phase + ".log")
    with log.open("xb") as stream:
        result = subprocess.run(cmd, stdout=stream, stderr=subprocess.STDOUT, timeout=175)
    report = boot.summarize(log, result.returncode, jars)
    conn = sqlite3.connect((folder / "database.db").as_uri() + "?mode=ro", uri=True)
    try:
        report["database"] = {table: conn.execute("SELECT * FROM betonquest_" + table).fetchall()
                              for table in ("player_profile", "objectives", "tags", "points")}
    finally:
        conn.close()
    return report


PLAYERS = {"FieldTest": "e3205d8c-0507-3edc-a06c-256bd61ad9ae", "RidgeTest": "46574448-61a3-35ed-8642-d4bc95407bd7"}


def verify_database(data, phase):
    earned = list(PLAYERS.values()) if phase == "restart" else [PLAYERS["FieldTest"]]
    expected = {
        "player_profile": [[uid, uid, "default"] for uid in PLAYERS.values()],
        "objectives": [] if phase == "restart" else [[PLAYERS["RidgeTest"], "lab>visit", ""]],
        "tags": [[uid, "lab>visited"] for uid in earned],
        "points": [[uid, "lab>merit", 7] for uid in earned],
    }
    if any(sorted(data[table]) != sorted(rows) for table, rows in expected.items()):
        raise ValueError("Incorrect objective, points or completion state on " + phase)


def check(folder, paper=False):
    report = json.loads((folder / "result.json").read_text())
    if ({p["name"]: p["sha256"] for p in report["plugins"]} != {"BetonQuest": PIN}
            or report["minecraft"] != "26.4.1" or report["network"] != "isolated" or report["players"] != 2):
        raise ValueError("Unexpected quest fixture")
    root = folder / "world-copy"
    package = yaml.safe_load((root / "plugins/BetonQuest/QuestPackages/lab/package.yml").read_text())
    # BetonQuest normalizes the input and records its migration version.
    if package.pop("package", {}) != {"version": "3.4.0-QUEST-9"} or package != yaml.safe_load(PACKAGE):
        raise ValueError("Unexpected quest package")
    evidence = {}
    for phase, winner in (("first", "FieldTest"), ("restart", "RidgeTest")):
        run = report[phase]
        plugin = run["jar_results"]["BetonQuest"]
        if (run["exit"] or not run["ready"] or not run["stopped"] or run["unsafe_diagnostics"]
                or run["workers"] != (None if paper else 4) or plugin["status"] != "started"
                or not plugin["disabled_at_stop"] or plugin["owner_denied"] or plugin["plugin_errors"]
                or plugin["event_or_task_error"] or plugin["lifecycle_error"]):
            raise ValueError("BetonQuest lifecycle or callback failure")
        verify_database(run["database"], phase)
        log = (folder / (phase + ".log")).read_text()
        if (log.count("Objective started!") != (2 if phase == "first" else 0)
                or "4 Actions," not in log or "1 Objective," not in log or "1 Item," not in log
                or "[BetonQuest] Error" in log or "Thread failed main thread check" in log):
            raise ValueError("Invalid quest setup")
        clients = json.loads((root / (phase + "-quest.json")).read_text())
        counts = {}
        for name, x in zip(PLAYERS, (4104.5, 12296.5)):
            p = clients[name]
            if (not p["connected"] or p["position"] != [x, -60, 8.5] or p["windows"] != [[1, 5]]
                    or sum("VisitComplete" in msg for msg in p["messages"]) != int(name == winner)
                    or log.count(name + " issued server command: /labvisit") != (1 if phase == "restart" else 2 * int(name == winner))):
                raise ValueError("Wrong quest interaction for " + name)
            count = re.findall(r"System chat: (No items were found|Found [0-9]+ matching item\(s\)) on player " + name + r"$", log, re.M)
            counts[name] = [0 if v.startswith("No") else int(v.split()[1]) for v in count]
            before = 2 if phase == "restart" and name == "FieldTest" else 0
            if counts[name] != [before, before + 2 * int(name == winner)]:
                raise ValueError("Wrong emerald count for " + name)
        evidence[phase] = counts
    return evidence


if __name__ == "__main__":
    os.umask(0o077)
    parser = argparse.ArgumentParser(description=__doc__)
    for arg in ("server", "mojang", "eula", "out", "plugin"):
        parser.add_argument(arg, type=Path)
    parser.add_argument("--paper", action="store_true")
    args = parser.parse_args()
    if boot.digest(args.plugin) != PIN:
        parser.error("Expected the reviewed BetonQuest build")
    args.out = args.out.resolve()
    args.out.mkdir(mode=0o700)
    args.jars = [args.plugin]
    args.region, args.players, args.delay = not args.paper, True, 0
    args.profiles = None
    if args.region:
        sys.path.insert(0, str(HERE.parent / "legacy"))
        from fingerprint import fingerprint
        args.profiles = args.out / "profile.properties"
        args.profiles.write_text("admission.default=strict\nBetonQuest=owner-and-async:" + fingerprint(args.plugin) + "\n")
    args.out = args.out / "run"
    boot.main(args, runner=run)
    print("PASS BetonQuest", check(args.out, args.paper))
