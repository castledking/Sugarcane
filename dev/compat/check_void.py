"""Test the reviewed VoidWorld generator on 26.4.1, with Paper as a control."""
import argparse
import json
import os
from pathlib import Path
import subprocess

import boot

HERE = Path(__file__).resolve().parent
SHA = "73abe30a836faa2e26ddd2ab17041651dce8585d30f6e956f63b9a42eadea2d9"


def run(root, phase, jars, delay, players):
    if phase == "first":
        with (root / "config/paper-global.yml").open("a") as config:
            config.write("world-generators:\n  world:\n    generator: VoidWorld\n")
        props = root / "server.properties"
        text = props.read_text().replace("minecraft:flat", "minecraft:normal")
        props.write_text("".join(s for s in text.splitlines(True) if not s.startswith("generator-settings="))
                         + "gamemode=spectator\n")
    cmd = boot.BOX[:-1] + ["--hostname", "localhost", boot.BOX[-1], root, "/lab", "--chdir", "/lab",
                           "--ro-bind", HERE / "stock_players.py", "/test/stock_players.py",
                           "--ro-bind", HERE.parent / "region-tests/client.py", "/test/client.py",
                           "--ro-bind", HERE / "void_players.py", "/test/players.py",
                           "python3", "-Bu", "/test/players.py", phase] + boot.JAVA
    log = root.parent / (phase + ".log")
    with log.open("xb") as stream:
        result = subprocess.run(cmd, stdout=stream, stderr=subprocess.STDOUT, timeout=200)
    return boot.summarize(log, result.returncode, jars)


def check(folder, paper=False):
    report = json.loads((folder / "result.json").read_text())
    jars = {p["name"]: p["sha256"] for p in report["plugins"]}
    if (not jars.pop("VoidProbe", None) or jars != {"VoidWorld": SHA} or report["minecraft"] != "26.4.1"
            or report["network"] != "isolated" or report["players"] != 2
            or report["profiles"] != ([] if paper else ["admission.default=strict", "VoidWorld=reviewed"])):
        raise ValueError("Unexpected plugin or profile")
    for i, phase in enumerate(("first", "restart")):
        state = report[phase]
        log = (folder / (phase + ".log")).read_text()
        if (not state["ready"] or not state["stopped"] or state["exit"] or state["unsafe_diagnostics"]
                or state["workers"] != (None if paper else 4) or "Could not pass event" in log
                or log.count("[VoidProbe] VOID ") != 2
                or log.count("Admitted VoidWorld v1.0.0 using experimental GENERATOR_ONLY") != int(not paper)):
            raise ValueError("Unexpected startup, generator or shutdown error on " + phase)
        for name in ("VoidWorld", "VoidProbe"):
            row = state["jar_results"][name]
            if (row["status"] != "started" or row["plugin_errors"] or not row["disabled_at_stop"]
                    or row["event_or_task_error"] or row["owner_denied"]):
                raise ValueError("Generator error in " + name)
        clients = json.loads((folder / "world-copy" / (phase + "-void.json")).read_text())
        for name, x in (("FieldTest", 4104), ("RidgeTest", 12296)):
            if (clients[name] != dict(connected=True, position=[x + .5, 100, 8.5])
                    or log.count(f"[VoidProbe] VOID {name} chunk={x // 16},0 nonair={i} marker=GOLD_BLOCK") != 1):
                raise ValueError("Invalid player position or terrain for " + name)


if __name__ == "__main__":
    os.umask(0o077)
    parser = argparse.ArgumentParser(description=__doc__)
    for name in ("server", "mojang", "eula", "libraries", "out", "generator"):
        parser.add_argument(name, type=Path)
    parser.add_argument("--paper", action="store_true")
    args = parser.parse_args()
    if boot.digest(args.generator) != SHA:
        parser.error("Expected VoidWorld 1.0.0")
    args.out = args.out.resolve()
    args.out.mkdir(mode=0o700)
    classes = args.out / "classes"
    cp = os.pathsep.join(map(str, sorted(args.libraries.rglob("*.jar"))))
    subprocess.run(["javac", "-proc:none", "--release", "25", "-cp", cp, "-d", classes, HERE / "VoidProbe.java"], check=True)
    (classes / "plugin.yml").write_text("name: VoidProbe\nversion: '1'\nmain: lab.VoidProbe\napi-version: '26.4.1'\n"
                                         "folia-supported: true\ncommands:\n  voidprobe: {}\n")
    probe = args.out / "VoidProbe.jar"
    subprocess.run(["jar", "--create", "--file", probe, "--date=2026-01-01T00:00:00Z", "-C", classes, "."], check=True)
    args.jars = [args.generator, probe]
    args.region, args.players, args.delay = not args.paper, True, 0
    args.profiles = None
    if args.region:
        args.profiles = args.out / "profile.properties"
        args.profiles.write_text("admission.default=strict\nVoidWorld=reviewed\n")
    args.out = args.out / "run"
    boot.main(args, runner=run)
    check(args.out, args.paper)
    print("PASS VoidWorld generation and persisted markers")
