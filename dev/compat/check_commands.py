"""Offline Skript + InvSee++ test. Requires the four original plugin JARs."""
import argparse
import json
import os
from pathlib import Path
import re
import subprocess

import boot

HERE = Path(__file__).resolve().parent
SCRIPT = """command /canetest:
    trigger:
        send "Sugarcane script online" to player
        give 2 diamonds to player
"""
PLUGINS = {"Skript", "InvSeePlusPlus", "InvSeePlusPlus_Clear", "InvSeePlusPlus_Give"}


def run(root, phase, jars, delay, players):
    if {row["name"] for row in jars} != PLUGINS:
        raise ValueError("Provide Skript, InvSee++ and the Clear and Give addons")
    if phase == "first":
        script = root / "plugins/Skript/scripts/sugar.sk"
        script.parent.mkdir(parents=True)
        script.write_text(SCRIPT)
    cmd = boot.BOX + [root, "/lab", "--chdir", "/lab",
                      "--ro-bind", HERE / "stock_players.py", "/test/stock_players.py",
                      "--ro-bind", HERE.parent / "region-tests/client.py", "/test/client.py",
                      "--ro-bind", HERE / "command_players.py", "/test/players.py",
                      "python3", "-Bu", "/test/players.py", phase] + boot.JAVA
    log = root.parent / (phase + ".log")
    with log.open("xb") as out:
        completed = subprocess.run(cmd, stdout=out, stderr=subprocess.STDOUT, timeout=170)
    return boot.summarize(log, completed.returncode, jars)


def check(folder):
    report = json.loads((folder / "result.json").read_text())
    for phase in ("first", "restart"):
        run = report[phase]
        if (not run["ready"] or not run["stopped"] or run["exit"] or run["workers"] != 4
                or run["unsafe_diagnostics"] or set(run["jar_results"]) != PLUGINS
                or any(row["status"] != "started" for row in run["jar_results"].values())):
            raise ValueError(f"{phase} lifecycle failure")
        log = (folder / (phase + ".log")).read_text(errors="replace")
        if re.search(r"ERROR\]|Command exception|Thread failed main thread check|denied \(|Could not save inventory", log):
            raise ValueError(f"{phase} plugin or owner failure")
        data = json.loads((folder / "world-copy" / (phase + "-commands.json")).read_text())
        if (data["windows"] != [[[1, 5], [2, 2]], []]
                or abs(data["positions"][0][0] - data["positions"][1][0]) < 8191):
            raise ValueError(f"{phase} unexpected windows or player positions")
        for name in ("FieldTest", "RidgeTest"):
            if ("Sugarcane script online" not in str(data["messages"][name])
                    or f"Found 2 matching item(s) on player {name}" not in log):
                raise ValueError(f"{phase} script failed for {name}")
        for cmd, feedback in [("invgive RidgeTest diamond 3", "DIAMOND x 3"),
                              ("invclear RidgeTest diamond", "Removed all DIAMOND"),
                              ("endergive RidgeTest gold_ingot 2", "GOLD_INGOT x 2"),
                              ("enderclear RidgeTest gold_ingot", "Removed all GOLD_INGOT")]:
            if feedback not in str(data["messages"][cmd]):
                raise ValueError(f"{phase} missing feedback for {cmd}")
        before, marker, after = log.partition("Found 3 matching item(s) on player RidgeTest")
        empty = "No items were found on player RidgeTest"
        if not marker or empty not in after:
            raise ValueError(f"{phase} did not observe give and clear")
        if phase == "restart":
            initial = before.split("FieldTest issued server command: /canetest")[0]
            if empty not in initial or "Found 2 matching item(s) on player RidgeTest" not in initial:
                raise ValueError("Unexpected inventory after restart")


if __name__ == "__main__":
    os.umask(0o077)
    parser = argparse.ArgumentParser(description=__doc__)
    for arg in ("server", "mojang", "eula", "out"):
        parser.add_argument(arg, type=Path)
    parser.add_argument("jars", type=Path, nargs=4)
    args = parser.parse_args()
    args.out = args.out.resolve()
    args.region, args.players, args.delay = True, True, 0
    args.profiles = args.out.with_suffix(".properties")
    # Do not overwrite an operator profile. Create a new, private manifest for this trial.
    with args.profiles.open("x") as profile:
        import sys
        sys.path.insert(0, str(HERE.parent / "legacy"))
        from fingerprint import fingerprint
        skript = next(p for p in args.jars if boot.describe(p)["name"] == "Skript")
        profile.write("admission.default=auto\nSkript=owner-and-async:" + fingerprint(skript) + "\n")
    boot.main(args, runner=run)
    check(args.out)
    print("PASS", boot.digest(args.server))
