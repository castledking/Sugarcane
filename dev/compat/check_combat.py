"""Compare two 26.3 sword hits on both sides of a server restart."""
import argparse
import json
import math
from pathlib import Path
import re
import subprocess

import boot

HERE = Path(__file__).resolve().parent
JAR = "b1dccb81c147be7342ac838a5dd36396af5cec9df30ec726872623f067ee988c"
RULE = "OldCombatMechanics=owner-and-async:5e7614b4001ba851e7101e89209cd78ad29e78de3bbf95aa48ef845a7a2f0b7a"


def run(root, phase, jars, delay, players):
    cmd = boot.BOX[:-1] + ["--hostname", "localhost", boot.BOX[-1], root, "/lab", "--chdir", "/lab",
                           "--ro-bind", HERE / "stock_players.py", "/test/stock_players.py",
                           "--ro-bind", HERE.parent / "region-tests/client.py", "/test/client.py",
                           "--ro-bind", HERE / "combat_players.py", "/test/players.py",
                           "python3", "-Bu", "/test/players.py", phase] + boot.JAVA
    log = root.parent / (phase + ".log")
    with log.open("xb") as stream:
        result = subprocess.run(cmd, stdout=stream, stderr=subprocess.STDOUT, timeout=175)
    return boot.summarize(log, result.returncode, jars)


def damage(sequence):
    # Natural regeneration can occur in the same sample window. Count every downward step.
    if not sequence or any(not 0 < hp <= 20 for hp in sequence):
        raise ValueError("Invalid health")
    drops = [old - new for old, new in zip(sequence, sequence[1:]) if new < old]
    if len(drops) != 1:
        raise ValueError("Expected exactly one hit")
    return drops[0]


def verify_actions(sample, log):
    players = sample["players"]
    if len(players) != 2 or players[0]["entity"] == players[1]["entity"]:
        raise ValueError("Missing opponent")
    for player, name, x in zip(players, ("FieldTest", "RidgeTest"), (4104.5, 4106.5)):
        if (player["name"] != name or player["protocol"] != 777 or not player["connected"]
                or player["position"] != [x, -60., 8.5]):
            raise ValueError("Invalid client or location")
        speeds = re.findall(rf"attribute Attack Speed for entity {name} is ([0-9.]+)", log)
        if len(speeds) != 1 or not math.isclose(float(speeds[0]), 37.6, abs_tol=.0001):
            raise ValueError("Missing old attack speed")
        if name + ' has the following entity data: {id: "minecraft:diamond_sword", count: 1}' not in log:
            raise ValueError("Missing weapon")
    inventories = [line for line in log.splitlines() if "RidgeTest has the following entity data: [" in line]
    if len(inventories) != 2 or any(line.count("minecraft:diamond_sword") != 1 or "minecraft:shield" in line
                                    or 'animation: "block"' not in line or "oldcombatmechanics:sword_consumable" not in line
                                    for line in inventories):
        raise ValueError("Blocking sword missing or replaced")
    if damage(sample["guarded"]) != 4.5 or damage(sample["released"]) != 8:
        raise ValueError("Unexpected sword damage")


def check(root):
    data = json.loads((root / "result.json").read_text())
    world = root / "world-copy"
    if (data["minecraft"] != "26.3" or data["network"] != "isolated" or data["java"] != 25
            or data["players"] != 2 or json.loads((world / "ops.json").read_text())
            or data["profiles"] != ["admission.default=strict", RULE]
            or [(p["name"], p["sha256"], p["declares_folia"]) for p in data["plugins"]]
            != [("OldCombatMechanics", JAR, False)]):
        raise ValueError("Unexpected profile, plugin, players or platform")
    for phase in ("first", "restart"):
        trial = data[phase]
        row = trial["jar_results"]["OldCombatMechanics"]
        log = (root / (phase + ".log")).read_text()
        if (not trial["ready"] or not trial["stopped"] or trial["exit"] or trial["workers"] != 4
                or trial["unsafe_diagnostics"] or row["status"] != "started" or not row["disabled_at_stop"]
                or "OldCombatMechanics v2.8.1 using experimental OWNER_AND_ASYNC" not in log
                or "Paper sword blocking components enabled" not in log
                or "Loaded packetevents v2.14.0 for OldCombatMechanics" not in log
                or any(t in log for t in (" ERROR]", "PacketEvents degraded", "owner=unknown", "failed to execute",
                                          "Could not pass event", "generated an exception", "Exception in thread"))):
            raise ValueError("Combat integration or lifecycle failed on " + phase)
        verify_actions(json.loads((world / (phase + "-combat.json")).read_text()), log)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    for key in ("server", "mojang", "eula", "out", "plugin"):
        parser.add_argument(key, type=Path)
    args = parser.parse_args()
    if boot.digest(args.plugin) != JAR or boot.digest(args.mojang) != boot.MC["26.3"]:
        parser.error("Expected OldCombatMechanics 2.8.1 and Minecraft 26.3")
    args.out = args.out.resolve()
    args.out.mkdir(mode=0o700)
    args.profiles = args.out / "profile.properties"
    args.profiles.write_text(RULE + "\n")
    args.out = args.out / "run"
    args.region, args.players, args.delay, args.jars = True, True, 0, [args.plugin]
    boot.main(args, runner=run, player_version="26.3")
    check(args.out)
    print("PASS 26.3 sword use/release, guard damage and attack speed on both boots")


if __name__ == "__main__":
    main()
