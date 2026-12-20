"""Run the 26.4.1 inventory ownership check in two disposable server processes."""
from argparse import ArgumentParser
import os
from pathlib import Path
import subprocess
from unittest.mock import patch

import boot


DESCRIPTOR = """name: MenuProbe
version: '1.0'
main: lab.MenuProbe
api-version: '1.21'
folia-supported: true
commands:
  menuprobe: {}
"""
REFUSAL = "Thread failed main thread check: Cannot open inventory off the viewer's owning region."


def launch(root, phase, jars, delay, players):
    with patch.object(boot, "JAVA", [boot.JAVA[0], "-Dlab.menu=true", *boot.JAVA[1:]]):
        result = boot.boot(root, phase, jars, delay, players)
    log = (root.parent / (phase + ".log")).read_text(errors="replace")
    if (result["workers"] != 4 or result["exit"] != 0 or not result["stopped"]
            or log.count(REFUSAL) != 4 or result["unsafe_diagnostics"] != 4
            or log.count("[MenuProbe] MENU_OK") != 1 or log.count("MENU_WINDOWS 2 0") != 1
            or "AssertionError" in log or "Could not pass event" in log):
        raise ValueError(f"Unexpected {phase} menu result. Inspect {root.parent / (phase + '.log')}")
    result["menus"] = {"expected_owner_refusals": 4, "unexpected_owner_errors": 0,
                       "owner_opens": 2, "remote_opens": 0, "preserved_view": True}
    return result


def run(args):
    os.umask(0o077)
    if boot.digest(args.mojang) != boot.MC["26.4.1"]:
        raise ValueError("Expected Minecraft 26.4.1")
    args.out.mkdir(mode=0o700)
    classes = args.out / "classes"
    classpath = os.pathsep.join(map(str, sorted(args.libraries.rglob("*.jar"))))
    subprocess.run(["javac", "-proc:none", "--release", "25", "-cp", classpath, "-d", classes,
                    Path(__file__).with_name("MenuProbe.java")], check=True)
    (classes / "plugin.yml").write_text(DESCRIPTOR)
    probe = args.out / "MenuProbe.jar"
    subprocess.run(["jar", "--create", "--file", probe, "--date=2026-01-01T00:00:00Z",
                    "-C", classes, "."], check=True)
    args.jars, args.profiles, args.region = [probe], None, True
    args.players, args.delay, args.out = "menus", None, args.out / "run"
    boot.main(args, runner=launch)


if __name__ == "__main__":
    parser = ArgumentParser(description=__doc__)
    for key in ("server", "mojang", "eula", "libraries", "out"):
        parser.add_argument(key, type=Path)
    run(parser.parse_args())
