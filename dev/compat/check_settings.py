"""Exercise bridged global world settings from an unmarked legacy plugin, twice.

The probe calls setPVP (the Multiverse-Core enable path), the string and
typed gamerule forms, spawn limits, ticks-per-spawn and hardcore from its
enable path and from an async callback, then verifies the applied values
on the global tick. Both boots must apply every value with no global
region refusal.
"""
from argparse import ArgumentParser
import os
from pathlib import Path
import subprocess
import sys
from unittest.mock import patch

import boot

HERE = Path(__file__).resolve().parent
sys.path.insert(0, str(HERE.parent / "legacy"))
from fingerprint import fingerprint

DESCRIPTOR = """name: SettingsProbe
version: '1.0'
main: lab.SettingsProbe
api-version: '1.21'
"""


def launch(root, phase, jars, delay, players):
    flags = ["-Dlab.settings=true", "-Dlab.restart=" + str(phase == "restart").lower()]
    with patch.object(boot, "JAVA", [boot.JAVA[0], *flags, *boot.JAVA[1:]]):
        result = boot.boot(root, phase, jars, delay, players)
    log = (root.parent / (phase + ".log")).read_text(errors="replace")
    probe = result["jar_results"].get("SettingsProbe")
    status = probe.get("status") if isinstance(probe, dict) else probe
    if (result["workers"] != 4 or result["exit"] != 0 or not result["stopped"]
            or log.count("SETTINGS_OK") != 1 or "SETTINGS_FAILURE" in log
            or "Cannot modify server settings" in log
            or status != "started"):
        raise ValueError(f"Unexpected {phase} settings result. Inspect {root.parent / (phase + '.log')}")
    result["settings"] = {"applied": True, "refusals": 0}
    return result


def run(args):
    os.umask(0o077)
    if boot.digest(args.mojang) != boot.MC["26.4.1"]:
        raise ValueError("Expected Minecraft 26.4.1")
    args.out.mkdir(mode=0o700)
    classes = args.out / "classes"
    # The string gamerule methods carry JetBrains annotations, which the
    # extracted runtime library tree does not ship; borrow the compile-only
    # annotations jar from the local Gradle cache like other lab compiles.
    annotations = sorted(Path.home().glob(
        ".gradle/caches/modules-2/files-2.1/org.jetbrains/annotations/**/annotations-*.jar"))
    if not annotations:
        raise ValueError("Need org.jetbrains:annotations in the Gradle cache to compile the probe")
    classpath = os.pathsep.join(
        [*map(str, sorted(args.libraries.rglob("*.jar"))), str(annotations[-1])])
    subprocess.run(["javac", "-proc:none", "--release", "25", "-cp", classpath, "-d", classes,
                    HERE / "SettingsProbe.java"], check=True)
    (classes / "plugin.yml").write_text(DESCRIPTOR)
    probe = args.out / "SettingsProbe.jar"
    subprocess.run(["jar", "--create", "--file", probe, "--date=2026-01-01T00:00:00Z",
                    "-C", classes, "."], check=True)
    profiles = args.out / "profiles.properties"
    profiles.write_text(f"SettingsProbe=owner-and-async:{fingerprint(probe)}\n")
    args.jars, args.profiles, args.region = [probe], profiles, True
    args.players, args.delay, args.out = False, 6, args.out / "run"
    boot.main(args, runner=launch)
    print("PASS bridged global world settings on first boot and restart")


if __name__ == "__main__":
    parser = ArgumentParser(description=__doc__)
    for key in ("server", "mojang", "eula", "libraries", "out"):
        parser.add_argument(key, type=Path)
    run(parser.parse_args())
