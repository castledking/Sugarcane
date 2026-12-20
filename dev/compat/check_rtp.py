"""BetterRTP 3.4.2-1 transfer, cancellation and landing checks in disposable copies."""
import argparse
import json
import os
from pathlib import Path
import re
import shutil
import subprocess

import boot

HERE = Path(__file__).resolve().parent


def build(root, libraries, rtp):
    classes = root / "classes"
    cp = os.pathsep.join(map(str, [rtp, *sorted(libraries.rglob("*.jar"))]))
    subprocess.run(["javac", "-proc:none", "-cp", cp, "-d", classes, HERE / "RtpProbe.java"], check=True)
    (classes / "plugin.yml").write_text("name: RtpProbe\nmain: lab.RtpProbe\nversion: '1'\n"
                                       "depend: [BetterRTP]\nfolia-supported: true\napi-version: '26.4.1'\n")
    probe = root / "RtpProbe.jar"
    subprocess.run(["jar", "--create", "--file", probe, "--date=2026-01-01T00:00:00Z",
                    "-C", classes, "."], check=True)
    return probe


def run(root, phase, jars, delay, players):
    probe = root.parent.parent / "RtpProbe.jar"
    target = root / "plugins" / probe.name
    if phase == "first":
        shutil.copyfile(probe, target)
    if boot.digest(target) != boot.digest(probe):
        raise ValueError("Changed observer")
    cmd = boot.BOX + [root, "/lab", "--chdir", "/lab",
                      "--ro-bind", HERE / "rtp_players.py", "/test/players.py",
                      "--ro-bind", HERE.parent / "region-tests/client.py", "/test/client.py",
                      "python3", "-Bu", "/test/players.py", phase, "java", "-Dlab.rtp=true", *boot.JAVA[1:]]
    log = root.parent / (phase + ".log")
    with log.open("xb") as stream:
        result = subprocess.run(cmd, stdout=stream, stderr=subprocess.STDOUT, timeout=220)
    report = boot.summarize(log, result.returncode, jars)
    report["observer"] = boot.describe(probe)
    return report


def check(result, log):
    obs = result["rtp"]
    if (not result["ready"] or not result["stopped"] or result["exit"] or result["workers"] != 4
            or result["unsafe_diagnostics"] or result["jar_results"]["BetterRTP"]["status"] != "started"
            or not obs["origin_ok"] or not obs["veto_held"] or obs["landed"] != [True, True]
            or obs["connected"] != [True, True]):
        raise ValueError("Incomplete BetterRTP transfer or lifecycle")
    if (log.count("RTP_VETO owner=true") != 1 or log.count("BetterRTP teleport did not complete") != 1
            or log.count("RTP_POST ") != 2 or re.search(
                r"SQL(ite)?Exception|Could not pass event|generated an exception|BetterRTP operation failed|"
                r"Cannot wait for chunk|\[RtpProbe\].*ERROR|\[\d+:\d+:\d+ ERROR\]", log)):
        raise ValueError("Check veto, plugin errors and post events")
    for name in ("FieldTest", "RidgeTest"):
        if log.count(f"RTP_POST {name} arrived=true clear=true solid=true") != 1:
            raise ValueError("Missing safe arrival for " + name)


def check_restart(first, log):
    for player, expected in zip(("FieldTest", "RidgeTest"), first["rtp"]["end"], strict=True):
        match = re.search(rf"{player}\[/127\.0\.0\.1:[0-9]+\] logged in .*?\[minecraft:overworld\]([^)]*)\)", log)
        if not match or [float(n) for n in match[1].split(",")] != expected:
            raise ValueError("Restart position differs for " + player)


def main(a):
    os.umask(0o077)
    a.out.mkdir(mode=0o700)
    if boot.digest(a.rtp) != "aa85636dfd82bf53d336b67e713beb865aee4be00140f15bcfddcfecf23376b0":
        raise ValueError("Expected BetterRTP 3.4.2-1")
    build(a.out, a.libraries, a.rtp)
    a.region, a.players, a.delay, a.jars = True, False, 0, [a.rtp]
    a.out = a.out / "run"
    boot.main(a, runner=run)
    report = json.loads((a.out / "result.json").read_text())
    for phase in ("first", "restart"):
        check(report[phase], (a.out / (phase + ".log")).read_text(errors="replace"))
    check_restart(report["first"], (a.out / "restart.log").read_text(errors="replace"))
    print("PASS BetterRTP veto, retry, arrival, landing and restart")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    for name in ("server", "mojang", "eula", "libraries", "profiles", "rtp", "rtp_config", "out"):
        parser.add_argument(name, type=lambda p: Path(p).resolve())
    parser.add_argument("--rtp-no-queue", action="store_true")
    main(parser.parse_args())
