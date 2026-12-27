"""Compat-layer overhead bench: same probe jar as native Folia plugin vs legacy-admitted.

Mode native declares folia-supported (no Sugarcane session); mode routed omits
it so default admission creates an OWNER_AND_ASYNC session and every audited
Bukkit entry point passes through LegacyCompat routing.
"""
import argparse
import os
from pathlib import Path
import subprocess
from unittest.mock import patch

import boot

HERE = Path(__file__).resolve().parent
LAB = Path(boot.__file__).resolve().parent
NATIVE = False


def run(root, phase, jars, delay, players):
    flags = ["-Dlab.compatbench=true", f"-Dlab.compatbench.native={'true' if NATIVE else 'false'}"]
    if phase != "first":
        with patch.object(boot, "JAVA", [boot.JAVA[0], *flags, *boot.JAVA[1:]]):
            return boot.boot(root, phase, jars, delay, False)
    java = [boot.JAVA[0], *flags, *boot.JAVA[1:]]
    java = ["-Xmx1250M" if s.startswith("-Xmx") else "-XX:ActiveProcessorCount=2" if "ActiveProcessorCount" in s
            else s for s in java]
    cmd = boot.BOX[:-1] + ["--hostname", "localhost", boot.BOX[-1], root, "/lab", "--chdir", "/lab",
                           "--ro-bind", LAB / "stock_players.py", "/test/stock_players.py",
                           "--ro-bind", LAB.parent / "region-tests/client.py", "/test/client.py",
                           "--ro-bind", HERE / "compat_players.py", "/test/players.py",
                           "python3", "-Bu", "/test/players.py", phase] + java
    log_file = root.parent / (phase + ".log")
    with log_file.open("xb") as stream:
        completed = subprocess.run(cmd, stdout=stream, stderr=subprocess.STDOUT, timeout=600)
    return boot.summarize(log_file, completed.returncode, jars)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    for name in ("server", "mojang", "eula", "libraries", "out"):
        parser.add_argument(name, type=lambda value: Path(value).resolve())
    parser.add_argument("--mode", choices=("native", "routed"), required=True)
    args = parser.parse_args()
    global NATIVE
    NATIVE = args.mode == "native"
    if boot.digest(args.mojang) != boot.MC["26.4.1"]:
        parser.error("Use Minecraft 26.4.1")
    os.umask(0o077)
    args.out.mkdir(mode=0o700, parents=True)
    classes = args.out / "classes"
    cp = os.pathsep.join(map(str, sorted(args.libraries.rglob("*.jar"))))
    subprocess.run(["javac", "-J-Xmx384M", "-proc:none", "--release", "25", "-cp", cp,
                    "-d", classes, HERE / "CompatBench.java"], check=True)
    folia_line = "folia-supported: true\n" if NATIVE else ""
    (classes / "plugin.yml").write_text("name: CompatBench\nversion: '1'\nmain: lab.CompatBench\napi-version: '26.4'\n"
                                        + folia_line + "commands:\n  compatbench: {}\n")
    probe = args.out / "CompatBench.jar"
    subprocess.run(["jar", "--create", "--file", probe, "--date=2026-01-01T00:00:00Z", "-C", classes, "."], check=True)
    args.out = args.out / "run"
    args.region, args.players, args.delay, args.jars = True, True, 0, [probe]
    args.profiles, args.auto = None, True
    boot.main(args, runner=run)
    log = (args.out / "first.log").read_text(errors="replace")
    for line in log.splitlines():
        if "COMPATBENCH" in line:
            print(line[line.index("COMPATBENCH"):])


if __name__ == "__main__":
    main()
