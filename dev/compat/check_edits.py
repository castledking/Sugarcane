"""Verify edits by sampling the world independently in two 26.4.1 boots."""
import argparse
from functools import partial
import json
import os
from pathlib import Path
import re
import subprocess
import sys

import yaml

import boot

HERE = Path(__file__).resolve().parent
PINS = {"WorldEdit": {"166365c44bad4cd916200b288cf391d3770e3197d1eca84ff74f3914d933e289",
                      "2c93b35abf43251dc82f07cdf22fc1c9496498228359a31267b797970ad0883e"},
        "FastAsyncWorldEdit": {"7a15d6e1890ad4d28e76cd1dcdd4879ee8b042f31baea334a2e46b740d84f169"}}
DESCRIPTOR = """name: EditProbe
version: '1.0'
main: lab.EditProbe
api-version: '1.21'
folia-supported: true
commands:
  editprobe: {}
"""


def run(root, phase, jars, delay, players, *, fawe_bridge, no_preload, serial_history, barrels):
    if phase == "first" and no_preload:
        config = root / "plugins/FastAsyncWorldEdit"
        config.mkdir()
        settings = "queue:\n  preload-chunk-count: 0\n"
        if serial_history:
            settings += "  parallel-threads: 1\nhistory:\n  send-before-history: false\n"
        (config / "config.yml").write_text(settings)
    if phase == "first" and fawe_bridge:
        with (root / "config/sugarcane-legacy.properties").open("a") as props:
            props.write("bridge.fawe=true\n")
    cmd = boot.BOX + [root, "/lab", "--chdir", "/lab",
                      "--ro-bind", HERE / "stock_players.py", "/test/stock_players.py",
                      "--ro-bind", HERE.parent / "region-tests/client.py", "/test/client.py",
                      "--ro-bind", HERE / "edit_players.py", "/test/players.py",
                      "python3", "-Bu", "/test/players.py", phase, boot.JAVA[0], "-Dlab.edit=true",
                      "-Dlab.barrels=" + (phase if barrels else "off"), *boot.JAVA[1:]]
    log = root.parent / (phase + ".log")
    with log.open("xb") as stream:
        result = subprocess.run(cmd, stdout=stream, stderr=subprocess.STDOUT, timeout=190)
    summary = boot.summarize(log, result.returncode, jars)
    summary.update(fawe_bridge=fawe_bridge, no_preload=no_preload, serial_history=serial_history, barrels=barrels)
    return summary


def samples(log, phase, barrels=False):
    observations = {}
    for name, step, blocks in re.findall(r"\[EditProbe\] EDIT (\w+) (\w+) ([A-Z_,]+)", log):
        stages = observations.setdefault(name, {})
        if step in stages:
            raise ValueError(f"Duplicate observation for {name} {step}")
        stages[step] = blocks.split(",")
    if set(observations) != {"FieldTest", "RidgeTest"}:
        raise ValueError("Expected both player selections")
    for player, material in (("FieldTest", "GOLD_BLOCK"), ("RidgeTest", "DIAMOND_BLOCK")):
        placed = ["AIR"] * 2 + [material] * 4 + ["AIR"] * 2
        expected = {"before": placed}
        if phase == "first":
            expected = {"before": ["AIR"] * 8, "placed": placed}
        expected.update(replaced=["AIR"] * 2 + ["GLOWSTONE"] * 4 + ["AIR"] * 2, restored=placed, settled=placed)
        if observations[player] != expected or list(observations[player]) != list(expected):
            raise ValueError(f"Incorrect {phase} block history for {player}: {observations[player]}")
    light = re.findall(r"\[EditProbe\] LIGHT (\w+) (\w+) ([0-9,]+)", log)
    for name, stages in observations.items():
        if barrels:
            controls = re.findall(r"\[EditProbe\] BARREL " + name + r" (\w+) EMERALD 7$", log, re.M)
            if controls != list(stages):
                raise ValueError(f"Missing barrel contents for {name}")
        expected = [(step, "14,14" if step == "replaced" else "0,0") for step in stages]
        actual = [(step, levels) for player, step, levels in light if player == name]
        if actual != expected:
            raise ValueError(f"Incorrect {phase} block light for {name}: {actual}")
    return observations


def check(folder, paper=False):
    result = json.loads((folder / "result.json").read_text())
    jars = {p["name"]: p["sha256"] for p in result["plugins"]}
    editor, = set(jars) - {"EditProbe"}
    if (result["minecraft"] != "26.4.1" or result["network"] != "isolated" or result["players"] != 2
            or jars[editor] not in PINS[editor] or "EditProbe" not in jars):
        raise ValueError("Unexpected editor fixture")
    evidence = {}
    for phase in ("first", "restart"):
        run = result[phase]
        if (not run["ready"] or run["exit"] or not run["stopped"] or run["unsafe_diagnostics"]
                or run["workers"] != (None if paper else 4)):
            raise ValueError(f"Unclean {phase} server")
        if set(run["jar_results"]) != set(jars):
            raise ValueError("Missing plugin lifecycle observation")
        if run.get("no_preload"):
            config = yaml.safe_load((folder / "world-copy/plugins/FastAsyncWorldEdit/config.yml").read_text())
            if config["queue"]["preload-chunk-count"] != 0:
                raise ValueError("Speculative preloading was enabled")
            if run.get("serial_history") and (config["queue"]["parallel-threads"] != 1
                                             or config["history"]["send-before-history"] is not False):
                raise ValueError("Unexpected queue or history configuration")
        for plugin in run["jar_results"].values():
            if (plugin["status"] != "started" or not plugin["disabled_at_stop"] or plugin["plugin_errors"]
                    or plugin["event_or_task_error"] or plugin["owner_denied"] or plugin["lifecycle_error"]):
                raise ValueError(f"Plugin errors during {phase}")
        log = (folder / (phase + ".log")).read_text()
        if re.search(r"NoSuchFieldError|Error occurred executing player action|Error performing chunk call|"
                     r"ERROR\]: \[com\.fastasyncworldedit\.|FAWE block entity snapshot failed|"
                     r"Skipped FAWE relight|Incomplete FAWE relight|\[SugarcaneLegacy\] FAWE requires|FAWE write failed|"
                     r"Thread failed main thread check|Unhandled exception executing command", log):
            raise ValueError("Editor failed during " + phase)
        evidence[phase] = samples(log, phase, run.get("barrels", False))
        clients = json.loads((folder / "world-copy" / (phase + "-edit.json")).read_text())
        for name, start in (("FieldTest", 4111), ("RidgeTest", 12303)):
            client = clients[name]
            if not client["connected"] or client["position"] != [start - 6.5, -60, 8.5]:
                raise ValueError("Unexpected editor position or disconnect")
            for key, label in (("one", f"({start}, -59, 8)"), ("two", f"({start+1}, -59, 9)"),
                               ("count", "Counted: "), ("undo", "Undid ")):
                if sum(label in text for _, text in client[key]) != 1:
                    raise ValueError(f"Bad {key} feedback for {name}")
            if client["counts"] != [4]:
                raise ValueError(f"Incorrect //count for {name}")
    return evidence


if __name__ == "__main__":
    os.umask(0o077)
    parser = argparse.ArgumentParser(description=__doc__)
    for arg in ("server", "mojang", "eula", "libraries", "out", "plugin"):
        parser.add_argument(arg, type=Path)
    parser.add_argument("--paper", action="store_true")
    parser.add_argument("--fawe-bridge", action="store_true", help="Enable the reviewed bridge and disable speculative preloads")
    parser.add_argument("--no-preload", action="store_true", help="Disable speculative preloads for a matching FAWE control")
    parser.add_argument("--serial-history", action="store_true", help="Use one FAWE queue worker, no preloading and wait for history")
    parser.add_argument("--barrels", action="store_true", help="Preserve a stocked control barrel beside each selection")
    args = parser.parse_args()
    args.no_preload |= args.serial_history
    info = boot.describe(args.plugin)
    if info["sha256"] not in PINS.get(info["name"], set()) or boot.digest(args.mojang) != boot.MC["26.4.1"]:
        parser.error("Expected the selected 26.4.1 editor archive and Minecraft 26.4.1")
    if args.fawe_bridge and args.paper:
        parser.error("The bridge requires Sugarcane")
    if (args.fawe_bridge or args.no_preload) and info["name"] != "FastAsyncWorldEdit":
        parser.error("FAWE settings require the pinned FAWE build")
    args.out = args.out.resolve()
    args.out.mkdir(mode=0o700)
    classes = args.out / "classes"
    classpath = os.pathsep.join(map(str, sorted(args.libraries.rglob("*.jar"))))
    subprocess.run(["javac", "-proc:none", "--release", "25", "-cp", classpath, "-d", classes,
                    HERE / "EditProbe.java"], check=True)
    (classes / "plugin.yml").write_text(DESCRIPTOR)
    probe = args.out / "EditProbe.jar"
    subprocess.run(["jar", "--create", "--file", probe, "--date=2026-01-01T00:00:00Z",
                    "-C", classes, "."], check=True)
    args.region, args.players, args.delay = not args.paper, True, 0
    args.jars, args.profiles = [probe, args.plugin], None
    if args.region and info["eligible"]:
        sys.path.insert(0, str(HERE.parent / "legacy"))
        from fingerprint import fingerprint
        args.profiles = args.out / "profile.properties"
        args.profiles.write_text("admission.default=strict\n" + info["name"] + "=owner-and-async-worker:" + fingerprint(args.plugin) + "\n")
    args.out = args.out / "run"
    boot.main(args, runner=partial(run, barrels=args.barrels, serial_history=args.serial_history, fawe_bridge=args.fawe_bridge, no_preload=args.no_preload or args.fawe_bridge))
    check(args.out, args.paper)
    print("PASS", info["name"], "first and restart, both players, block history, counts and light")
