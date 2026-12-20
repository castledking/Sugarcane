"""Test Essentials and Multiverse on 26.4.1 in a disposable, offline two-client lab."""
import argparse
import math
from pathlib import Path
import re
import shutil
import subprocess

from boot import BOX, JAVA, digest

HERE = Path(__file__).resolve().parent
ESSENTIALS = "bda4685105977fca2e209820a9f0ad24275bd103390a03236f38e59bfdac58e6"
CORES = {"bc3f34e2d747fdf024f44868747bb016b08fa11d98ccb4ffcac958f083151a83",
         "5eef63454113aa9a0fe1b2e7a624c24b6020b0cbd16f9b2575b102a8f719de1c"}


def run(source, server, root):
    if root == source or root.is_relative_to(source) or root.exists():
        raise ValueError("Use a fresh output path outside the fixture")
    if any(p.is_symlink() for p in source.rglob("*")):
        raise ValueError("Use a self-contained disposable lab without symlinks")
    jars = {digest(p): p.name for p in (source / "plugins").glob("*.jar")}
    if len(CORES.intersection(jars)) != 1 or ESSENTIALS not in jars:
        raise ValueError("Expected stock Multiverse-Core 5.8.1 or 5.9.0 and EssentialsX 2.22.0")
    shutil.copytree(source, root)
    shutil.copy2(server, root / "server.jar")
    config = root / "plugins/Essentials/config.yml"
    config.write_text(config.read_text().replace("debug: false", "debug: true"))
    with (root / "server.properties").open("a") as f:
        f.write("\nserver-ip=127.0.0.1\nserver-port=25566\nnetwork-compression-threshold=-1\n"
                "online-mode=false\nwhite-list=false\nenforce-whitelist=false\nenforce-secure-profile=false\n")

    box = BOX + [root, "/lab", "--chdir", "/lab", "--ro-bind", HERE / "travel", "/src",
                 "--ro-bind", HERE / "travel/players.py", "/test/players.py",
                 "--ro-bind", HERE / "stock_players.py", "/test/stock_players.py",
                 "--ro-bind", HERE.parent / "region-tests/client.py", "/test/client.py"]
    # Compile only against the disposable copy, with annotation processing off.
    java = "/usr/lib/jvm/java-25-openjdk/bin/"
    cp = [root / "plugins" / jars[ESSENTIALS], *sorted((root / "libraries").rglob("*.jar"))]
    paths = ":".join("/lab/" + str(p.relative_to(root)) for p in cp)
    subprocess.run(box + [java + "javac", "-proc:none", "-cp", paths, "-d", "probe",
                          "/src/RuntimeChecks.java"], check=True)
    subprocess.run(box + [java + "jar", "cf", "plugins/RuntimeChecks.jar", "-C", "probe", ".",
                          "-C", "/src", "plugin.yml"], check=True)
    for phase in ("first", "restart"):
        with (root / (phase + ".log")).open("wb") as log:
            subprocess.run(box + ["python3", "-Bu", "/test/players.py", phase] + JAVA, stdout=log,
                           stderr=subprocess.STDOUT, check=True, timeout=220)


def check(root):
    first, restart = [(root / (phase + ".log")).read_text(errors="replace") for phase in ("first", "restart")]
    for log in (first, restart):
        if ')! For help, type "help"' not in log or "Stopping server" not in log:
            raise ValueError("Incomplete lifecycle")
        if re.search(r"Polling tasks from non-owned region|use teleportAsync while in region threading|"
                     r"Cannot create worlds off global tick|Cannot wait for chunk|VerifyError|IllegalAccessError|"
                     r"Could not pass event|CHECK MOVER .*owned=false|Failed to create bukkit world", log):
            raise ValueError("Unexpected thread, adapter or event failure")
        worlds = re.findall(r"CHECK WORLDS (.*)", log)
        if len(worlds) != 1 or not re.search(r"\btest=FLAT\b", worlds[0]) or "forbidden=" in worlds[0]:
            raise ValueError(f"Unexpected worlds {worlds}")

    if not re.search(r"^DENIED .*do not have permission", first, re.M) or (root / "forbidden").exists():
        raise ValueError("Expected denied creation for RidgeTest")
    if not re.search(r"^CREATE .*World 'test' created!", first, re.M):
        raise ValueError("FieldTest did not receive the world creation result")
    movers = re.findall(r"CHECK MOVER (\w+) owned=true", first)
    if movers != ["FieldTest", "RidgeTest", "RidgeTest"] or first.count("CHECK CANCELLED") != 1:
        raise ValueError(f"Unexpected teleport pre-events {movers}")
    cancelled = first.split("CHECK CANCELLED", 1)[1].split("CHECK MOVER", 1)[0]
    if "attempting to charge user" in cancelled:
        raise ValueError("Charge on cancelled summon")

    def position(stage, name, world):
        rows = re.findall(rf"CHECK POS {stage} {name} {world} (\S+) (\S+) (\S+) alive=true", first)
        if len(rows) != 1 or not all(math.isfinite(float(x)) for x in rows[0]):
            raise ValueError(f"Missing or invalid position for {name} in {world} at {stage}")
        return tuple(map(float, rows[0]))

    for player in ("FieldTest", "RidgeTest"):
        position("start", player, "world")
    for stage in ("world", "cancelled"):
        position(stage, "FieldTest", "world_the_end")
        position(stage, "RidgeTest", "world")
    if math.dist(position("summon", "FieldTest", "world_the_end"),
                 position("summon", "RidgeTest", "world_the_end")) > 1:
        raise ValueError("Summon did not arrive within one block")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    for name in ("fixture", "server", "out"):
        parser.add_argument(name, type=lambda s: Path(s).resolve())
    args = parser.parse_args()
    run(args.fixture, args.server, args.out)
    check(args.out)
    print("PASS", digest(args.out / "server.jar"))
