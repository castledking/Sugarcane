"""Test the official CombatLogX build 1357 and BlueSlimeCore Beta-544 pair on two isolated boots."""
import argparse
import json
import os
from pathlib import Path
import re
import subprocess

import boot

HERE = Path(__file__).resolve().parent
LAB = Path(boot.__file__).resolve().parent
PINS = {
    "CombatLogX": "a78644bd4a42a4e48377bda159b30cef5f0da4068ef4763c3d5d746e52cc7b6d",
    "BlueSlimeCore": "fed63a45d08b6f54a35d6d261f55a9bfbadf857e74ef050c327589ad2d2ccd88",
}


def run(root, phase, jars, delay, players):
    java = ["-Xmx1200M" if s.startswith("-Xmx") else "-XX:ActiveProcessorCount=3" if "ActiveProcessorCount" in s
            else s for s in boot.JAVA]
    cmd = boot.BOX[:-1] + ["--hostname", "localhost", boot.BOX[-1], root, "/lab", "--chdir", "/lab",
                           "--ro-bind", LAB / "stock_players.py", "/test/stock_players.py",
                           "--ro-bind", LAB.parent / "region-tests/client.py", "/test/client.py",
                           "--ro-bind", HERE / "logout_players.py", "/test/players.py",
                           "python3", "-Bu", "/test/players.py", phase] + java
    log = root.parent / (phase + ".log")
    with log.open("xb") as stream:
        result = subprocess.run(cmd, stdout=stream, stderr=subprocess.STDOUT, timeout=210)
    return boot.summarize(log, result.returncode, jars)


def verify_actions(phase, sample, log):
    names = ("FieldTest", "RidgeTest")
    attacker, defender = names if phase == "first" else names[::-1]
    players = sample["clients"]
    if (sample["phase"] != phase or sample["attacker"] != attacker or sample["defender"] != defender
            or [p["name"] for p in players] != [attacker, defender, defender, defender]
            or [p["connected"] for p in players] != [True, False, False, True]
            or len({p["entity"] for p in players}) != 4 or len(sample["hits"]) != 2):
        raise ValueError("Wrong players or reconnection sequence")
    if (any(not p["health"] or min(p["health"]) <= 0 for p in players[:3])
            or players[3]["health"][:2] != [0, 20] or players[3]["respawns"] != 1):
        raise ValueError("Expected exactly one death on the second disconnect")
    for i, hit in enumerate(sample["hits"], start=1):
        hp = hit["health"]
        if (hit["attacker"] != players[0]["entity"] or hit["defender"] != players[i]["entity"]
                or hit["positions"] != [[4104.5, -60, 8.5], [4106.5, -60, 8.5]]
                or any(not 0 < x <= 20 for x in hp)
                or [x - y for x, y in zip(hp, hp[1:]) if y < x] != [1]):
            raise ValueError("Missing or unexpected attack packet result")

    for key in ("activeTimer", "expiredTimer"):
        if len(sample[key]) != 2 or any(len(replies) != 1 for replies in sample[key]):
            raise ValueError("Expected exactly one timer reply per player")
        for replies in sample[key]:
            packet = bytes.fromhex(replies[0])
            if b"CombatLogX" not in packet:
                raise ValueError("Missing CombatLogX timer response")
            if key == "activeTimer":
                seconds = re.findall(rb"text\x00.([0-9]+(?:\.[0-9]+)?)\x00", packet)
                if (len(seconds) != 1 or not 0 < float(seconds[0]) < 10
                        or b"You have " not in packet or b" seconds remaining." not in packet):
                    raise ValueError("Missing positive remaining time")
            elif b"You are not in combat." not in packet:
                raise ValueError("Expected expired timer")

    rows = re.findall(r"\[LogoutProbe\] ((?:STATE|TAG|HIT|UNTAG|QUIT|PUNISH|DEATH|HANDLER) [^\r\n]+)", log)
    if ([line for line in rows if line.startswith("HIT ")] != [f"HIT {attacker} {defender} 1.0"] * 2
            or [line for line in rows if line.startswith("HANDLER ")] != ["HANDLER EntityHandler_26_1_R1"] * 2):
        raise ValueError("Missing hit or selected handler")
    for name, role in ((attacker, "ATTACKER"), (defender, "ATTACKED")):
        start = int(phase == "restart" and name == "RidgeTest")

        def state(label, tagged=False, count=start):
            return f"STATE {name} {label} combat={str(tagged).lower()} count={count} dead=false op=false"

        expected = [state("before"), f"TAG {name} {role}", state("tagged", True),
                    f"UNTAG {name} EXPIRE global=true", state("expired")]
        if name == defender:
            expected.append(f"QUIT {name} dead=false")
        expected.extend([state("safe"), f"TAG {name} {role}", state("retagged", True)])
        if name == defender:
            expected.extend([f"PUNISH {name} QUIT", f"DEATH {name}", f"UNTAG {name} QUIT global=false",
                             f"QUIT {name} dead=true"])
        else:
            expected.append(f"UNTAG {name} ENEMY_DEATH global=false")
        expected.extend([state("returned", count=1 if name == defender else start), f"QUIT {name} dead=false"])
        if [line for line in rows if line.split()[1] == name and not line.startswith("HIT ")] != expected:
            raise ValueError("Wrong event or count for " + name)
    if len(rows) != 30:
        raise ValueError("Unexpected extra probe event")
    return rows


def check(root):
    data = json.loads((root / "result.json").read_text())
    plugins = {row["name"]: row for row in data["plugins"]}
    world = root / "world-copy"
    clx = world / "plugins/CombatLogX"
    if (data["minecraft"] != "26.4.1" or data["network"] != "isolated" or data["java"] != 25
            or data["players"] != 2 or data["profiles"] or json.loads((world / "ops.json").read_text())
            or set(plugins) != {*PINS, "LogoutProbe"} or len(data["plugins"]) != 3
            or any(not row["declares_folia"] for row in data["plugins"])
            or any(plugins[name]["sha256"] != sha or plugins[name]["descriptor"] != "paper-plugin.yml"
                   for name, sha in PINS.items()) or any((clx / "expansions").iterdir())):
        raise ValueError("Unexpected environment or input JARs")
    for phase in ("first", "restart"):
        state = data[phase]
        log = (root / (phase + ".log")).read_text()
        if (not state["ready"] or not state["stopped"] or state["exit"] or state["workers"] != 4
                or state["unsafe_diagnostics"] or set(state["jar_results"]) != set(plugins)
                or log.count("[CombatLogX] Detected server as Folia.") != 1
                or any(text in log for text in (" ERROR]", " SEVERE]", " WARN]: [CombatLogX]", " WARN]: [LogoutProbe]",
                     "[CombatLogX] Using fallback",
                     "Could not pass event", "generated an exception", "Exception in thread",
                     "NoSuchMethodError", "Command exception:", "combo is not supported"))):
            raise ValueError("Boot or integration failure on " + phase)
        for name, row in state["jar_results"].items():
            if (row != boot.assess(log, plugins[name]) or row["status"] != "started"
                    or not row["disabled_at_stop"] or row["owner_denied"]):
                raise ValueError("Plugin failure for " + name)
        sample = json.loads((world / (phase + "-logout.json")).read_text())
        state["clients"] = sample
        state["probe"] = verify_actions(phase, sample, log)
    counts = {p.name: p.read_text().strip() for p in (clx / "playerdata").glob("*.data.yml")}
    if counts != {uuid + ".data.yml": "punishment-count: 1" for uuid in
                  ("e3205d8c-0507-3edc-a06c-256bd61ad9ae", "46574448-61a3-35ed-8642-d4bc95407bd7")}:
        raise ValueError("Each player must have one saved punishment")
    data["punishments"] = counts
    return data


if __name__ == "__main__":
    os.umask(0o077)
    parser = argparse.ArgumentParser()
    for name in ("server", "mojang", "eula", "libraries", "out"):
        parser.add_argument(name, type=Path)
    parser.add_argument("jars", nargs=2, type=Path)
    args = parser.parse_args()
    paths = {boot.describe(path)["name"]: path for path in args.jars}
    if {name: boot.digest(path) for name, path in paths.items()} != PINS:
        parser.error("Requires both pinned JARs")
    args.out = args.out.resolve()
    args.out.mkdir(mode=0o700)
    classes = args.out / "classes"
    cp = os.pathsep.join(map(str, [*args.jars, *sorted(args.libraries.rglob("*.jar"))]))
    subprocess.run(["javac", "-J-Xmx512M", "-proc:none", "--release", "25", "-cp", cp, "-d", classes,
                    HERE / "LogoutProbe.java"], check=True)
    (classes / "plugin.yml").write_text("name: LogoutProbe\nversion: '1'\nmain: lab.LogoutProbe\napi-version: '26.4.1'\n"
                                       "folia-supported: true\ndepend: [CombatLogX, BlueSlimeCore]\ncommands:\n  logoutprobe: {}\n")
    probe = args.out / "LogoutProbe.jar"
    subprocess.run(["jar", "--create", "--file", probe, "--date=2026-01-01T00:00:00Z", "-C", classes, "."], check=True)
    args.jars.append(probe)
    args.region, args.players, args.delay, args.profiles = True, True, 0, None
    args.out = args.out / "run"
    boot.main(args, runner=run)
    check(args.out)
    print("PASS CombatLogX timers, logout, death, respawn and punishment persistence")
