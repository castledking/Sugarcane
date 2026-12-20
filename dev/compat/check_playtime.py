"""PlayTimeManager 4.0.0 command and persistence checks on Canvas 26.4.1."""
import argparse
from contextlib import closing
import json
import os
from pathlib import Path
import re
import sqlite3
import subprocess

import boot

HERE = Path(__file__).resolve().parent
LAB = Path(boot.__file__).resolve().parent
RULES = [
    "admission.default=strict",
    "PlayTimeManager=owner-and-async:8cc9b3c82a6a5b8e1e113a9ea0c005431a332989ced77f7a2c4dd97645ea7228",
]
JAR = "79ce29923930e8d08cf21cf8baa47753f7b33667d5ef556e1452373def20a9bc"
IDS = {"FieldTest": "e3205d8c-0507-3edc-a06c-256bd61ad9ae", "RidgeTest": "46574448-61a3-35ed-8642-d4bc95407bd7"}


def records(world):
    db = world / "plugins/PlayTimeManager/play_time.db"
    with closing(sqlite3.connect(db.as_uri() + "?mode=ro", uri=True)) as conn:
        if conn.execute("pragma integrity_check").fetchall() != [("ok",)]:
            raise ValueError("Damaged SQLite database")
        conn.row_factory = sqlite3.Row
        return {t: [dict(row) for row in conn.execute(f"SELECT * FROM {t} ORDER BY 1, 2")]
                for t in ("play_time", "playtime_journal")}


def run(world, phase, jars, delay, players):
    java = ["-Xmx1250M" if s.startswith("-Xmx") else "-XX:ActiveProcessorCount=2"
            if "ActiveProcessorCount" in s else s for s in boot.JAVA]
    cmd = boot.BOX[:-1] + ["--hostname", "localhost", boot.BOX[-1], world, "/lab", "--chdir", "/lab",
                           "--ro-bind", LAB / "stock_players.py", "/test/stock_players.py",
                           "--ro-bind", LAB.parent / "region-tests/client.py", "/test/client.py",
                           "--ro-bind", HERE / "playtime_players.py", "/test/players.py",
                           "python3", "-Bu", "/test/players.py", phase] + java
    log = world.parent / (phase + ".log")
    with log.open("xb") as stream:
        result = subprocess.run(cmd, stdout=stream, stderr=subprocess.STDOUT, timeout=190)
    (world.parent / (phase + "-db.json")).write_text(json.dumps(records(world), indent=2) + "\n")
    return boot.summarize(log, result.returncode, jars)


def main():
    os.umask(0o077)
    parser = argparse.ArgumentParser(description=__doc__)
    for key in ("server", "mojang", "eula", "out", "plugin"):
        parser.add_argument(key, type=lambda p: Path(p).resolve())
    args = parser.parse_args()
    if boot.digest(args.plugin) != JAR or boot.digest(args.mojang) != boot.MC["26.4.1"]:
        parser.error("Use the reviewed PlayTimeManager 4.0.0 archive and Minecraft 26.4.1")
    args.out.mkdir(mode=0o700)
    args.profiles = args.out / "profiles.properties"
    args.profiles.write_text("\n".join(RULES) + "\n")
    if os.environ.get("LAB_AUTO"):
        # Drag-and-drop proof: no compatibility config file at all.
        args.profiles.unlink()
        args.profiles, args.auto = None, True
    args.out = args.out / "run"
    args.region, args.players, args.delay, args.jars = True, True, 0, [args.plugin]
    boot.main(args, runner=run)


if __name__ == "__main__":
    main()
