"""Verify DecentHolograms 2.10.1 visibility, clicks and reconnects on 26.4.1."""
import argparse
import json
import os
from pathlib import Path
import subprocess

import boot
from client import java_uuid

HERE = Path(__file__).resolve().parent
RULE = "DecentHolograms=owner-and-async:a764e6a72428674311afa1712c2a6668ebe11917713948850d804bc7b6687593"
JAR = "e247b7362c277dad0596cb48b5d1570b1002fba014a5afd8458d978963a253b4"
NAMES = ("FieldTest", "RidgeTest")
LINES = (("SugarWest", 4104.5), ("SugarEast", 12296.5))


def run(root, phase, jars, delay, players):
    if phase == "first":
        holograms = root / "plugins/DecentHolograms/holograms"
        holograms.mkdir(parents=True)
        for name, x in LINES:
            (holograms / (name + ".yml")).write_text(
                f"location: world:{x}:-58.0:8.5\nenabled: true\ndisplay-range: 24\nupdate-range: 24\n"
                f"pages:\n- lines:\n  - content: {name} {{player}}\n    height: 0.25\n  actions:\n"
                f"    LEFT:\n    - 'MESSAGE:Tap{name} {{player}}'\n    RIGHT:\n    - 'MESSAGE:Use{name} {{player}}'\n")
    cmd = boot.BOX[:-1] + ["--hostname", "localhost", boot.BOX[-1], root, "/lab", "--chdir", "/lab",
                           "--ro-bind", HERE / "stock_players.py", "/test/stock_players.py",
                           "--ro-bind", HERE.parent / "region-tests/client.py", "/test/client.py",
                           "--ro-bind", HERE / "hologram_players.py", "/test/players.py",
                           "python3", "-Bu", "/test/players.py", phase] + boot.JAVA
    log = root.parent / (phase + ".log")
    with log.open("xb") as stream:
        result = subprocess.run(cmd, stdout=stream, stderr=subprocess.STDOUT, timeout=145)
    return boot.summarize(log, result.returncode, jars)


def verify_capture(sample):
    streams = sample["events"]
    if sample["online"] != [True, True] or len(streams) != 2:
        raise ValueError("Expected two connected viewers")

    # Learn the actual entity IDs on each boot. The plugin assigns a distinct
    # armor stand to the text and the hitbox and reuses the pair across viewers.
    ids = {}
    for (label, x), events in zip(LINES, streams):
        for role, y in (("text", -58.5), ("hit", -57.5)):
            matches = [e[2] for e in events if e[:2] == ["near", "spawn"] and e[3:] == [[5, x, y, 8.5]]]
            if len(matches) != 1 or type(matches[0]) is not int or matches[0] <= 0 or matches[0] in ids.values():
                raise ValueError(f"Missing or duplicate {role} stand for {label}")
            ids[label, role] = matches[0]

    positions, clicks = [], []
    expected = [[], []]
    for step in ("near", "away", "swap", "rejoin", "clear"):
        lines = LINES if step in ("near", "away") else LINES[::-1]
        visible = step not in ("away", "clear")
        positions.append([step, [[[x if visible else x + 96, -60, 8.5], [label] if visible else []]
                                 for label, x in lines]])
        targets = [ids[label, "hit"] for label, _ in lines]
        if visible:
            clicks.append([step, "foreign", targets[::-1], [[], []]])
            for kind, action in (("attack", "Tap"), ("use", "Use")):
                messages = [[f"extra {action}{label} {name} text"] for name, (label, _) in zip(NAMES, lines)]
                clicks.append([step, kind, targets, messages])
        else:
            clicks.append([step, "stale", targets, [[], []]])
        for i, (label, x) in enumerate(lines):
            text, hit = ids[label, "text"], ids[label, "hit"]
            if not visible:
                expected[i].extend([[step, "remove", text, label], [step, "remove", hit, None]])
            elif step != "rejoin" or i == 0:  # Only FieldTest reconnects.
                expected[i].extend([[step, "spawn", text, [5, x, -58.5, 8.5]],
                                    [step, "text", label, text, [5, x, -58.5, 8.5]],
                                    [step, "spawn", hit, [5, x, -57.5, 8.5]]])

    if sample["steps"] != positions:
        raise ValueError("Wrong position, missing line or stale visibility")
    if sample["clicks"] != clicks:
        raise ValueError("Wrong click target, action, count or recipient")
    for name, events, wanted in zip(NAMES, streams, expected):
        # Ticker metadata repeats are normal. A reconnect needs fresh spawns
        # and metadata even if this player returned to the very same location.
        actual = []
        last_text = None
        for event in events:
            if event[1] == "text":
                # RidgeTest's stream remains live while FieldTest reconnects.
                continued = name == "RidgeTest" and event[0] == "rejoin" and ["swap", *event[1:]] == last_text
                if event == last_text or continued:
                    continue
                last_text = event
            elif event[1] == "remove":
                last_text = None
            actual.append(event)
        if actual != wanted:
            raise ValueError(f"{name} unexpected marker, hitbox or removal sequence")


def check(root):
    data = json.loads((root / "result.json").read_text())
    world = root / "world-copy"
    profiles = ["admission.default=strict", RULE]
    plugins = [boot.describe(jar) for jar in (world / "plugins").glob("*.jar")]
    if (data["network"] != "isolated" or data["java"] != 25 or data["minecraft"] != "26.4.1"
            or data["players"] != 2 or json.loads((world / "ops.json").read_text()) != []
            or data["profiles"] != profiles
            or (world / "config/sugarcane-legacy.properties").read_text().splitlines() != profiles
            or data["plugins"] != plugins or len(plugins) != 1 or plugins[0]["sha256"] != JAR
            or boot.digest(world / "server.jar") != data["server"]
            or boot.digest(world / "cache/mojang_26.4.1.jar") != boot.MC["26.4.1"]):
        raise ValueError("Unexpected fixture, privileges or profile")

    for phase in ("first", "restart"):
        path = root / (phase + ".log")
        log = path.read_text()
        run = boot.summarize(path, data[phase]["exit"], plugins)
        jar = run["jar_results"]["DecentHolograms"]
        if (run != data[phase] or run["exit"] or run["workers"] != 4 or not run["ready"] or not run["stopped"]
                or run["unsafe_diagnostics"] or jar["status"] != "started" or not jar["disabled_at_stop"]
                or jar["plugin_errors"] or jar["owner_denied"] or jar["event_or_task_error"]
                or log.count("[DecentHolograms] Initialized NMS adapter for v26_2 (26.4.1).") != 1
                or log.count("[DecentHolograms] Loaded 2 holograms!") != 1
                or any(s in log for s in (" ERROR]", "EncoderException", "Could not pass event", "generated an exception"))):
            raise ValueError(f"{phase} lifecycle, adapter or packet error")
        for name, count in zip(NAMES, (2, 1)):
            uuid = java_uuid(("OfflinePlayer:" + name).encode())
            if (log.count(f"UUID of player {name} is {uuid}") != count
                    or log.count(name + " joined the game") != count
                    or log.count(name + " lost connection: Disconnected") != count):
                raise ValueError(f"{phase} unexpected connection history for {name}")
        verify_capture(json.loads((world / (phase + "-holograms.json")).read_text()))


def main():
    os.umask(0o077)
    parser = argparse.ArgumentParser(description=__doc__)
    for key in ("server", "mojang", "eula", "out", "plugin"):
        parser.add_argument(key, type=Path)
    args = parser.parse_args()
    if boot.digest(args.plugin) != JAR or boot.digest(args.mojang) != boot.MC["26.4.1"]:
        parser.error("Expected the original DecentHolograms 2.10.1 JAR and Minecraft 26.4.1")
    args.out = args.out.resolve()
    args.out.mkdir(mode=0o700)
    args.profiles = args.out / "profile.properties"
    args.profiles.write_text(RULE + "\n")
    args.out = args.out / "run"
    args.region, args.players, args.delay, args.jars = True, True, 0, [args.plugin]
    boot.main(args, runner=run)
    check(args.out)
    print("PASS 26.4.1 personalized holograms, clicks, removal and reconnect on both boots")


if __name__ == "__main__":
    main()
