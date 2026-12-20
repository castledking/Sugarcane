"""Run the isolated RoseLoot grass drop and ordinary dirt control on 26.4.1."""
import argparse
from functools import partial
import json
import os
from pathlib import Path
import shutil
import subprocess

import boot

HERE = Path(__file__).resolve().parent
ROSE = "990f47e5097e7381af313ca64e9e2d8dff7fd6e4469099e0c44749de5f64e04d"
SQLITE = {
    "jar": "53174d76087bb73cc29db9c02766fb921fd7fc652f7952f3609e0018e3dd5ded",
    "pom": "29bf1fe5e722532b79b1fa25b4ab38a485d984a9e167fdb458df4e86ebe8e9a1",
}
TABLE = Path("plugins/RoseLoot/loottables/grass.yml")
NAMES = ("FieldTest", "RidgeTest")
SPOTS = (4104, 12296)


def run(root, phase, jars, delay, players, *, sqlite):
    if phase == "first":
        (root / TABLE).parent.mkdir(parents=True, exist_ok=True)
        shutil.copyfile(HERE / "loot-grass.yml", root / TABLE)
        dep = Path("org/xerial/sqlite-jdbc/3.42.0.0")
        target = root / "libraries" / dep
        target.mkdir(parents=True, exist_ok=True)
        for ext, digest in SQLITE.items():
            name = "sqlite-jdbc-3.42.0.0." + ext
            shutil.copyfile(sqlite / dep / name, target / name)
            if boot.digest(target / name) != digest:
                raise ValueError("Unexpected SQLite dependency " + name)
    cmd = boot.BOX[:-1] + ["--hostname", "localhost", boot.BOX[-1], root, "/lab", "--chdir", "/lab",
                           "--ro-bind", HERE / "stock_players.py", "/test/stock_players.py",
                           "--ro-bind", HERE.parent / "region-tests/client.py", "/test/client.py",
                           "--ro-bind", HERE / "loot_players.py", "/test/players.py",
                           "python3", "-Bu", "/test/players.py", phase] + boot.JAVA
    log = root.parent / (phase + ".log")
    with log.open("xb") as stream:
        result = subprocess.run(cmd, stdout=stream, stderr=subprocess.STDOUT, timeout=220)
    return boot.summarize(log, result.returncode, jars)


def verify_drops(phase, log, clients):
    restart = phase == "restart"
    step = -1 if restart else 1
    ordinary = 0 if restart else 1
    if len(clients) != 2 or log.count(f"Changed the block at {SPOTS[ordinary]+step}, -61, 8") != 1:
        raise ValueError(f"{phase}: missing dirt control or player")
    if log.count("[LootProbe] CHECK ") != 4:
        raise ValueError(f"{phase}: wrong inventory sample count")
    for index, (name, x, client) in enumerate(zip(NAMES, SPOTS, clients)):
        if (client["name"] != name or not client["connected"] or client["position"] != [x+step+.5, -61, 8.5]
                or not client["mined"]["updates"] or client["mined"]["updates"][-1] != 0):
            raise ValueError(f"{phase}: {name} did not mine and reach the target block")
        # The first player's emeralds carry over. On restart only the second player gets new ones.
        before = 3 if restart and index == 0 else 0
        after = before + (0 if index == ordinary else 3)
        start = f"[LootProbe] CHECK {name} before dirt={int(restart)} emeralds={before}\n"
        end = f"[LootProbe] CHECK {name} after dirt={int(restart)+1} emeralds={after}\n"
        if log.count(start) != 1 or log.count(end) != 1 or log.index(start) >= log.index(end):
            raise ValueError(f"{phase}: missing, duplicate or misdirected drops for {name}")


def check(root):
    world = root / "world-copy"
    result = json.loads((root / "result.json").read_text())
    jars = {p["name"]: p["sha256"] for p in result["plugins"]}
    if (result["minecraft"] != "26.4.1" or result["network"] != "isolated" or result["players"] != 2
            or result["profiles"] or len(result["plugins"]) != 2 or set(jars) != {"RoseLoot", "LootProbe"}
            or jars["RoseLoot"] != ROSE or json.loads((world / "ops.json").read_text()) != []
            or (world / TABLE).read_bytes() != (HERE / "loot-grass.yml").read_bytes()):
        raise ValueError("Unexpected plugin, environment or loot table")
    for phase in ("first", "restart"):
        summary = result[phase]
        log = (root / (phase + ".log")).read_text()
        if (not summary["ready"] or not summary["stopped"] or summary["exit"] != 0 or summary["workers"] != 4
                or summary["unsafe_diagnostics"] or log.count("[RoseLoot] Loaded 1 loot tables.") != 1
                or any(msg in log for msg in (" ERROR]:", "Failed to create example", "generated an exception",
                                              "Could not pass event"))
                or any(row["status"] != "started" or not row["disabled_at_stop"] or row["event_or_task_error"]
                       or row["owner_denied"] for row in (summary["jar_results"][name] for name in jars))):
            raise ValueError(f"{phase}: lifecycle or ownership failure")
        verify_drops(phase, log, json.loads((world / (phase + "-loot.json")).read_text()))


if __name__ == "__main__":
    os.umask(0o077)
    parser = argparse.ArgumentParser(description=__doc__)
    for name in ("server", "mojang", "eula", "libraries", "sqlite", "out", "rose"):
        parser.add_argument(name, type=Path)
    args = parser.parse_args()
    if boot.digest(args.rose) != ROSE:
        parser.error("Use the pinned RoseLoot snapshot")
    args.out.mkdir(mode=0o700)
    classes = args.out / "classes"
    cp = os.pathsep.join(map(str, sorted(args.libraries.rglob("*.jar"))))
    subprocess.run(["javac", "-proc:none", "--release", "25", "-cp", cp, "-d", classes,
                    HERE / "LootProbe.java"], check=True)
    (classes / "plugin.yml").write_text("name: LootProbe\nversion: '1'\nmain: lab.LootProbe\n"
                                        "api-version: '26.4.1'\nfolia-supported: true\ncommands:\n  lootprobe: {}\n")
    probe = args.out / "LootProbe.jar"
    subprocess.run(["jar", "--create", "--file", probe, "--date=2026-01-01T00:00:00Z", "-C", classes, "."], check=True)
    args.jars, args.profiles = [args.rose, probe], None
    args.out = args.out / "run"
    args.region, args.players, args.delay = True, True, 0
    boot.main(args, runner=partial(run, sqlite=args.sqlite))
    check(args.out)
    print("PASS RoseLoot grass drops, dirt controls and persisted inventories")
