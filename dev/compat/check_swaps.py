"""Run isolated Allium JAR swap, Skript script reload or legacy material tests on 26.4.1."""
import argparse
from functools import partial
import json
import os
from pathlib import Path
import re
import shutil
import subprocess
import sys

import boot
import reload_players

HERE = Path(__file__).resolve().parent
sys.path.insert(0, str(HERE.parent / "legacy"))
from fingerprint import fingerprint

NAMES = ("FieldTest", "RidgeTest")
PINS = {
    "ExperienceTome": "301e2c06a44c40625c74e8ae0789f3a134457c9a75ed4b6d4f5368fda8622d25",
    "PurpurBars": "70d3ba836f60d092fcac05fe4db9ee2b721337cabe77679c627503b9d0b8d280",
    "MendingBeGone": "ed87da678d79037ada756ac0fd41bb5d4660adc12731271c4ec259dca1802a6c",
}
MODES = {"hotswap": ("ServerManager", "hot"), "reload": ("Skript", "reload"), "material": ("ExperienceTome", "materials")}


def run(root, phase, jars, delay, players, *, mode, replacement, digest):
    if mode == "hotswap":
        (root / "plugins/ServerManager").mkdir(exist_ok=True)
        shutil.copyfile(root / "plugins/Allium.jar", root / "original.jar")
        shutil.copyfile(replacement, root / "next.jar")
        if boot.digest(root / "next.jar") != digest:
            raise ValueError("Replacement changed")
    elif mode == "reload" and phase == "first":
        path = root / "plugins/Skript/scripts/relay.sk"
        path.parent.mkdir(parents=True)
        path.write_text(reload_players.script(1))
    cmd = boot.BOX[:-1] + ["--hostname", "localhost", boot.BOX[-1], root, "/lab", "--chdir", "/lab",
                           "--ro-bind", HERE / "stock_players.py", "/test/stock_players.py",
                           "--ro-bind", HERE.parent / "region-tests/client.py", "/test/client.py",
                           "--ro-bind", HERE / (mode + "_players.py"), "/test/players.py",
                           "python3", "-Bu", "/test/players.py", phase] + boot.JAVA
    log = root.parent / (phase + ".log")
    with log.open("xb") as stream:
        proc = subprocess.run(cmd, stdout=stream, stderr=subprocess.STDOUT, timeout=210)
    state = boot.summarize(log, proc.returncode, jars)
    if mode == "hotswap":
        state["replacement_sha256"] = digest
        expected = next(j["sha256"] for j in jars if j["name"] == "Allium")
        if boot.digest(root / "plugins/Allium.jar") != expected:
            raise ValueError("Rollback did not restore the original JAR")
    return state


def clients(rows):
    if len(rows) != 2 or any(not row["connected"] or row["position"] != [4104.5 + i * 8192, -60, 8.5]
                              for i, row in enumerate(rows)):
        raise ValueError("Expected two connected players at their distant destinations")


def verify_hot(sample, log, first):
    counts = {"[Allium] Enabling Allium": 3, "[Allium] Disabling Allium": 3,
              "[Allium] Allium disabled.": 3, "[Allium] HOTPROBE ": 2,
              "FieldTest issued server command: /sm pm reload Allium": 2 if first else 0}
    if any(log.count(msg) != n for msg, n in counts.items()):
        raise ValueError("Unexpected reload sequence")
    for key in ("before", "next", "original"):
        clients(sample[key])
    for i, name in enumerate(NAMES):
        previous = []
        for key in ("before", "next", "original"):
            row = sample[key][i]
            packets = row["trees"]
            expected = key == "next"
            if (packets[:len(previous)] != previous or len(packets) <= len(previous) or packets[-1] != expected
                    or row["seen"] != ([f"extra AlliumRevisionB-{name} text"] if expected else [])
                    or log.count("[Allium] HOTPROBE " + name) != 1):
                raise ValueError(f"Wrong command visibility or execution for {name} at {key}")
            previous = packets


def verify_items(sample, log, first):
    clients(sample)
    for name, xp, row in zip(NAMES, (160, 315), sample):
        seen = re.findall(r"\[MaterialProbe\] TOME " + name + r" amount=(\d+) xp=(\d+)", log)
        deposit, empty = (str(xp), "0"), ("0", str(xp))
        bars = row["bars"]
        if (seen != ([empty, deposit] if first else [deposit, empty]) * 2
                or log.count(f"[MaterialProbe] ENCHANT {name} 0 3 2 0 3") != 1
                or log.count(f"[MaterialProbe] BARS {name} GRAY_DYE BELL") != 1
                or len(row["windows"]) != 2 or [b[0] for b in bars] != [0, 1] or bars[0][1] != bars[1][1]):
            raise ValueError("Wrong item, XP or boss bar state for " + name)


def check(folder, mode):
    report = json.loads((folder / "result.json").read_text())
    if (report["minecraft"] != "26.4.1" or report["network"] != "isolated" or report["players"] != 2
            or len(report["profiles"]) != 2 or report["profiles"][0] != "admission.default=strict"
            or not report["profiles"][1].startswith(MODES[mode][0] + "=owner-and-async:")):
        raise ValueError("Wrong environment or profile")
    archives = {p["name"]: p["sha256"] for p in report["plugins"]}
    if mode == "material" and (not archives.pop("MaterialProbe", None) or archives != PINS):
        raise ValueError("Wrong material plugins")
    for phase in ("first", "restart"):
        state = report[phase]
        log = (folder / (phase + ".log")).read_text()
        first = phase == "first"
        if (state["exit"] or not state["ready"] or not state["stopped"] or state["workers"] != 4
                or state["unsafe_diagnostics"] or "ERROR]:" in log or "ConcurrentModificationException" in log
                or "Could not pass event" in log or "Command exception" in log):
            raise ValueError("Server error during " + phase)
        for name, row in state["jar_results"].items():
            # boot.assess treats the two intentional disables as an early disable.
            status = "failed-or-disabled" if mode == "hotswap" and name == "Allium" else "started"
            if (row["status"] != status or not row["disabled_at_stop"] or row["lifecycle_error"]
                    or row["plugin_errors"] or row["event_or_task_error"] or row["owner_denied"]):
                raise ValueError("Plugin error in " + name)
        sample = json.loads((folder / "world-copy" / (phase + "-" + MODES[mode][1] + ".json")).read_text())
        if mode == "hotswap":
            verify_hot(sample, log, first)
        elif mode == "material":
            verify_items(sample, log, first)
        else:
            clients(sample["clients"])
            start = 1 if first else 3
            expected = [[[f"Revision-{n}-{name}"] for name in NAMES] for n in range(start, start + 3)]
            if sample["replies"] != expected or log.count("Successfully reloaded relay.sk") != 2:
                raise ValueError("Stale or duplicate Skript reply")


def main():
    os.umask(0o077)
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("mode", choices=MODES)
    for name in ("server", "mojang", "eula", "out"):
        parser.add_argument(name, type=Path)
    parser.add_argument("jars", nargs="+", type=Path)
    parser.add_argument("--replacement", type=Path)
    parser.add_argument("--libraries", type=Path)
    args = parser.parse_args()
    jars = {boot.describe(p)["name"]: p for p in args.jars}
    digest = None
    if args.mode == "hotswap":
        if (set(jars) != {"ServerManager", "Allium"} or jars["Allium"].name != "Allium.jar"
                or not args.replacement or boot.describe(args.replacement)["name"] != "Allium"):
            parser.error("Supply ServerManager.jar, Allium.jar and --replacement with the command fixture")
        digest = boot.digest(args.replacement)
        if digest == boot.digest(jars["Allium"]):
            parser.error("Expected two different Allium builds")
    elif args.mode == "material":
        if not args.libraries or {k: boot.digest(v) for k, v in jars.items()} != PINS:
            parser.error("Use the three pinned builds and --libraries")
    elif set(jars) != {"Skript"} or boot.describe(jars["Skript"])["version"] != "2.17.2":
        parser.error("Supply Skript 2.17.2")
    folder = args.out.resolve()
    folder.mkdir(mode=0o700)
    if args.mode == "material":
        classes = folder / "classes"
        cp = os.pathsep.join(map(str, [*args.jars, *sorted(args.libraries.rglob("*.jar"))]))
        subprocess.run(["javac", "-proc:none", "--release", "25", "-cp", cp, "-d", classes, HERE / "MaterialProbe.java"], check=True)
        (classes / "plugin.yml").write_text("name: MaterialProbe\nversion: '1'\nmain: lab.MaterialProbe\napi-version: '26.4.1'\n"
                                            "folia-supported: true\ndepend: [ExperienceTome, PurpurBars, MendingBeGone]\n"
                                            "commands:\n  materialprobe: {}\n")
        probe = folder / "MaterialProbe.jar"
        subprocess.run(["jar", "--create", "--file", probe, "--date=2026-01-01T00:00:00Z", "-C", classes, "."], check=True)
        args.jars.append(probe)
    name = MODES[args.mode][0]
    args.profiles = folder / "profiles.properties"
    args.profiles.write_text(f"admission.default=strict\n{name}=owner-and-async:{fingerprint(jars[name])}\n")
    args.out = folder / "run"
    args.region, args.players, args.delay = True, True, 0
    boot.main(args, runner=partial(run, mode=args.mode, replacement=args.replacement, digest=digest))
    check(args.out, args.mode)
    print("PASS", args.mode)


if __name__ == "__main__":
    main()
