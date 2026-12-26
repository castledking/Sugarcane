"""Check on Canvas 26.4.1 what a player with a slow connection gets, and that it ends up the same as everyone else's.

Three players watch a hundred villagers, some items and a minecart move, dress, swap hands and make noise. Two of them can
only receive a fraction of that for a while, one of these through a proxy that takes everything at once. All work out where
everything is like a game client does. Wherever a slow player sees something, it must have been at some time, and with the
same items. In the end all must know the same, which must be what the server knows. Block changes, inventories, names and
records must be complete and in order. Then they travel far away and load chunks. After the restart the same happens with
the setting off, which has to show the data piling up.
"""
import argparse
import json
import os
from pathlib import Path
import re
import subprocess

import boot

HERE = Path(__file__).resolve().parent
TICKS = 340


def run(root, phase, jars, delay, players):
    properties = root / "server.properties"
    if phase == "first":
        properties.write_text(re.sub("view-distance=.*", "view-distance=8", properties.read_text()))
    java = ["-Xmx1500M" if s.startswith("-Xmx") else "-XX:ActiveProcessorCount=4" if "ActiveProcessorCount" in s else s for s in boot.JAVA]
    cmd = boot.BOX + [root, "/lab", "--chdir", "/lab"]
    for source, name in ((HERE / "stock_players.py", "stock_players.py"), (HERE.parent / "region-tests/client.py", "client.py"),
                         (HERE / "shield_players.py", "players.py")):
        cmd += ["--ro-bind", source, "/test/" + name]
    log = root.parent / (phase + ".log")
    with log.open("xb") as stream:
        result = subprocess.run(cmd + ["python3", "-Bu", "/test/players.py", phase] + java, stdout=stream, stderr=subprocess.STDOUT, timeout=200)
    return boot.summarize(log, result.returncode, jars)


def same(a, b):
    """Whether two viewers know the same about an entity. Moves come in steps of a 4096th of a block, positions are exact."""
    return dict(a, at=[round(v * 4096) for v in a["at"]]) == dict(b, at=[round(v * 4096) for v in b["at"]])


def compare(slow, normal, truth):
    """What is different between two viewers and the server, per entity."""
    wrong = []
    if not slow.keys() == normal.keys() == truth.keys():
        return [f"entities {len(slow)}/{len(normal)}/{len(truth)}"]
    for number, (x, y, z, wears) in truth.items():
        a, b = slow[number], normal[number]
        if not same(a, b):
            wrong.append(f"{number}: {a} is not {b}")
        if max(abs(p - q) for p, q in zip(a["at"], (x, y, z))) > .01 or wears and a["wears"] != wears:
            wrong.append(f"{number}: {a} but the server has {x, y, z, wears}")
    return wrong


def check(folder):
    report, wrong = json.loads((folder / "result.json").read_text()), []

    def need(ok, what):
        if not ok:
            wrong.append(what)

    for phase in ("first", "restart"):
        state, log = report[phase], (folder / (phase + ".log")).read_text(errors="replace")
        notes = json.loads((folder / "world-copy" / (phase + "-shield.json")).read_text())
        need(state["ready"] and state["stopped"] and not state["exit"] and not state["unsafe_diagnostics"], f"server state on {phase}")
        need(notes["connected"] and "generated an exception" not in log and "Unhandled exception" not in log, f"clients or exceptions on {phase}")
        busy, end, normal, usual = notes["busy"], notes["end"], notes["all"]["RidgeTest"], notes["slow"]["RidgeTest"]["seen"]
        need(len(notes["truth"]) == 107, f"entities on {phase}")
        need(not notes["never_there"], f"{len(notes['never_there'])} times an entity was seen where it never was on {phase}: {str(notes['never_there'])[:300]}")
        need(not notes["never_worn"], f"{len(notes['never_worn'])} times an entity had items it never had together on {phase}: {str(notes['never_worn'])[:300]}")
        need(notes["places"][1] > 5000 and min(notes["places"]) > 1000, f"places on {phase}: {notes['places']}")
        wanted, kinds = normal["stream"], {kind for kind, _ in normal["stream"]}
        need(kinds >= {"block", "event", "data", "passengers"} and kinds & {"inventory", "slot"} and len(wanted) > 800, f"{len(wanted)} of {kinds} on {phase}")
        need(normal["seen"]["sound"] >= normal["seen"]["particle"] == TICKS * 3 and normal["seen"]["record"] == TICKS / 20, f"sounds and particles on {phase}")
        need(normal["seen"]["swap"] > 1000 and normal["seen"]["swing"] > 3000, f"swaps and swings on {phase}")
        need(busy[1] == end[1] == 1 and max(normal["waits"]) < 500, f"the normal player was slowed down on {phase}")
        chunks = notes["chunks"]["RidgeTest"]
        need(len(chunks["chunks"]) > 250, f"only {len(chunks['chunks'])} chunks on {phase}")
        print(phase, f"\n  {'normal':12}", usual)
        for i, name in ((0, "FieldTest"), (2, "Sched1")):
            what = f"{'the slow player' if i == 0 else 'the one behind a proxy'} on {phase}"
            seen, slow, far = notes["slow"][name]["seen"], notes["all"][name], notes["chunks"][name]
            late = notes["slow"][name]["waits"][-1]
            print(f"  {'slow' if i == 0 else 'behind proxy':12}", seen, f"\n{'':15}pace {busy[i]} and {end[i]}, data waited {max(slow['waits']):.0f} ms, {late:.0f} ms in the end,",
                  f"{max(far['waits']):.0f} ms while {len(far['chunks'])} chunks of {far['bytes'] // max(1, len(far['chunks']))} bytes arrived")
            found = compare(notes["known"][name], notes["known"]["RidgeTest"], notes["truth"])
            need(not found, f"{len(found)} differences for {what}: {found[:3]}")
            got = slow["stream"]
            first = next((i for i, (a, b) in enumerate(zip(got, wanted)) if a != b), min(len(got), len(wanted)))
            need(got == wanted, f"packet {first} of {len(got)}/{len(wanted)} differs for {what}: {got[first:first + 2]} {wanted[first:first + 2]}")
            need(slow["seen"]["record"] == normal["seen"]["record"], f"records for {what}")
            need(far["chunks"] == chunks["chunks"], f"{len(far['chunks'])} of {len(chunks['chunks'])} chunks for {what}")
            if phase == "first":
                need(busy[i] >= 4 and end[i] == 1, f"pace {busy[i]} and {end[i]} for {what}")
                need(late < 1500 and max(slow["waits"]) < (3000 if i == 0 else 5000), f"data waited {late:.0f} and {max(slow['waits']):.0f} ms for {what}")
                need(seen["position"] > 100 and seen.get("move", 0) < usual["move"] / 2, f"moves were not replaced for {what}")
                need(all(seen.get(kind, 0) < usual[kind] * .6 for kind in ("sound", "particle", "swing")), f"sounds, particles and swings were not left out for {what}")
                # Behind a proxy, it takes too long to notice for so few chunks
                need(i or max(far["waits"]) < 1500, f"chunks made data wait {max(far['waits']):.0f} ms for {what}")
            else:
                need(busy[i] == 1 and slow["seen"] == normal["seen"], f"the setting does not turn it off for {what}")
                need(late > 2000 and max(far["waits"]) > 4000, f"nothing piled up for {what}, so this test proves nothing")
    return wrong


if __name__ == "__main__":
    os.umask(0o077)
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    for name in ("server", "mojang", "eula", "libraries", "out"):
        parser.add_argument(name, type=lambda value: Path(value).resolve())
    parser.add_argument("--packet-plugins", type=lambda value: Path(value).resolve(), nargs="+", default=[], help="plugins that hook every connection")
    args = parser.parse_args()
    args.out.mkdir(mode=0o700)
    classes, jar = args.out / "classes", args.out / "ShieldProbe.jar"
    cp = os.pathsep.join(map(str, sorted(args.libraries.rglob("*.jar"))))
    subprocess.run(["javac", "-proc:none", "--release", "25", "-cp", cp, "-d", classes, HERE / "ShieldProbe.java"], check=True)
    (classes / "plugin.yml").write_text("name: ShieldProbe\nversion: '1'\nmain: lab.ShieldProbe\napi-version: '26.4'\n"
                                        "folia-supported: true\ncommands: {shieldprobe: {}}\n")
    subprocess.run(["jar", "--create", "--file", jar, "--date=2026-01-01T00:00:00Z", "-C", classes, "."], check=True)
    args.jars, args.region, args.players, args.delay, args.profiles, args.auto = [jar, *args.packet_plugins], True, True, 0, None, True
    args.out = args.out / "run"
    boot.main(args, runner=run)
    problems = check(args.out)
    if problems:
        raise SystemExit("FAIL " + "; ".join(p[:900] for p in problems[:12]))
    print("PASS a slow player gets less, and ends up knowing the same")
