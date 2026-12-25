"""Check the locator bar on Canvas 26.3, 26.4 or 26.4.1: every dot has to be where the player is, and no dot may stay behind.

One player compares the dots with the real positions while another walks next to it, out of tracking range, out of
view, past 332 blocks and in another region. Then the other player sneaks, hides, leaves and joins, the game rule goes
off and on, and an entity gets a dot. After the restart the watching player enters the Nether and leaves again within
three ticks, while runners in other regions there keep sending updates (Canvas #395).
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
    if phase == "first":  # Tracking stops at 16 blocks, well before the last visible chunk
        if version == "26.3":
            (root / "spigot.yml").write_text("world-settings:\n  default:\n    entity-tracking-range:\n      players: 16\n")
        else:
            (root / "config/paper-world-defaults.yml").write_text("_version: 33\nentities:\n  tracking-range:\n    player: 16\n")
        properties = root / "server.properties"
        properties.write_text(properties.read_text().replace("view-distance=3", "view-distance=4"))
    java = ["-Xmx1500M" if s.startswith("-Xmx") else "-XX:ActiveProcessorCount=4" if "ActiveProcessorCount" in s
            else s for s in boot.JAVA]
    cmd = boot.BOX + [root, "/lab", "--chdir", "/lab", "--setenv", "LOCATOR_PROTOCOL", str(PROTOCOLS[version])]
    for source, name in ((HERE / "stock_players.py", "stock_players.py"), (HERE.parent / "region-tests/client.py", "client.py"),
                         (HERE / "locator_players.py", "players.py")):
        cmd += ["--ro-bind", source, "/test/" + name]
    log = root.parent / (phase + ".log")
    with log.open("xb") as stream:
        result = subprocess.run(cmd + ["python3", "-Bu", "/test/players.py", phase] + java, stdout=stream,
                                stderr=subprocess.STDOUT, timeout=200)
    return boot.summarize(log, result.returncode, jars)


def check(folder):
    report = json.loads((folder / "result.json").read_text())
    first, restart = (json.loads((folder / "world-copy" / (phase + "-locator.json")).read_text()) for phase in ("first", "restart"))
    wrong = []

    def need(ok, what):
        if not ok:
            wrong.append(what)

    for phase, notes in (("first", first), ("restart", restart)):
        state, log = report[phase], (folder / (phase + ".log")).read_text(errors="replace")
        need(state["ready"] and state["stopped"] and not state["exit"] and not state["unsafe_diagnostics"], f"server state on {phase}")
        need(notes["connected"] and not notes["faults"], f"clients on {phase}: {notes['faults']}")
        need("generated an exception" not in log and "Unhandled exception" not in log, f"exceptions on {phase}")

    # A client draws the dot at the player itself while the last position sent is within 3 blocks
    for walk in first["near"]:
        need(walk["seen"] and walk["kinds"] == ["block"] and walk["worst"] <= 3 and walk["rest"] == 0, f"dot of a player nearby {walk}")
        need(walk["packets"] <= 6, f"packets for ten blocks nearby {walk}")
    walk = first["unseen"]
    need(not walk["seen"] and walk["kinds"] == ["block"] and walk["worst"] <= 2 and walk["rest"] == 0, f"dot out of tracking range {walk}")
    need(walk["packets"] <= 12, f"packets for ten blocks out of tracking range {walk}")
    walk = first["chunks"]
    need(walk["kinds"] == ["chunk"] and walk["worst"] <= 1 and walk["rest"] == 0 and walk["packets"] <= 3, f"dot out of view {walk}")
    for name in ("angle", "angle_eye", "region"):
        walk = first[name]
        need(walk.get("kind", "angle") == "angle" and walk.get("kinds", ["angle"]) == ["angle"], f"kind of a far dot, {name} {walk}")
        need(walk["worst"] <= .02 and walk["rest"] <= .013, f"direction of a far dot, {name} {walk}")
    limits = dict(back=2, sneak=1, stand=1, hide=2.5, show=2.5, rule_off=1, rule_on=2, quit=1, join=2)
    for name, limit in limits.items():
        need(first[name] is not None and first[name] <= limit, f"{name} took {first[name]} s")
    need(first["sneak_stays"] == "none" and first["rule_stays"] == 0, "a dot came back too early")
    need(first["pig"] == ["block", [4104, -60, 38]] and first["pig_idle"] == 0, f"dot of an entity {first['pig']}")
    need(first["idle"] == 0, f"{first['idle']} packets for a player who stands still")

    need(restart["other_world"] is not None and restart["returned"] is not None, "changing worlds")
    need(restart["stale"] == 0, f"dots from the other world stayed: {restart.get('left_over')}")
    need(restart["after"] == 0 and restart["nether"] is not None and restart["nether_error"] <= .02, f"dots after changing worlds {restart}")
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
    cp = os.pathsep.join(map(str, sorted(args.libraries.rglob("*.jar"))))
    classes = args.out / "classes"
    subprocess.run(["javac", "-proc:none", "--release", "25", "-cp", cp, "-d", classes, HERE / "LocatorProbe.java"], check=True)
    (classes / "plugin.yml").write_text(f"name: LocatorProbe\nversion: '1'\nmain: lab.LocatorProbe\napi-version: '{version}'\n"
                                        "folia-supported: true\ncommands: {locatorprobe: {}}\n")
    jar = args.out / "LocatorProbe.jar"
    subprocess.run(["jar", "--create", "--file", jar, "--date=2026-01-01T00:00:00Z", "-C", classes, "."], check=True)
    args.jars = [jar]
    args.region, args.players, args.delay, args.profiles, args.auto = True, True, 0, None, True
    args.out = args.out / "run"
    boot.main(args, runner=partial(run, version=version), player_version=version)
    problems = check(args.out)
    if problems:
        raise SystemExit("FAIL " + "; ".join(problems))
    print("PASS every dot is where the player is, and none stays behind")
