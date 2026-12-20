"""Exercise OpenInv 5.3.5 only with both players on the same 26.3 region owner."""
import argparse
import json
import os
from pathlib import Path
import re
import shutil
import subprocess

import boot

HERE = Path(__file__).resolve().parent
LAB = Path(boot.__file__).resolve().parent
JAR = "7b37f3909a75dd8c1d81aed52fcf66cf16cc266dcdb607b3df600e7644d48c5e"
SQL = Path("org/xerial/sqlite-jdbc/3.49.1.0")
DEPS = {
    "sqlite-jdbc-3.49.1.0.jar": "5c8609d2ca341deb8c6f71778974b5ba4995c7d32d7c7c89d9392a3e72c39291",
    "sqlite-jdbc-3.49.1.0.pom": "09fbfea30d3d386fad03a84a71f96142108075ea33daa034e51eb7a02e4bfa80",
}
# Three emeralds on protocol 777, with no component edits.
EMERALDS = bytes.fromhex("03f5070000")


def run(world, phase, jars, delay, players):
    java = ["-Xmx1300M" if s.startswith("-Xmx") else "-XX:ActiveProcessorCount=3"
            if "ActiveProcessorCount" in s else s for s in boot.JAVA]
    cmd = boot.BOX[:-1] + ["--hostname", "localhost", boot.BOX[-1], world, "/lab", "--chdir", "/lab",
                           "--ro-bind", LAB / "stock_players.py", "/test/stock_players.py",
                           "--ro-bind", LAB.parent / "region-tests/client.py", "/test/client.py",
                           "--ro-bind", HERE / "openinv_players.py", "/test/players.py",
                           "python3", "-Bu", "/test/players.py", phase] + java
    log = world.parent / (phase + ".log")
    with log.open("xb") as stream:
        result = subprocess.run(cmd, stdout=stream, stderr=subprocess.STDOUT, timeout=190)
    return boot.summarize(log, result.returncode, jars)


def verify_actions(phase, clients, log):
    first = phase == "first"
    a, b = (27, 81) if first else (81, 27)
    expected = ["GRANT owner FieldTest true true true", "GRANT owner RidgeTest false false false",
                "OWNERS COMMAND RidgeTest FieldTest RidgeTest true true",
                "OWNERS COMMAND FieldTest FieldTest RidgeTest true true",
                f"OWNERS CLICK FieldTest {a} FieldTest RidgeTest true true",
                f"OWNERS CLICK FieldTest {b} FieldTest RidgeTest true true"]
    entries = re.findall(r"\[InvGrant\] ((?:GRANT|OWNERS) .+)", log)
    if entries != expected:
        raise ValueError("Missing permission, command or click owner evidence")
    held = '[{Slot: 0b, id: "minecraft:emerald", count: 3}]'
    before = [("FieldTest", "[]"), ("RidgeTest", held)]
    after = [("FieldTest", held), ("RidgeTest", "[]")]
    dumps = re.findall(r"System chat: (FieldTest|RidgeTest) has the following entity data: (.+)", log)
    if dumps != (before + after if first else after + before) or log.count("Gave 3 [Emerald] to RidgeTest") != int(first):
        raise ValueError("Missing transfer, foreign items or incorrect persistence")
    if set(clients) != {"FieldTest", "RidgeTest"}:
        raise ValueError("Missing one of the two clients")
    viewer, target = clients["FieldTest"], clients["RidgeTest"]
    for player, x in ((viewer, 4104.5), (target, 4106.5)):
        if not player["connected"] or player["protocol"] != 777 or player["positions"][-1] != [x, -60, 8.5]:
            raise ValueError("Wrong protocol, location or connection")
    if (target["windows"] or target["clicks"] or any(w for _, w, _ in target["packets"])
            or sum("command.unknown.command" in msg and "/openinv FieldTest" in msg
                   for pid, msg in target["messages"] if pid == 125) != 1):
        raise ValueError("Control player was not denied")
    if viewer["windows"] != [[1, 5]] or viewer["clicks"] != [[1, 1, a], [1, 2, b]]:
        raise ValueError("Incorrect menu or click sequence")
    packets = [(pid, bytes.fromhex(raw)) for pid, win, raw in viewer["packets"] if win]
    if [pid for pid, _ in packets] != [61, 19, 21, 21]:
        raise ValueError("Unexpected menu packets")
    title, content, taken, placed = [payload for _, payload in packets]
    if any(mark not in title for mark in (b"openinv.container.inventory.other", b"openinv.container.inventory.editable",
                                          b"RidgeTest")):
        raise ValueError("Wrong menu target")
    if (not content.startswith(bytes([1, 1, 90]) + bytes(27 if first else 36))
            or content.count(EMERALDS) != 1
            or not (content[30:].startswith(EMERALDS) if first else content.endswith(EMERALDS + bytes(9)))):
        raise ValueError("Missing initial stack")
    if taken != bytes([1, 2, 0, a, 0]) or placed != bytes([1, 3, 0, b]) + EMERALDS:
        raise ValueError("Server did not acknowledge both clicks")
    changes = [bytes.fromhex(raw)[4:] for pid, win, raw in target["packets"]
               if pid == 21 and win == 0 and bytes.fromhex(raw)[2:4] == b"\x00\x24"]
    if changes != ([EMERALDS, b"\x00"] if first else [EMERALDS]):
        raise ValueError("Target's own client did not see the hotbar transfer")
    return entries


def check(root):
    world = root / "world-copy"
    data = json.loads((root / "result.json").read_text())
    if (data["minecraft"] != "26.3" or data["network"] != "isolated" or data["players"] != 2 or data["java"] != 25
            or data["server"] != boot.digest(world / "server.jar")
            or data["profiles"] or (world / "config/sugarcane-legacy.properties").read_text() != "admission.default=strict\n"
            or json.loads((world / "ops.json").read_text())):
        raise ValueError("Unexpected platform, admission or privileged players")
    jars = sorted(map(boot.describe, (world / "plugins").glob("*.jar")), key=lambda j: j["name"])
    if (jars != sorted(data["plugins"], key=lambda j: j["name"])
            or [(j["name"], j["version"], j["declares_folia"]) for j in jars] != [
                ("InvGrant", "1", True), ("OpenInv", "5.3.5", True)]
            or jars[1]["sha256"] != JAR or jars[0]["sha256"] != boot.digest(root.parent / "InvGrant.jar")):
        raise ValueError("Wrong plugins or plugin hashes")
    for name, sha in DEPS.items():
        if boot.digest(world / "libraries" / SQL / name) != sha:
            raise ValueError("Incorrect SQLite dependency")
    for phase in ("first", "restart"):
        path = root / (phase + ".log")
        log = path.read_text()
        trial = data[phase]
        if (trial != boot.summarize(path, 0, data["plugins"]) or not trial["ready"] or not trial["stopped"]
                or trial["exit"] or trial["workers"] != 4 or trial["unsafe_diagnostics"]
                or any(j["status"] != "started" or not j["disabled_at_stop"] for j in trial["jar_results"].values())
                or re.search(r"\[OpenInv\].*(?:not supported|unsupported)", log, re.I)
                or any(s in log for s in (" ERROR]", "Unsupported server", "Could not pass event",
                                          "generated an exception", "Exception in thread", "owner=unknown"))):
            raise ValueError("Lifecycle, server compatibility or owner failure")
        snapshot = world / (phase + "-open.json")
        clients = json.loads(snapshot.read_text())
        markers = verify_actions(phase, clients, log)
        trial.update(clients=clients, markers=markers, log_sha256=boot.digest(path), packets_sha256=boot.digest(snapshot))
    return data


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    for key in ("server", "mojang", "eula", "libraries", "out", "plugin", "sqlite"):
        parser.add_argument(key, type=lambda v: Path(v).resolve())
    args = parser.parse_args()
    if boot.digest(args.plugin) != JAR or boot.digest(args.mojang) != boot.MC["26.3"]:
        parser.error("Use OpenInv 5.3.5 and Minecraft 26.3")
    args.out.mkdir(mode=0o700)
    classes = args.out / "classes"
    cp = os.pathsep.join(map(str, sorted(args.libraries.rglob("*.jar"))))
    subprocess.run(["javac", "-J-Xmx384M", "-proc:none", "--release", "25", "-cp", cp,
                    "-d", classes, HERE / "InvGrant.java"], check=True)
    (classes / "plugin.yml").write_text("name: InvGrant\nversion: '1'\nmain: lab.InvGrant\napi-version: '26.3'\n"
                                       "folia-supported: true\ndepend: [OpenInv]\n")
    probe = args.out / "InvGrant.jar"
    subprocess.run(["jar", "--create", "--file", probe, "--date=2026-01-01T00:00:00Z", "-C", classes, "."], check=True)

    def runner(world, phase, jars, delay, players):
        dest = world / "libraries" / SQL
        if phase == "first":
            dest.mkdir(parents=True, exist_ok=True)
            for name in DEPS:
                shutil.copyfile(args.sqlite / name, dest / name)
        if any(boot.digest(dest / name) != sha for name, sha in DEPS.items()):
            raise ValueError("Unverified SQLite inputs")
        return run(world, phase, jars, delay, players)

    args.out = args.out / "run"
    args.region, args.players, args.delay, args.profiles, args.jars = True, True, 0, None, [args.plugin, probe]
    boot.main(args, runner=runner, player_version="26.3")
    check(args.out)
    print("PASS OpenInv same-owner transfer, denial and restart reversal")


if __name__ == "__main__":
    main()
