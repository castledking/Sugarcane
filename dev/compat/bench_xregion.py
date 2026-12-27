"""Two-region hopper regression: cross-region push no-ops safely, control transfers.

Places a full hopper at the last block column its region owns, facing a chest
one block east across the boundary (destination unowned and not ticking), and
verifies no items move, nothing is lost, and no TickThread violations are
logged. A same-region hopper-to-chest control must transfer at vanilla rate.
"""
import argparse
import os
from pathlib import Path
import subprocess
from unittest.mock import patch

import boot

HERE = Path(__file__).resolve().parent
LAB = Path(boot.__file__).resolve().parent


def run(root, phase, jars, delay, players):
    flags = ["-Dlab.hopperbench=true"]
    if phase != "first":
        with patch.object(boot, "JAVA", [boot.JAVA[0], *flags, *boot.JAVA[1:]]):
            return boot.boot(root, phase, jars, delay, False)
    java = [boot.JAVA[0], *flags, *boot.JAVA[1:]]
    java = ["-Xmx1250M" if s.startswith("-Xmx") else "-XX:ActiveProcessorCount=2" if "ActiveProcessorCount" in s
            else s for s in java]
    cmd = boot.BOX[:-1] + ["--hostname", "localhost", boot.BOX[-1], root, "/lab", "--chdir", "/lab",
                           "--ro-bind", LAB / "stock_players.py", "/test/stock_players.py",
                           "--ro-bind", LAB.parent / "region-tests/client.py", "/test/client.py",
                           "--ro-bind", HERE / "xregion_players.py", "/test/players.py",
                           "python3", "-Bu", "/test/players.py", phase] + java
    log_file = root.parent / (phase + ".log")
    with log_file.open("xb") as stream:
        completed = subprocess.run(cmd, stdout=stream, stderr=subprocess.STDOUT, timeout=600)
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
                    "-d", classes, HERE / "HopperBench.java"], check=True)
    (classes / "plugin.yml").write_text("name: HopperBench\nversion: '1'\nmain: lab.HopperBench\napi-version: '26.4'\n"
                                        "folia-supported: true\ncommands:\n  hopperbench: {}\n")
    probe = args.out / "HopperBench.jar"
    subprocess.run(["jar", "--create", "--file", probe, "--date=2026-01-01T00:00:00Z", "-C", classes, "."], check=True)
    args.out = args.out / "run"
    args.region, args.players, args.delay, args.jars = True, True, 0, [probe]
    args.profiles, args.auto = None, True
    boot.main(args, runner=run)
    log = (args.out / "first.log").read_text(errors="replace")
    violations = 0
    for line in log.splitlines():
        if "HOPPERBENCH" in line:
            print(line[line.index("HOPPERBENCH"):])
        if "ThreadViolationException" in line or "Cannot read world asynchronously" in line:
            violations += 1
    print("XREGION tick_thread_violations=" + str(violations))


if __name__ == "__main__":
    main()
