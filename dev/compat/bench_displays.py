"""Measure static display grid tick periods on Canvas 26.4.1 (first boot only by design).

Spawns 5,000 then 15,000 static item displays (plus interaction hitboxes on
every second one, like furniture) around one wire player and records region
tick periods from a fixed-rate region task. Prints the stats lines; compare
two server jars by running both and diffing the medians.
"""
import argparse
import os
from pathlib import Path
import subprocess
from unittest.mock import patch

import boot

HERE = Path(__file__).resolve().parent
LAB = Path(boot.__file__).resolve().parent


def extra_flags():
    return ["-Dlab.displaybench.sample=true"] if os.environ.get("DISPLAYBENCH_SAMPLE") else []


def run(root, phase, jars, delay, players):
    if phase != "first":
        # Measurement needs one boot; shut the restart phase down via the default path.
        with patch.object(boot, "JAVA", [boot.JAVA[0], "-Dlab.displaybench=true", *boot.JAVA[1:]]):
            return boot.boot(root, phase, jars, delay, False)
    java = [boot.JAVA[0], "-Dlab.displaybench=true", *extra_flags(), *boot.JAVA[1:]]
    java = ["-Xmx1250M" if s.startswith("-Xmx") else "-XX:ActiveProcessorCount=2" if "ActiveProcessorCount" in s
            else s for s in java]
    cmd = boot.BOX[:-1] + ["--hostname", "localhost", boot.BOX[-1], root, "/lab", "--chdir", "/lab",
                           "--ro-bind", LAB / "stock_players.py", "/test/stock_players.py",
                           "--ro-bind", LAB.parent / "region-tests/client.py", "/test/client.py",
                           "--ro-bind", HERE / "display_players.py", "/test/players.py",
                           "python3", "-Bu", "/test/players.py", phase] + java
    log_file = root.parent / (phase + ".log")
    with log_file.open("xb") as stream:
        completed = subprocess.run(cmd, stdout=stream, stderr=subprocess.STDOUT, timeout=300)
    return boot.summarize(log_file, completed.returncode, jars)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    for name in ("server", "mojang", "eula", "libraries", "out"):
        parser.add_argument(name, type=lambda value: Path(value).resolve())
    args = parser.parse_args()
    if boot.digest(args.mojang) != boot.MC["26.4.1"]:
        parser.error("Use Minecraft 26.4.1")
    os.umask(0o077)
    args.out.mkdir(mode=0o700, parents=True)
    classes = args.out / "classes"
    cp = os.pathsep.join(map(str, sorted(args.libraries.rglob("*.jar"))))
    subprocess.run(["javac", "-J-Xmx384M", "-proc:none", "--release", "25", "-cp", cp,
                    "-d", classes, HERE / "DisplayBench.java"], check=True)
    (classes / "plugin.yml").write_text("name: DisplayBench\nversion: '1'\nmain: lab.DisplayBench\napi-version: '26.4'\n"
                                        "folia-supported: true\ncommands:\n  displaybench: {}\n")
    probe = args.out / "DisplayBench.jar"
    subprocess.run(["jar", "--create", "--file", probe, "--date=2026-01-01T00:00:00Z", "-C", classes, "."], check=True)
    args.out = args.out / "run"
    args.region, args.players, args.delay, args.jars = True, True, 0, [probe]
    args.profiles, args.auto = None, True
    boot.main(args, runner=run)
    log = (args.out / "first.log").read_text(errors="replace")
    for line in log.splitlines():
        if "DISPLAYBENCH" in line:
            print(line[line.index("DISPLAYBENCH"):])


if __name__ == "__main__":
    main()
