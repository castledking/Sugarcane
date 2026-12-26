"""Check on Canvas 26.3, 26.4 or 26.4.1 that viewers always have the right attributes of a player or mob, and get no repeats of them.

Armor that loses durability takes its modifiers off and puts the same ones back on. Stock servers send all of them to
everyone nearby after every hit. Only the player itself needs that.
"""
import argparse
from functools import partial
import json
import os
from pathlib import Path
import subprocess

import boot

HERE = Path(__file__).resolve().parent
PROTOCOLS = {"26.3": 777, "26.4": 778, "26.4.1": 779}


def run(root, phase, jars, delay, players, version):
    java = ["-Xmx1500M" if s.startswith("-Xmx") else "-XX:ActiveProcessorCount=4" if "ActiveProcessorCount" in s else s for s in boot.JAVA]
    cmd = boot.BOX + [root, "/lab", "--chdir", "/lab", "--setenv", "ATTRIBUTE_PROTOCOL", str(PROTOCOLS[version])]
    for source, name in ((HERE / "stock_players.py", "stock_players.py"), (HERE.parent / "region-tests/client.py", "client.py"),
                         (HERE / "attribute_players.py", "players.py")):
        cmd += ["--ro-bind", source, "/test/" + name]
    log = root.parent / (phase + ".log")
    with log.open("xb") as stream:
        result = subprocess.run(cmd + ["python3", "-Bu", "/test/players.py", phase] + java, stdout=stream, stderr=subprocess.STDOUT, timeout=200)
    return boot.summarize(log, result.returncode, jars)


def check(folder):
    report, wrong = json.loads((folder / "result.json").read_text()), []

    def need(ok, what):
        if not ok:
            wrong.append(what)

    for phase in ("first", "restart"):
        state, log = report[phase], (folder / (phase + ".log")).read_text(errors="replace")
        notes = json.loads((folder / "world-copy" / (phase + "-attributes.json")).read_text())
        need(state["ready"] and state["stopped"] and not state["exit"] and not state["unsafe_diagnostics"], f"server state on {phase}")
        need(notes["connected"] and "generated an exception" not in log and "Unhandled exception" not in log, f"clients or exceptions on {phase}")
        need(len(notes["steps"]) == 15, f"steps on {phase}")
        worn = 0
        for step in notes["steps"]:
            name, packets = f"{step['action']} on {step['target']}, {phase}", step["packets"]
            need(step["known"] >= 2 and not any(step["wrong"].values()), f"{name}: {str(step['wrong'])[:200]}")
            others = [count for who, count in packets.items() if who != step["target"]]
            if step["action"] == "hits":
                need(step["wear"] >= worn + 20, f"{name}: the armor was not hit")
                need(not any(others), f"{name}: viewers got {others} packets without a change")
                need(packets["RidgeTest"] >= 10, f"{name}: the player itself got {packets['RidgeTest']}")
            elif step["action"] == "undo":
                need(not any(others), f"{name}: viewers got {others} packets without a change")
            else:
                need(all(others), f"{name}: viewers were not told")
            worn = step["wear"]
    return wrong


if __name__ == "__main__":
    os.umask(0o077)
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    for name in ("server", "mojang", "eula", "libraries", "out"):
        parser.add_argument(name, type=lambda value: Path(value).resolve())
    args = parser.parse_args()
    minecraft = boot.digest(args.mojang)
    version = next((v for v in PROTOCOLS if boot.MC[v] == minecraft), None)
    if version is None:
        parser.error("Unknown Minecraft version")
    args.out.mkdir(mode=0o700)
    classes, jar = args.out / "classes", args.out / "AttributeProbe.jar"
    cp = os.pathsep.join(map(str, sorted(args.libraries.rglob("*.jar"))))
    subprocess.run(["javac", "-proc:none", "--release", "25", "-cp", cp, "-d", classes, HERE / "AttributeProbe.java"], check=True)
    (classes / "plugin.yml").write_text(f"name: AttributeProbe\nversion: '1'\nmain: lab.AttributeProbe\napi-version: '{version}'\n"
                                        "folia-supported: true\ncommands: {attributeprobe: {}}\n")
    subprocess.run(["jar", "--create", "--file", jar, "--date=2026-01-01T00:00:00Z", "-C", classes, "."], check=True)
    args.jars, args.region, args.players, args.delay, args.profiles, args.auto = [jar], True, True, 0, None, True
    args.out = args.out / "run"
    boot.main(args, runner=partial(run, version=version), player_version=version)
    problems = check(args.out)
    if problems:
        raise SystemExit("FAIL " + "; ".join(problems))
    print("PASS viewers have the right attributes and get no repeats")
