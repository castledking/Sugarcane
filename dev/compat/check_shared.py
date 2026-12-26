"""Check on Canvas 26.4.1 that packets that are encoded once reach every viewer complete and in order.

Three players watch a player, a villager and a minecart move, turn, fight, change clothes, ride and disappear. One of
them has a hooked connection, as with ProtocolLib or PacketEvents, so it gets every packet on its own. Both must be told
exactly the same. The third one speaks another language and must get names in that language. After the restart the same
happens with the setting off.
"""
import argparse
from collections import Counter
import json
import os
from pathlib import Path
import re
import subprocess
import sys

import boot

sys.path.append(str(Path(__file__).resolve().parent.parent / "region-tests"))
from client import var

HERE = Path(__file__).resolve().parent
KINDS = {"add", "damage", "position", "hurt", "move and turn", "turn", "head", "data", "motion", "equipment", "passengers",
         "attributes", "event", "remove", "block", "blocks", "entity sound", "sound"}


def run(root, phase, jars, delay, players):
    properties = root / "server.properties"
    if phase == "first":
        properties.write_text(properties.read_text().replace("compression-threshold=-1", "compression-threshold=64"))
    java = ["-Xmx1500M" if s.startswith("-Xmx") else "-XX:ActiveProcessorCount=4" if "ActiveProcessorCount" in s else s for s in boot.JAVA]
    cmd = boot.BOX + [root, "/lab", "--chdir", "/lab"]
    for source, name in ((HERE / "stock_players.py", "stock_players.py"), (HERE.parent / "region-tests/client.py", "client.py"),
                         (HERE / "shared_players.py", "players.py")):
        cmd += ["--ro-bind", source, "/test/" + name]
    log = root.parent / (phase + ".log")
    with log.open("xb") as stream:
        result = subprocess.run(cmd + ["python3", "-Bu", "/test/players.py", phase] + java, stdout=stream, stderr=subprocess.STDOUT, timeout=200)
    return boot.summarize(log, result.returncode, jars)


def between(stream):
    """What a viewer was told from the first block to the last one that the plugin placed as a mark."""
    marks = [i for i, (kind, _) in enumerate(stream) if kind == "block"]
    return stream[marks[0]:marks[-1] + 1]


def before_leaving(stream, entity):
    """The last thing a viewer was told about this entity each time before it disappeared."""
    last, found, start = None, [], var(entity).hex()
    for kind, data in stream:
        if kind == "remove" and data == str(entity):
            found.append(last)
        elif kind not in ("remove", "block", "blocks", "sound", "entity sound", "take item", "event") and data.startswith(start):
            last = kind
        elif kind == "event" and int(data[:8], 16) == entity:
            last = kind
    return found


def check(folder, plugins):
    report, wrong = json.loads((folder / "result.json").read_text()), []

    def need(ok, what):
        if not ok:
            wrong.append(what)

    for phase in ("first", "restart"):
        state, log = report[phase], (folder / (phase + ".log")).read_text(errors="replace")
        notes = json.loads((folder / "world-copy" / (phase + "-shared.json")).read_text())
        need(state["ready"] and state["stopped"] and not state["exit"] and not state["unsafe_diagnostics"], f"server state on {phase}")
        need(notes["connected"] and "generated an exception" not in log and "Unhandled exception" not in log and "Error sending packet" not in log,
             f"clients or exceptions on {phase}")
        need(notes["compressed"], f"compression on {phase}")
        writers = dict(re.findall(r"SHARED writer (\w+) (\w+)", log))
        alone = "false" if plugins else "true"
        need(writers == dict(FieldTest=alone, RidgeTest="false", Sched1=alone, Sched2=alone), f"who shares on {phase}: {writers}")
        plain, hooked, german = (between(notes["streams"][name]) for name in ("FieldTest", "RidgeTest", "Sched1"))
        missing = KINDS - {kind for kind, _ in plain}
        need(not missing and len(plain) > 500, f"only {len(plain)} packets on {phase}, without {missing}")
        first = next((i for i, (a, b) in enumerate(zip(plain, hooked)) if a != b), min(len(plain), len(hooked)))
        need(plain == hooked, f"packet {first} of {len(plain)}/{len(hooked)} differs on {phase}: {plain[first:first + 3]} {hooked[first:first + 3]}")
        need([kind for kind, _ in plain] == [kind for kind, _ in german], f"the German player got other packets on {phase}")
        # A plugin hides and shows the player after the server found out how it moved, and before it says so
        leaving = before_leaving(plain, notes["actor"])
        need(len(leaving) >= 4 and set(leaving) <= {"move", "move and turn", "turn", "head", "position", "data"}, f"order on {phase}: {leaving}")
        texts = Counter()
        for (kind, english), (_, other) in zip(plain, german):
            guard, watch = b"Guard".hex() in english, b"Wache".hex() in other
            texts[kind] += guard and watch
            need(guard == watch and b"Wache".hex() not in english and b"Guard".hex() not in other, f"language of {kind} on {phase}")
            need(guard or english == other, f"{kind} differs without text on {phase}")
        need(texts["data"] >= 5, f"names on {phase}: {dict(texts)}")
        seen = re.search(r"SHARED seen (\d+) (\[.*?\])", log)
        need(seen and int(seen[1]) > 500 and "Buf" not in seen[2], f"the hook on {phase} saw {seen and seen[0]}")
        need("encode-shared-packets-once: false" in (folder / "world-copy/config/canvas-server.yml").read_text(), "the setting")
        print(phase, len(plain), dict(Counter(kind for kind, _ in plain)))
    return wrong


if __name__ == "__main__":
    os.umask(0o077)
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    for name in ("server", "mojang", "eula", "libraries", "out"):
        parser.add_argument(name, type=lambda value: Path(value).resolve())
    parser.add_argument("--packet-plugins", type=lambda value: Path(value).resolve(), nargs="+", default=[],
                        help="plugins that hook every connection. Then nobody shares packets, and everything else has to stay the same")
    args = parser.parse_args()
    args.out.mkdir(mode=0o700)
    classes, jar = args.out / "classes", args.out / "SharedProbe.jar"
    cp = os.pathsep.join(map(str, sorted(args.libraries.rglob("*.jar"))))
    subprocess.run(["javac", "-proc:none", "--release", "25", "-cp", cp, "-d", classes, HERE / "SharedProbe.java"], check=True)
    (classes / "plugin.yml").write_text("name: SharedProbe\nversion: '1'\nmain: lab.SharedProbe\napi-version: '26.4'\n"
                                        "folia-supported: true\ncommands: {sharedprobe: {}}\n")
    subprocess.run(["jar", "--create", "--file", jar, "--date=2026-01-01T00:00:00Z", "-C", classes, "."], check=True)
    args.jars, args.region, args.players, args.delay, args.profiles, args.auto = [jar, *args.packet_plugins], True, True, 0, None, True
    args.out = args.out / "run"
    boot.main(args, runner=run)
    problems = check(args.out, args.packet_plugins)
    if problems:
        raise SystemExit("FAIL " + "; ".join(p[:700] for p in problems[:12]))
    print("PASS viewers get the same packets, whether they are encoded once or not")
