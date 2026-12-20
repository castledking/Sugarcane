"""Exercise concurrent heart withdrawals, reuse and a real PvP death across two boots."""
import argparse
from contextlib import closing
import json
from pathlib import Path
import re
import sqlite3
import subprocess

import boot
from client import java_uuid


HERE = Path(__file__).resolve().parent
JAR = "c4d466f579ec91ef3dd51c01fbdcab3aa8cf98009489c229abe4c823a4dbaea1"
RULE = "LifeStealZ=owner-and-async:b484c2d6f448ae900f8f4bacbd064f2cf5b6617c3e39a145c601de3c3d06f130"
MARKER = "Isolating LifeStealZ 2.21.1 SQLite connections per operation"
PLAYERS = ("FieldTest", "RidgeTest")
STAGES = ("start", "after_withdraw", "used", "after_pvp")


def database(root):
    path = root / "plugins/LifeStealZ/userData.db"
    with closing(sqlite3.connect(path.as_uri() + "?mode=ro", uri=True)) as db:
        if db.execute("pragma integrity_check").fetchall() != [("ok",)]:
            raise ValueError("SQLite integrity failure")
        return [list(row) for row in db.execute("select uuid, name, maxhp from hearts order by name")]


def run(root, phase, jars, delay, players):
    java = ["-Xmx1200M" if s.startswith("-Xmx") else "-XX:ActiveProcessorCount=3" if "ActiveProcessorCount" in s
            else s for s in boot.JAVA]
    cmd = boot.BOX[:-1] + ["--hostname", "localhost", boot.BOX[-1], root, "/lab", "--chdir", "/lab",
                           "--ro-bind", HERE / "stock_players.py", "/test/stock_players.py",
                           "--ro-bind", HERE.parent / "region-tests/client.py", "/test/client.py",
                           "--ro-bind", HERE / "hearts_players.py", "/test/players.py",
                           "python3", "-Bu", "/test/players.py", phase] + java
    log = root.parent / (phase + ".log")
    with log.open("xb") as stream:
        result = subprocess.run(cmd, stdout=stream, stderr=subprocess.STDOUT, timeout=190)
    (root.parent / (phase + "-db.json")).write_text(json.dumps(database(root)) + "\n")
    return boot.summarize(log, result.returncode, jars)


def verify_reply(replies, hp):
    if len(replies) != 1:
        raise ValueError("Expected one heart count reply")
    packet = bytes.fromhex(replies[0])
    value = f"{hp // 2} ".encode()
    tag = b"\x08\x00\x04text\x00" + bytes([len(value)]) + value + b"\x00"
    if (packet.count(tag) != 1 or b"LifeStealZ" not in packet
            or b"You currently have " not in packet or b"hearts!" not in packet):
        raise ValueError("Wrong /hearts response")


def expected_rows(health):
    return [[str(java_uuid(("OfflinePlayer:" + name).encode())), name, health[name]] for name in PLAYERS]


def verify_actions(phase, sample, log, saved):
    attacker, defender = PLAYERS if phase == "first" else PLAYERS[::-1]
    if (sample["phase"], sample["attacker"], sample["defender"]) != (phase, attacker, defender):
        raise ValueError("Unexpected PvP roles")
    actors = (attacker, defender)
    start = (20, 20) if phase == "first" else (18, 22)
    final = (start[0] + 2, start[1] - 2)
    expected = [start, (start[0] - 2, start[1] - 2), start, final]
    for label, values in zip(STAGES, expected):
        state = sample[label]
        if state["sqlite"] != expected_rows(dict(zip(actors, values))):
            raise ValueError("Incorrect persisted heart count at " + label)
        if label != "after_pvp" and state["positions"] != [[4104.5, -60, 8.5], [12296.5, -60, 8.5]]:
            raise ValueError("Missing separated players")
        if len(state["replies"]) != 2:
            raise ValueError("Missing client")
        for hp, replies in zip(values, state["replies"]):
            verify_reply(replies, hp)
    if saved != sample["after_pvp"]["sqlite"]:
        raise ValueError("Shutdown changed the heart counts")
    if (sample["combat_positions"] != [[4104.5, -60, 8.5], [4106.5, -60, 8.5]]
            or re.findall(r"System chat: (\w+) was slain by (\w+)", log) != [(defender, attacker)]):
        raise ValueError("Missing PvP kill")

    clients = sample["clients"]
    if len(clients) != 2 or clients[0]["entity"] == clients[1]["entity"] or len(sample["pre_attack"]) != 2:
        raise ValueError("Missing opponent")
    for i, (player, client, before) in enumerate(zip(actors, clients, sample["pre_attack"])):
        if (client["name"] != player or not client["connected"] or client["respawns"] != before["respawns"] + i
                or before["hp"] <= 0 or client["hp"][-1] != final[i] or min(client["hp"]) != (0 if i else start[i] - 2)
                or sum(a > 0 and b == 0 for a, b in zip(client["hp"], client["hp"][1:])) != i):
            raise ValueError("Wrong player health or respawn")
        if (log.count(player + " issued server command: /withdrawheart 1\n") != 1
                or log.count(player + " issued server command: /hearts\n") != 4):
            raise ValueError("Unexpected command sequence")
        maxima = re.findall(r"The base value of attribute Max Health for entity " + player + r" is ([.\d]+)", log)
        if [float(x) for x in maxima] != [row[i] for row in expected]:
            raise ValueError("Wrong in-game max health")
        contents = re.findall(player + r" has the following entity data: (\[.*\])", log)
        if len(contents) != 4 or [contents[j] for j in (0, 2, 3)] != ["[]"] * 3:
            raise ValueError("Extra item before or after heart use")
        heart = contents[1]
        if (heart.count("Slot:") != 1 or 'Slot: 0b, id: "minecraft:nether_star", count: 1,' not in heart
                or '"lifestealz:customitemid": "defaultheart"' not in heart or '"lifestealz:customheartvalue": 1,' not in heart):
            raise ValueError("Expected one withdrawn heart item")


def check(root, server):
    world = root / "world-copy"
    data = json.loads((root / "result.json").read_text())
    profile = ["admission.default=strict", RULE]
    if (data["minecraft"] != "26.4.1" or data["server"] != server or boot.digest(world / "server.jar") != server
            or data["network"] != "isolated" or data["java"] != 25 or data["players"] != 2
            or json.loads((world / "ops.json").read_text()) or data["profiles"] != profile
            or (world / "config/sugarcane-legacy.properties").read_text().splitlines() != profile
            or [boot.describe(p) for p in (world / "plugins").glob("*.jar")] != data["plugins"]
            or [(p["name"], p["sha256"], p["declares_folia"]) for p in data["plugins"]] != [("LifeStealZ", JAR, False)]):
        raise ValueError("Wrong platform, profile or plugin")
    for phase in ("first", "restart"):
        trial = data[phase]
        status = trial["jar_results"]["LifeStealZ"]
        path = root / (phase + ".log")
        log = path.read_text()
        if (boot.summarize(path, trial["exit"], data["plugins"]) != trial or not trial["ready"] or not trial["stopped"]
                or trial["exit"] or trial["workers"] != 4 or trial["unsafe_diagnostics"] or status["status"] != "started"
                or not status["disabled_at_stop"] or log.count(MARKER) != 1
                or any(s in log for s in (" ERROR]", " SEVERE]", "SQLException", "Could not pass event",
                                          "generated an exception", "Exception in thread"))):
            raise ValueError("Lifecycle, database or isolation failure on " + phase)
        sample = json.loads((world / (phase + "-hearts.json")).read_text())
        saved = json.loads((root / (phase + "-db.json")).read_text())
        verify_actions(phase, sample, log, saved)
        trial.update(actions=sample, saved=saved, log_sha256=boot.digest(path))
    if database(world) != data["restart"]["saved"]:
        raise ValueError("Final database differs from snapshot")
    return data


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    for key in ("server", "mojang", "eula", "out", "plugin"):
        parser.add_argument(key, type=lambda arg: Path(arg).resolve())
    parser.add_argument("--verify-only", action="store_true")
    args = parser.parse_args()
    if boot.digest(args.plugin) != JAR or boot.digest(args.mojang) != boot.MC["26.4.1"]:
        parser.error("Expected LifeStealZ 2.21.1 and Minecraft 26.4.1")
    output = args.out
    args.profiles = output / "profile.properties"
    if not args.verify_only:
        output.mkdir(mode=0o700)
        args.profiles.write_text("admission.default=strict\n" + RULE + "\n")
    args.out = output / "run"
    args.region, args.players, args.delay, args.jars = True, True, 0, [args.plugin]
    if not args.verify_only:
        boot.main(args, runner=run)
    check(args.out, boot.digest(args.server))
    print("PASS LifeStealZ withdrawal, use, PvP, respawn and persistence on both boots")


if __name__ == "__main__":
    main()
