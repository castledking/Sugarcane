"""Check stock GP 16.18.8 accruals with GPAccruals 1.1 on Canvas 26.4.1."""
import argparse
import json
import os
from pathlib import Path
import re
import subprocess

import boot

HERE = Path(__file__).resolve().parent
TOOLS = Path(boot.__file__).resolve().parent
PINS = {
    "GriefPrevention": "83d199575808ddbab49de36990b99ed1e5549a8c4e844a9906ac30e90fe51701",
    "GPAccruals": "7a2641bc4953c2904acc6aad1c2ff94c9cb7713f979d075e34e7f91060fdd4f1",
}
RULES = [
    "admission.default=strict",
    "GriefPrevention=owner-and-async:60ed1a49a6afeae4531f56d7462f2417f62fda624a260ea0f6c4a2b5664b6df8",
    "GPAccruals=owner-and-async:bd5a6ecc85dc43d6838b8fa26ba8d587ead087f67bfeccbe61d99bf1fcac59fc",
]


def run(root, phase, jars, delay, players):
    if phase == "first":
        gp = root / "plugins/GriefPreventionData/config.yml"
        gp.parent.mkdir()
        gp.write_text("GriefPrevention:\n  Claims:\n    AccruedIdlePercent: 50\n")
        cfg = root / "plugins/GPAccruals/config.yml"
        cfg.parent.mkdir()
        cfg.write_text("accruals:\n  increment:\n    faster: 120\n    fastest: 240\n"
                       "  maxcap:\n    more: 130\n    most: 150\n")
    cmd = boot.BOX[:-1] + ["--hostname", "localhost", boot.BOX[-1], root, "/lab", "--chdir", "/lab",
                           "--ro-bind", TOOLS / "stock_players.py", "/test/stock_players.py",
                           "--ro-bind", TOOLS.parent / "region-tests/client.py", "/test/client.py",
                           "--ro-bind", HERE / "accrual_players.py", "/test/players.py",
                           "python3", "-Bu", "/test/players.py", phase] + boot.JAVA
    log = root.parent / (phase + ".log")
    with log.open("xb") as stream:
        result = subprocess.run(cmd, stdout=stream, stderr=subprocess.STDOUT, timeout=190)
    return boot.summarize(log, result.returncode, jars)


def verify_actions(log, sample, first):
    if sample != [dict(position=[x, -60, 10.5], connected=True) for x in (4104.5, 12296.5)]:
        raise ValueError("Players disconnected or did not reach both regions")
    if log.count("[AccrualProbe] PULSE actual-parent") != 3:
        raise ValueError("Expected exactly three accelerated global callbacks")
    for name, cap, active, idle, balances in [
        ("FieldTest", 150, 40, 20, [100, 140, 150, 150] if first else [150, 150, 150, 150]),
        ("RidgeTest", 80000, 16, 8, [100, 116, 124, 124] if first else [124, 140, 148, 148]),
    ]:
        observed = re.findall(r"\[AccrualProbe\] (BALANCE|AWARD) " + name + r" ([^\r\n]*)", log)
        expected = [("BALANCE", f"0 {balances[0]} cap={cap}")]
        for step, award in enumerate((active, idle, active), 1):
            expected += [("AWARD", f"{award} idle={'true' if step == 2 else 'false'} cancelled={'true' if step == 3 else 'false'}"),
                         ("BALANCE", f"{step} {balances[step]} cap={cap}")]
        if observed != expected:
            raise ValueError(f"Wrong grant, limit, idle adjustment, cancellation or saved balance for {name}: {observed}")


def check(folder):
    report = json.loads((folder / "result.json").read_text())
    jars = {p["name"]: p["sha256"] for p in report["plugins"]}
    if (not jars.pop("AccrualProbe", None) or jars != PINS or report["minecraft"] != "26.4.1"
            or report["network"] != "isolated" or report["players"] != 2 or report["profiles"] != RULES):
        raise ValueError("Wrong test inputs")
    for phase in ("first", "restart"):
        log = (folder / (phase + ".log")).read_text()
        state = report[phase]
        if (not state["ready"] or not state["stopped"] or state["exit"] or state["unsafe_diagnostics"]
                or state["workers"] != 4 or any(s in log for s in (" ERROR]:", "Could not pass event",
                                                                 "generated an exception", "denied ("))):
            raise ValueError(f"Lifecycle or ownership error during {phase}")
        for name in [*PINS, "AccrualProbe"]:
            row = state["jar_results"][name]
            if row["status"] != "started" or not row["disabled_at_stop"] or row["event_or_task_error"] or row["owner_denied"]:
                raise ValueError("Plugin error in " + name)
        verify_actions(log, json.loads((folder / "world-copy" / (phase + "-accrual.json")).read_text()), phase == "first")


def main():
    os.umask(0o077)
    parser = argparse.ArgumentParser(description=__doc__)
    for name in ("server", "mojang", "eula", "libraries", "out"):
        parser.add_argument(name, type=Path)
    parser.add_argument("jars", nargs=2, type=Path)
    args = parser.parse_args()
    if {boot.describe(p)["name"]: boot.digest(p) for p in args.jars} != PINS:
        parser.error("Use the two pinned JARs")
    args.out.mkdir(mode=0o700)
    classes = args.out / "classes"
    cp = os.pathsep.join(map(str, [*args.jars, *sorted(args.libraries.rglob("*.jar"))]))
    subprocess.run(["javac", "-proc:none", "--release", "25", "-cp", cp, "-d", classes,
                    HERE / "AccrualProbe.java"], check=True)
    (classes / "plugin.yml").write_text("name: AccrualProbe\nversion: '1'\nmain: lab.AccrualProbe\napi-version: '26.4.1'\n"
                                        "folia-supported: true\ndepend: [GriefPrevention, GPAccruals]\n"
                                        "commands:\n  accrualprobe: {}\n")
    probe = args.out / "AccrualProbe.jar"
    subprocess.run(["jar", "--create", "--file", probe, "--date=2026-01-01T00:00:00Z", "-C", classes, "."], check=True)
    args.jars.append(probe)
    args.profiles = args.out / "profiles.properties"
    args.profiles.write_text("\n".join(RULES) + "\n")
    args.out = args.out / "run"
    args.region, args.players, args.delay = True, True, 0
    boot.main(args, runner=run)
    check(args.out)
    print("PASS stock GP accruals")


if __name__ == "__main__":
    main()
