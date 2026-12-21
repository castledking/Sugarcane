"""Technical Minecraft bench (TNT scenarios) on Canvas 26.4.1, first boot only by design."""
import argparse
import os
from pathlib import Path
import subprocess
from unittest.mock import patch

import boot

HERE = Path(__file__).resolve().parent
LAB = Path(boot.__file__).resolve().parent


def run(root, phase, jars, delay, players):
    flags = ["-Dlab.techbench=true"]
    if os.environ.get("TECH_JFR"):
        flags.append("-XX:StartFlightRecording=settings=/test/alloc.jfc,maxsize=1g,"
                     f"filename=/lab/{os.environ['TECH_JFR']},dumponexit=true")
    players_file = os.environ.get("TECH_PLAYERS", "tech_players.py")
    if phase != "first":
        with patch.object(boot, "JAVA", [boot.JAVA[0], *flags, *boot.JAVA[1:]]):
            return boot.boot(root, phase, jars, delay, False)
    java = [boot.JAVA[0], *flags, *boot.JAVA[1:]]
    cpus = os.environ.get("TECH_CPUS", "2")
    java = ["-Xmx2G" if s.startswith("-Xmx") else f"-XX:ActiveProcessorCount={cpus}" if "ActiveProcessorCount" in s
            else s for s in java]
    if os.environ.get("TECH_SIM"):
        # Wide fixtures (piston wall spans ~180 blocks) need every row in
        # ticking range; lab default simulation-distance=3 leaves outer
        # rows loaded but never block-ticked, silently undercounting work.
        props_path = Path(root) / "server.properties"
        props = props_path.read_text()
        import re as _re2
        props = _re2.sub(r"simulation-distance=\d+", f"simulation-distance={os.environ['TECH_SIM']}", props)
        props = _re2.sub(r"view-distance=\d+", f"view-distance={os.environ['TECH_SIM']}", props)
        props_path.write_text(props)
    if os.environ.get("TECH_THREADS"):
        cfg = Path(root) / "config/paper-global.yml"
        if cfg.exists():
            text = cfg.read_text()
            import re as _re
            cfg.write_text(_re.sub(r"(threaded-regions:[\s\S]*?threads: )\d+",
                                   rf"\g<1>{os.environ['TECH_THREADS']}", text, count=1))
    jfc_bind = []
    if os.environ.get("TECH_JFR"):
        # Profile settings with unthrottled allocation sampling (300/s default
        # is far too sparse for a ~400 MB/s allocation workload).
        import shutil
        java_home = Path(shutil.which(boot.JAVA[0]) or os.environ["JAVA_HOME"]).resolve().parent.parent \
            if not str(boot.JAVA[0]).startswith("/") else Path(boot.JAVA[0]).resolve().parent.parent
        jfc = (java_home / "lib/jfr/profile.jfc").read_text().replace(
            '<setting name="throttle" control="allocation-profiling">300/s</setting>',
            '<setting name="throttle" control="allocation-profiling">20000/s</setting>')
        jfc_path = root.parent / "alloc.jfc"
        jfc_path.write_text(jfc)
        jfc_bind = ["--ro-bind", jfc_path, "/test/alloc.jfc"]
    cmd = boot.BOX[:-1] + ["--hostname", "localhost", boot.BOX[-1], root, "/lab", "--chdir", "/lab",
                           *jfc_bind,
                           "--ro-bind", LAB / "stock_players.py", "/test/stock_players.py",
                           "--ro-bind", LAB.parent / "region-tests/client.py", "/test/client.py",
                           "--ro-bind", HERE / players_file, "/test/players.py",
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
                    "-d", classes, HERE / "TechBench.java"], check=True)
    (classes / "plugin.yml").write_text("name: TechBench\nversion: '1'\nmain: lab.TechBench\napi-version: '26.4'\n"
                                        "folia-supported: true\ncommands:\n  techbench: {}\n")
    probe = args.out / "TechBench.jar"
    subprocess.run(["jar", "--create", "--file", probe, "--date=2026-01-01T00:00:00Z", "-C", classes, "."], check=True)
    args.out = args.out / "run"
    args.region, args.players, args.delay, args.jars = True, True, 0, [probe]
    args.profiles, args.auto = None, True
    boot.main(args, runner=run)
    log = (args.out / "first.log").read_text(errors="replace")
    for line in log.splitlines():
        if "TECHBENCH" in line:
            print(line[line.index("TECHBENCH"):])


if __name__ == "__main__":
    main()
