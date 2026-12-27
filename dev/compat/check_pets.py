"""Test a 26.4.1 cross-region recall and world changes with a standing wolf and two controls."""
import argparse
import json
import os
from pathlib import Path
import re
import subprocess
from zipfile import ZipFile

import boot

HERE = Path(__file__).resolve().parent
LAB = Path(boot.__file__).resolve().parent
NAME = "PetTeleport_Improved"
JAR = "ad64434970efcd38f5488e58feb6fb1fab8fb49399b3e526f062424520723801"
RULES = ["admission.default=strict",
         NAME + "=owner-and-async:97b3f75449cac6c6da11a5bdfbd97ee670e407495947a59b524ee8c4a0ece272"]


def run(root, phase, jars, delay, players):
    if phase == "first":
        dest = root / "plugins" / NAME
        dest.mkdir()
        archive, = [f for f in dest.parent.glob("*.jar") if boot.digest(f) == JAR]
        with ZipFile(archive) as z:
            (dest / "config.yml").write_bytes(z.read("config.yml").replace(b"language: zh_CN", b"language: en_US"))
    java = ["-Xmx1250M" if s.startswith("-Xmx") else "-XX:ActiveProcessorCount=2" if "ActiveProcessorCount" in s
            else s for s in boot.JAVA]
    cmd = boot.BOX[:-1] + ["--hostname", "localhost", boot.BOX[-1], root, "/lab", "--chdir", "/lab",
                           "--ro-bind", LAB / "stock_players.py", "/test/stock_players.py",
                           "--ro-bind", LAB.parent / "region-tests/client.py", "/test/client.py",
                           "--ro-bind", HERE / "pet_players.py", "/test/players.py",
                           "python3", "-Bu", "/test/players.py", phase] + java
    log = root.parent / (phase + ".log")
    with log.open("xb") as stream:
        result = subprocess.run(cmd, stdout=stream, stderr=subprocess.STDOUT, timeout=200)
    return boot.summarize(log, result.returncode, jars)


def main():
    os.umask(0o077)
    parser = argparse.ArgumentParser(description=__doc__)
    for key in ("server", "mojang", "eula", "libraries", "out", "plugin"):
        parser.add_argument(key, type=lambda p: Path(p).resolve())
    args = parser.parse_args()
    if boot.digest(args.plugin) != JAR or boot.digest(args.mojang) != boot.MC["26.4.1"]:
        parser.error("Use the reviewed PetTeleport_Improved 1.0.0 and Minecraft 26.4.1")
    args.out.mkdir(mode=0o700)
    classes = args.out / "classes"
    cp = os.pathsep.join(map(str, sorted(args.libraries.rglob("*.jar"))))
    subprocess.run(["javac", "-J-Xmx384M", "-proc:none", "--release", "25", "-cp", cp,
                    "-d", classes, HERE / "PetLab.java"], check=True)
    (classes / "plugin.yml").write_text("name: PetLab\nversion: '1'\nmain: lab.PetLab\napi-version: '26.4'\n"
                                        "folia-supported: true\ndepend: [PetTeleport_Improved]\n"
                                        "commands:\n  petlab: {}\n")
    probe = args.out / "PetLab.jar"
    subprocess.run(["jar", "--create", "--file", probe, "--date=2026-01-01T00:00:00Z", "-C", classes, "."], check=True)
    args.profiles = args.out / "profiles.properties"
    args.profiles.write_text("\n".join(RULES) + "\n")
    if os.environ.get("LAB_AUTO"):
        # Drag-and-drop proof: no compatibility config file at all.
        args.profiles.unlink()
        args.profiles, args.auto = None, True
    args.out = args.out / "run"
    args.region, args.players, args.delay, args.jars = True, True, 0, [args.plugin, probe]
    boot.main(args, runner=run)


if __name__ == "__main__":
    main()
