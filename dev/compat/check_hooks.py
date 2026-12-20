"""Check Skript placeholders, WorldGuardExtraFlagsPlus and combat timers on 26.4.1."""
import argparse
import json
import os
from pathlib import Path
import re
import shutil
import subprocess

import boot

HERE = Path(__file__).resolve().parent
PINS = json.loads((HERE / "hooks.json").read_text())
RULES = [
    "admission.default=strict",
    "Skript=owner-and-async:4db8bbaa9a60a8db486ec695f42a65d0aff6c786129779b7da33ba6ddb42b136",
    "skript-placeholders=owner-and-async:5f3ac96ecc3246aec6e851e4306116b48c80d9e6b0a8e64ae9fbf8d2152983d3",
]
NAMES = ("FieldTest", "RidgeTest")


def run(root, phase, jars, delay, players):
    if phase == "first":
        script = root / "plugins/Skript/scripts/identity.sk"
        script.parent.mkdir(parents=True)
        shutil.copyfile(HERE / "identity.sk", script)
    cmd = boot.BOX[:-1] + ["--hostname", "localhost", boot.BOX[-1], root, "/lab", "--chdir", "/lab",
                           "--ro-bind", HERE / "stock_players.py", "/test/stock_players.py",
                           "--ro-bind", HERE.parent / "region-tests/client.py", "/test/client.py",
                           "--ro-bind", HERE / "hook_players.py", "/test/players.py",
                           "python3", "-Bu", "/test/players.py", phase] + boot.JAVA
    log = root.parent / (phase + ".log")
    with log.open("xb") as stream:
        result = subprocess.run(cmd, stdout=stream, stderr=subprocess.STDOUT, timeout=200)
    return boot.summarize(log, result.returncode, jars)


def verify_actions(sample, log, first):
    if (sample["distant"] != [[4104.5, -60, 8.5], [12296.5, -60, 8.5]]
            or sample["clients"] != [dict(connected=True, position=[4104.5, -60, z]) for z in (8.5, 10.5)]):
        raise ValueError("Wrong destinations or disconnected player")
    if (log.count("Region flag deny-block-break set on '__global__' to '[STONE]'") != int(first)
            or log.count("Successfully registered internal expansion: sugarprobe [1.7.1]") != 1):
        raise ValueError("Flag or placeholder registration changed")
    observations = re.findall(r"\[HookProbe\] ((?:BREAK|STRIKE|TAG) [^\r\n]+)", log)
    for i, name in enumerate(NAMES):
        replies = sample["replies"]
        if (replies["self"][i] != ["Resolved=member-" + name]
                or replies["other"][i] != ["extra member-" + NAMES[1-i] + " text"]):
            raise ValueError("Wrong placeholder owner or duplicate reply")
        expected = [f"BREAK {name} stone result=false after=STONE", f"BREAK {name} dirt result=true after=AIR",
                    f"TAG before {name}=false"]
        if i == 0:
            expected.append("STRIKE FieldTest damage=1.0")
        expected.extend([f"TAG after {name}=true", f"TAG expired {name}=false"])
        if [line for line in observations if name in line] != expected:
            raise ValueError("Unexpected break or combat sequence for " + name)
    if len(observations) != 11:
        raise ValueError("Unexpected probe event")


def check(folder, paper=False):
    report = json.loads((folder / "result.json").read_text())
    jars = {p["name"]: p["sha256"] for p in report["plugins"]}
    if (not jars.pop("HookProbe", None) or jars != PINS or report["minecraft"] != "26.4.1"
            or report["network"] != "isolated" or report["players"] != 2
            or report["profiles"] != ([] if paper else RULES)):
        raise ValueError("Unexpected plugin or profile")
    for phase in ("first", "restart"):
        state = report[phase]
        log = (folder / (phase + ".log")).read_text()
        if (not state["ready"] or not state["stopped"] or state["exit"] or state["unsafe_diagnostics"]
                or state["workers"] != (None if paper else 4) or "Could not pass event" in log
                or "ERROR]: #!#!" in log or "Command exception:" in log
                or log.count("[PlaceholderAPI] Failed to download anti malware hash check list") != 1):
            raise ValueError("Unexpected startup, event or shutdown error")
        for name in [*jars, "HookProbe"]:
            row = state["jar_results"][name]
            papi = name == "PlaceholderAPI"
            if (row["status"] != ("started-with-errors" if papi else "started") or row["plugin_errors"] != int(papi)
                    or not row["disabled_at_stop"] or row["event_or_task_error"] or row["owner_denied"]):
                raise ValueError("Hook error in " + name)
        sample = json.loads((folder / "world-copy" / (phase + "-hooks.json")).read_text())
        verify_actions(sample, log, phase == "first")


if __name__ == "__main__":
    os.umask(0o077)
    parser = argparse.ArgumentParser(description=__doc__)
    for name in ("server", "mojang", "eula", "libraries", "out"):
        parser.add_argument(name, type=Path)
    parser.add_argument("jars", nargs=len(PINS), type=Path)
    parser.add_argument("--paper", action="store_true")
    args = parser.parse_args()
    paths = {boot.describe(path)["name"]: path for path in args.jars}
    if {name: boot.digest(path) for name, path in paths.items()} != PINS:
        parser.error("Supply the exact builds listed in hooks.json")
    args.out = args.out.resolve()
    args.out.mkdir(mode=0o700)
    classes = args.out / "classes"
    cp = os.pathsep.join(map(str, [*args.jars, *sorted(args.libraries.rglob("*.jar"))]))
    subprocess.run(["javac", "-proc:none", "--release", "25", "-cp", cp, "-d", classes, HERE / "HookProbe.java"], check=True)
    (classes / "plugin.yml").write_text("name: HookProbe\nversion: '1'\nmain: lab.HookProbe\napi-version: '26.4.1'\n"
                                        "folia-supported: true\ndepend: [CombatLogX, BlueSlimeCore]\ncommands:\n  hookprobe: {}\n")
    probe = args.out / "HookProbe.jar"
    subprocess.run(["jar", "--create", "--file", probe, "--date=2026-01-01T00:00:00Z", "-C", classes, "."], check=True)
    args.jars.append(probe)
    args.region, args.players, args.delay = not args.paper, True, 0
    args.profiles = None
    if args.region:
        args.profiles = args.out / "profile.properties"
        args.profiles.write_text("\n".join(RULES) + "\n")
    args.out = args.out / "run"
    boot.main(args, runner=run)
    check(args.out, args.paper)
    print("PASS placeholder identity, block protection and combat timers. Check the log for EntityHandler fallback.")
