"""Check an actual same-region TradePro 2.4 exchange and cancellation on 26.4.1."""
import argparse
import json
import os
from pathlib import Path
import re
import subprocess
import sys

import boot

HERE = Path(__file__).resolve().parent
TRADE = "6eed9646a6b326584f5ed719f298a7ae2a816245ff7c8e1e0877215943970c49"


def run(root, phase, jars, delay, players):
    cmd = boot.BOX + [root, "/lab", "--chdir", "/lab",
                      "--ro-bind", HERE / "stock_players.py", "/test/stock_players.py",
                      "--ro-bind", HERE.parent / "region-tests/client.py", "/test/client.py",
                      "--ro-bind", HERE / "trade_players.py", "/test/players.py",
                      "python3", "-Bu", "/test/players.py", phase] + boot.JAVA
    log = root.parent / (phase + ".log")
    with log.open("xb") as stream:
        result = subprocess.run(cmd, stdout=stream, stderr=subprocess.STDOUT, timeout=175)
    return boot.summarize(log, result.returncode, jars)


def inventory(text):
    # Each probe issues clear with count zero, first diamonds then emeralds, in player order.
    rows = re.findall(r"System chat: (?:Found (\d+) matching item\(s\)|No items were found) on player (FieldTest|RidgeTest)\b", text)
    if [name for _, name in rows] != ["FieldTest", "FieldTest", "RidgeTest", "RidgeTest"]:
        raise ValueError(f"Incomplete or ambiguous inventory observations: {rows}")
    return [int(amount or 0) for amount, _ in rows]


def check(folder, paper=False):
    report = json.loads((folder / "result.json").read_text())
    if (report["minecraft"] != "26.4.1" or report["network"] != "isolated" or report["players"] != 2
            or [j["sha256"] for j in report["plugins"]] != [TRADE]):
        raise ValueError("Wrong build or player fixture")
    observations = {}
    for phase in ("first", "restart"):
        result = report[phase]
        if (not result["ready"] or not result["stopped"] or result["exit"] or result["unsafe_diagnostics"]
                or (not paper and result["workers"] != 4)
                or result["jar_results"]["TradePro"]["status"] != "started"):
            raise ValueError(f"{phase} lifecycle failure")
        log = (folder / (phase + ".log")).read_text()
        if (log.count("[TradePro] TradePro has started successfully!") != 1
                or re.search(r"TaskChain Exception|Thread failed main thread check|Could not pass event|VerifyError|Command exception", log)):
            raise ValueError(f"{phase} startup, command or task failure")
        clients = json.loads((folder / "world-copy" / (phase + "-trade.json")).read_text())
        if set(clients) != {"FieldTest", "RidgeTest"} or any(
                not data["connected"] or data["windows"] != [[1, 5]] for data in clients.values()):
            raise ValueError(f"{phase} missing trade windows or disconnected player")
        before, offered, after = log.partition("RidgeTest issued server command: /trade FieldTest")
        if not offered or "FieldTest issued server command: /trade RidgeTest" not in before:
            raise ValueError("Missing request or acceptance")
        if phase == "restart":
            observations["persisted"] = inventory(before.partition("Teleported FieldTest")[0])
        observations["exchanged" if phase == "first" else "cancelled"] = inventory(after)

    if observations != {"exchanged": [0, 2, 3, 0], "persisted": [0, 2, 3, 0], "cancelled": [3, 0, 0, 2]}:
        raise ValueError(f"Unexpected item transfer, loss or duplication: {observations}")
    return observations


if __name__ == "__main__":
    os.umask(0o077)
    parser = argparse.ArgumentParser(description=__doc__)
    for arg in ("server", "mojang", "eula", "out", "trade"):
        parser.add_argument(arg, type=Path)
    parser.add_argument("--paper", action="store_true")
    args = parser.parse_args()
    if boot.digest(args.trade) != TRADE:
        parser.error("Expected original TradePro 2.4 JAR")
    args.out = args.out.resolve()
    args.region, args.players, args.delay, args.jars = not args.paper, True, 0, [args.trade]
    args.profiles = None
    if args.region:
        sys.path.insert(0, str(HERE.parent / "legacy"))
        from fingerprint import fingerprint
        args.profiles = args.out.with_suffix(".properties")
        with args.profiles.open("x") as profile:
            profile.write("admission.default=strict\nTradePro=owner-and-async:" + fingerprint(args.trade) + "\n")
    boot.main(args, runner=run)
    print("PASS", boot.digest(args.server), check(args.out, args.paper))
