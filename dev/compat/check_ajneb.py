"""Test the stock PlayerKits2 food kit and Codex discovery data on two owners."""
import argparse
from functools import partial
import gzip
import json
import os
from pathlib import Path
import re
import struct
import subprocess
import sys

import yaml

import boot
from client import java_uuid

HERE = Path(__file__).resolve().parent
PINS = {"PlayerKits2": "cf67424aeb234643fb500f5857c060f74d429b0fbf9ab484021ccf27d70104f2",
        "Codex": "be803e301e90f0313a92b59f1d74c0b75887492e8d2d0c80221226d423938aae"}


def run(root, phase, jars, delay, players, *, xp):
    if phase == "first" and xp:
        with (root / "config/sugarcane-legacy.properties").open("a") as props:
            props.write("bridge.codex-xp=true\n")
    cmd = boot.BOX + [root, "/lab", "--chdir", "/lab",
                      "--ro-bind", HERE / "stock_players.py", "/test/stock_players.py",
                      "--ro-bind", HERE.parent / "region-tests/client.py", "/test/client.py",
                      "--ro-bind", HERE / "trade_players.py", "/test/trade_players.py",
                      "--ro-bind", HERE / "ajneb_players.py", "/test/players.py",
                      "python3", "-Bu", "/test/players.py", phase] + boot.JAVA
    log = root.parent / (phase + ".log")
    with log.open("xb") as stream:
        result = subprocess.run(cmd, stdout=stream, stderr=subprocess.STDOUT, timeout=175)
    observation = boot.summarize(log, result.returncode, jars)
    observation["saved"] = saved(root)
    config = root / "config/sugarcane-legacy.properties"
    observation["codex_xp"] = config.exists() and "bridge.codex-xp=true" in config.read_text().splitlines()
    if observation["codex_xp"] != xp:
        raise ValueError("Unexpected Codex XP configuration")
    return observation


def xp_total(raw):
    # A unique TAG_Int named XpTotal in these synthetic player files.
    tag = b"\x03\x00\x07XpTotal"
    if raw.count(tag) != 1:
        raise ValueError("Missing or ambiguous saved experience")
    return struct.unpack_from(">i", raw, raw.index(tag) + len(tag))[0]


def saved(root):
    players = {}
    for name in ("FieldTest", "RidgeTest"):
        uid = str(java_uuid(("OfflinePlayer:" + name).encode()))
        raw = gzip.decompress((root / "world/players/data" / (uid + ".dat")).read_bytes())
        plugins = root / "plugins"
        kit = yaml.safe_load((plugins / "PlayerKits2/players" / (uid + ".yml")).read_text())
        codex = yaml.safe_load((plugins / "Codex/players" / (uid + ".yml")).read_text())
        if kit["name"] != name or codex["name"] != name:
            raise ValueError("Wrong player data")
        players[name] = dict(xp=xp_total(raw), cooldown=kit["kits"]["food"]["cooldown"],
                             history=codex["categories"]["history"])
    return players


def inventory(text):
    # Each probe issues clear with count zero, first beef then chicken, in player order.
    rows = re.findall(r"System chat: (?:Found (\d+) matching item\(s\)|No items were found) on player (FieldTest|RidgeTest)\b", text)
    if [name for _, name in rows] != ["FieldTest", "FieldTest", "RidgeTest", "RidgeTest"]:
        raise ValueError(f"Incomplete or ambiguous inventory observations: {rows}")
    return [int(amount or 0) for amount, _ in rows]


def check(folder):
    report = json.loads((folder / "result.json").read_text())
    if (report["network"] != "isolated" or report["players"] != 2 or report["minecraft"] != "26.4.1"
            or {j["name"]: j["sha256"] for j in report["plugins"]} != PINS):
        raise ValueError("Unexpected server or plugins")
    for phase in ("first", "restart"):
        result = report[phase]
        log = (folder / (phase + ".log")).read_text()
        if (result["workers"] != 4 or result["exit"] or result["unsafe_diagnostics"] or not result["ready"]
                or not result["stopped"] or set(result["jar_results"]) != set(PINS)
                or any(row["status"] != "started" for row in result["jar_results"].values())
                or re.search(r"Could not pass event|generated an exception|denied \(|ConcurrentModificationException|"
                             r"IndexOutOfBoundsException|\[\d+:\d+:\d+ ERROR\]", log)):
            raise ValueError(phase + " lifecycle or callback failed")
        before, _, after = log.partition("issued server command: /playerkits2:kit")
        if inventory(before) != [0 if phase == "first" else 5] * 4 or inventory(after) != [5] * 4:
            raise ValueError(phase + " missing or duplicated food")
        clients = json.loads((folder / "world-copy" / (phase + "-ajneb.json")).read_text())
        for name, x in (("FieldTest", 4104.5), ("RidgeTest", 12296.5)):
            player = clients[name]
            messages = " ".join(text for _, text in player["messages"])
            if (not player["connected"] or player["positions"][-1] != [x, -60, 8.5]
                    or [kind for _, kind in player["windows"]] != ([5] if phase == "first" else []) + [5, 4, 4] * 2
                    or [size for _, menu, size in player["actions"] if menu] != [90, 81, 90, 81]
                    or messages.count("to claim this kit again") != (1 if phase == "first" else 2)
                    or log.count(f"{name} issued server command: /codex:codex unlock {name} history irium_attack_on_kryngel false") != 1):
                raise ValueError(phase + " missing menu, cooldown or discovery action for " + name)
            state = result["saved"][name]
            if (state["xp"] != 50 or not state["history"]["completed"] or state["cooldown"] <= 0
                    or [s.split(";")[0] for s in state["history"]["discoveries"]] != ["irium_attack_on_kryngel"]
                    or state != report["first"]["saved"][name]):
                raise ValueError(phase + " reward or persistence failure for " + name)


if __name__ == "__main__":
    os.umask(0o077)
    parser = argparse.ArgumentParser(description=__doc__)
    for arg in ("server", "mojang", "eula", "out", "kits", "codex"):
        parser.add_argument(arg, type=lambda value: Path(value).resolve())
    controls = parser.add_mutually_exclusive_group()
    controls.add_argument("--paper", action="store_true")
    controls.add_argument("--stock-reward", action="store_true", help="Verify that unbridged console dispatch still fails")
    args = parser.parse_args()
    args.region, args.players, args.delay, args.jars = not args.paper, True, 0, [args.kits, args.codex]
    if [boot.digest(jar) for jar in args.jars] != list(PINS.values()):
        parser.error("Expected original PlayerKits2 1.25.2 and Codex 2.13.2")
    args.profiles = None
    if args.region:
        sys.path.insert(0, str(HERE.parent / "legacy"))
        from fingerprint import fingerprint
        args.profiles = args.out.with_suffix(".properties")
        with args.profiles.open("x") as profile:
            profile.write("admission.default=strict\n")
            for name, path in zip(PINS, args.jars):
                profile.write(name + "=owner-and-async:" + fingerprint(path) + "\n")
    boot.main(args, runner=partial(run, xp=args.region and not args.stock_reward))
    if args.region and not args.stock_reward:
        check(args.out)
        print("PASS kit contents, cooldown, Codex unlock, XP, menu closes and restart")
    else:
        log = (args.out / "first.log").read_text()
        reason = "Incorrect argument for command at position 3: xp" if args.paper else "Dispatching command async"
        report = json.loads((args.out / "result.json").read_text())
        if (reason not in log or log.count("Command exception: /codex:codex unlock") != 2
                or any(state["xp"] for phase in ("first", "restart") for state in report[phase]["saved"].values())):
            raise ValueError("Unexpected control result")
        print("Control reproduced the stock reward failure with zero saved XP")
