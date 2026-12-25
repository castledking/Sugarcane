"""Check scheduling from commands that a legacy plugin adds straight to the command map on Canvas 26.4.1.

Shaded command frameworks register their own Command subclass and never touch plugin.yml. Such a command
must follow its sender exactly like a declared one: a player wherever they go, a command block's chunk, or
the global tick for the console, RCON and forwarded senders. Work stops when its player leaves, nested
commands keep separate contexts, and other players stay out of reach. A native plugin keeps its original
refusal, and a third plugin cannot use its own command to schedule another plugin's callback.
"""
import argparse
import json
import os
from pathlib import Path
import subprocess

import boot

HERE = Path(__file__).resolve().parent
MARKS = ("now FieldTest 4104", "now RidgeTest 12296", "later FieldTest", "later RidgeTest",
         "async FieldTest", "async RidgeTest", "console global", "console later", "remote global", "remote later",
         "forwarded global", "forwarded later", "native unchanged", "borrowed refused",
         "inner direct FieldTest", "inner callback FieldTest", "again FieldTest", "outer FieldTest", "other RidgeTest",
         "block now 4107", "block later 4107", "moved FieldTest 20488", "leave RidgeTest", "left dropped")


def run(root, phase, jars, delay, players):
    properties = root / "server.properties"
    if phase == "first":
        text = properties.read_text()
        if "enable-rcon=false" not in text:
            raise ValueError("Unexpected server properties")
        properties.write_text(text.replace("enable-rcon=false", "enable-rcon=true\nrcon.password=lab-only\nrcon.port=25575")
                              + "enable-command-block=true\n")
    java = ["-Xmx1500M" if s.startswith("-Xmx") else "-XX:ActiveProcessorCount=4" if "ActiveProcessorCount" in s
            else s for s in boot.JAVA]
    cmd = boot.BOX + [root, "/lab", "--chdir", "/lab",
                      "--ro-bind", HERE / "stock_players.py", "/test/stock_players.py",
                      "--ro-bind", HERE.parent / "region-tests/client.py", "/test/client.py",
                      "--ro-bind", HERE / "direct_players.py", "/test/players.py",
                      "python3", "-Bu", "/test/players.py", phase] + java
    log = root.parent / (phase + ".log")
    with log.open("xb") as stream:
        result = subprocess.run(cmd, stdout=stream, stderr=subprocess.STDOUT, timeout=200)
    return boot.summarize(log, result.returncode, jars)


def check(folder):
    report = json.loads((folder / "result.json").read_text())
    for phase in ("first", "restart"):
        state = report[phase]
        log = (folder / (phase + ".log")).read_text(errors="replace")
        # Reaching for a player in another region logs the server's own guard once.
        guard = log.count("Cannot add potion effect async")
        if (not state["ready"] or not state["stopped"] or state["exit"] or state["workers"] != 4
                or state["unsafe_diagnostics"] != 1 or not guard):
            raise ValueError("Unexpected server state on " + phase)
        if any(row["status"] != "started" for row in state["jar_results"].values()):
            raise ValueError(f"Lifecycle failure on {phase}: {state['jar_results']}")
        counts = {mark: log.count("DIRECT " + mark) for mark in MARKS}
        if set(counts.values()) != {1} or log.count("DIRECT ") != len(MARKS):
            raise ValueError(f"Missing or repeated command work on {phase}: {counts}")
        if any(k in log for k in ("AssertionError", "Command exception", "generated an exception")):
            raise ValueError("Command failure on " + phase)
        if not all(p["connected"] for p in json.loads((folder / "world-copy" / (phase + "-direct.json")).read_text())):
            raise ValueError("A client disconnected on " + phase)


if __name__ == "__main__":
    os.umask(0o077)
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    for name in ("server", "mojang", "eula", "libraries", "out"):
        parser.add_argument(name, type=lambda value: Path(value).resolve())
    args = parser.parse_args()
    args.out.mkdir(mode=0o700)
    cp = os.pathsep.join(map(str, sorted(args.libraries.rglob("*.jar"))))
    args.jars = []
    for name in ("DirectProbe", "InnerProbe", "NativeDirect", "BorrowProbe"):
        classes = args.out / name
        subprocess.run(["javac", "-proc:none", "--release", "25", "-cp", cp, "-d", classes, HERE / "DirectProbe.java"], check=True)
        (classes / "plugin.yml").write_text(f"name: {name}\nversion: '1'\nmain: lab.DirectProbe\napi-version: '26.4'\n"
                                            + ("" if name in ("DirectProbe", "InnerProbe") else "folia-supported: true\n")
                                            + ("depend: [DirectProbe]\n" if name in ("InnerProbe", "BorrowProbe") else ""))
        jar = args.out / (name + ".jar")
        subprocess.run(["jar", "--create", "--file", jar, "--date=2026-01-01T00:00:00Z", "-C", classes, "."], check=True)
        args.jars.append(jar)
    args.region, args.players, args.delay, args.profiles, args.auto = True, True, 0, None, True
    args.out = args.out / "run"
    boot.main(args, runner=run)
    check(args.out)
    print("PASS directly registered commands follow their sender, wherever it goes")
