"""Check that a legacy plugin's background results return to whoever asked for them on Canvas 26.4.1.

One-shot async tasks and CompletableFuture callbacks keep the player, entity or block they were started from, and
runTask then uses that owner's scheduler. The result follows a player who moves and ends when they leave, and a
shared future keeps its callers apart. Work with no such owner stays refused with a reason: anything started from
the global tick, repeating async timers, plain threads and callSyncMethod. A command dispatched for the console or
for another player runs on the thread that owns that sender. Native plugins keep the server's original behaviour.
"""
import argparse
import json
import os
from pathlib import Path
import subprocess

import boot

HERE = Path(__file__).resolve().parent
BOTH = ("task {}", "nested {}", "future {}!", "executor {}", "main executor {}", "shared news {}", "timer refused {}",
        "thread refused {}", "sync call refused {}", "async dispatch refused {}", "dispatched {}-1", "dispatched {}-2",
        "ran as {}", "ran here {}", "dispatch returned {}")
MARKS = [mark.format(name) for mark in BOTH for name in ("FieldTest", "RidgeTest")]
MARKS += [f"{start} {kind} refused" for start in ("startup", "console") for kind in ("task", "future")]
MARKS += ["native unchanged", "moved FieldTest 20488", "leaving RidgeTest"]


def run(root, phase, jars, delay, players):
    java = ["-Xmx1500M" if s.startswith("-Xmx") else "-XX:ActiveProcessorCount=4" if "ActiveProcessorCount" in s
            else s for s in boot.JAVA]
    cmd = boot.BOX + [root, "/lab", "--chdir", "/lab",
                      "--ro-bind", HERE / "stock_players.py", "/test/stock_players.py",
                      "--ro-bind", HERE.parent / "region-tests/client.py", "/test/client.py",
                      "--ro-bind", HERE / "routing_players.py", "/test/players.py",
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
        lines = [line.partition(" ROUTE ")[2] for line in log.splitlines() if " ROUTE " in line]
        edge = 1 if phase == "first" else -1
        want = sorted([*MARKS, f"block {4104 + edge}", f"block {12296 + edge}"])
        if sorted(lines) != want:
            raise ValueError(f"On {phase}: missing {sorted(set(want) - set(lines))}, extra {sorted(set(lines) - set(want))}, "
                             f"repeated {sorted({l for l in lines if lines.count(l) > 1})}")
        for name in ("FieldTest", "RidgeTest"):
            if lines.index(f"dispatched {name}-1") > lines.index(f"dispatched {name}-2"):
                raise ValueError("Commands ran out of order on " + phase)
        if not state["ready"] or not state["stopped"] or state["exit"] or state["workers"] != 4:
            raise ValueError("Unexpected server state on " + phase)
        if state["unsafe_diagnostics"] or any(row["status"] != "started" for row in state["jar_results"].values()) \
                or "generated an exception" in log or "Unhandled exception" in log:
            raise ValueError(f"Unexpected errors on {phase}: {state}")
        if not json.loads((folder / "world-copy" / (phase + "-routing.json")).read_text())["connected"]:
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
    for name, command, extra in (("RoutingProbe", "routeprobe", ""), ("NativeRouting", "nativeroute", "folia-supported: true\n")):
        classes = args.out / name
        subprocess.run(["javac", "-proc:none", "--release", "25", "-cp", cp, "-d", classes, HERE / "RoutingProbe.java"], check=True)
        (classes / "plugin.yml").write_text(f"name: {name}\nversion: '1'\nmain: lab.RoutingProbe\napi-version: '26.4'\n{extra}"
                                            f"commands: {{{command}: {{}}}}\n")
        jar = args.out / (name + ".jar")
        subprocess.run(["jar", "--create", "--file", jar, "--date=2026-01-01T00:00:00Z", "-C", classes, "."], check=True)
        args.jars.append(jar)
    args.region, args.players, args.delay, args.profiles, args.auto = True, True, 0, None, True
    args.out = args.out / "run"
    boot.main(args, runner=run)
    check(args.out)
    print("PASS background results return to whoever asked for them")
