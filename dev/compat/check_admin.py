"""Check /sugarcane on Canvas 26.4.1: reports, settings that change while the server runs, and the menu.

A setting has to survive a restart, a bad value has to leave the file and the running server alone, and the
rest of the file, comments included, has to stay as it was. Secrets are never printed. Two admins in different
regions save at the same time, and a loaded barrel keeps its size until the restart that changes it.
"""
import argparse
import json
import os
from pathlib import Path
import re
import subprocess

import boot

HERE = Path(__file__).resolve().parent
FILES = ("canvas-server.yml", "canvas-worlds.yml", "paper-global.yml", "paper-world-defaults.yml")


def run(root, phase, jars, delay, players):
    if phase == "first":
        (root / "config").mkdir(exist_ok=True)
        with (root / "config/sugarcane-legacy.properties").open("a") as stream:
            stream.write("DeniedProbe=deny\n")
    java = ["-Xmx1500M" if s.startswith("-Xmx") else "-XX:ActiveProcessorCount=4" if "ActiveProcessorCount" in s
            else s for s in boot.JAVA]
    cmd = boot.BOX + [root, "/lab", "--chdir", "/lab"]
    for source, name in ((HERE / "stock_players.py", "stock_players.py"), (HERE.parent / "region-tests/client.py", "client.py"),
                         (HERE / "flame_players.py", "flame_players.py"), (HERE / "admin_players.py", "players.py")):
        cmd += ["--ro-bind", source, "/test/" + name]
    log = root.parent / (phase + ".log")
    with log.open("xb") as stream:
        result = subprocess.run(cmd + ["python3", "-Bu", "/test/players.py", phase] + java, stdout=stream,
                                stderr=subprocess.STDOUT, timeout=200)
    for name in FILES:
        (root.parent / f"{phase}-{name}").write_bytes((root / "config" / name).read_bytes())
    return boot.summarize(log, result.returncode, jars)


def expect(text, *lines):
    missing = [line for line in lines if line not in text]
    if missing:
        raise ValueError(f"Missing from the log: {missing}")


def check(folder):
    report = json.loads((folder / "result.json").read_text())
    notes = {}
    for phase in ("first", "restart"):
        state, log = report[phase], (folder / (phase + ".log")).read_text(errors="replace")
        notes[phase] = json.loads((folder / "world-copy" / (phase + "-admin.json")).read_text())
        if not state["ready"] or not state["stopped"] or state["exit"] or state["unsafe_diagnostics"]:
            raise ValueError("Unexpected server state on " + phase)
        if not all(notes[phase]["connected"]):
            raise ValueError("A client disconnected on " + phase)
        if re.search(r"AssertionError|Command exception|generated an exception|/sugarcane .* failed|hunter2(?!$)", log):
            raise ValueError("Unexpected failure or a printed secret on " + phase)
        expect(log, "Players: 2, worlds: ", "Tick threads: 4, ", "busiest first (last 15 seconds)", "waiting to be sent to 2 players",
               "! DeniedProbe was not loaded: blocked by a deny line in", "Running through the compatibility layer: AdminProbe v1 (automatic, owner and async)",
               "Saved logs/sugarcane-report-", "There is no setting no.such-setting in canvas-worlds.yml", "proxies.velocity.secret = (hidden)")
        # One plugin that is refused every second stays one line, and it says why.
        if not re.search(r"! AdminProbe was refused [1-9][0-9]* times? \(schedule\): missing owner.* lab.AdminProbe \(lambda\) may run", log):
            raise ValueError("The doctor did not report the refused plugin on " + phase)
        rows = re.findall(r"INFO\]: \w+ -?\d+, -?\d+  [\d.]+ TPS, [\d.]+ ms, \d+% busy, 1 player,", log)
        if len(rows) < 4:
            raise ValueError(f"Expected both players' regions twice on {phase}: {rows}")
    log = (folder / "first.log").read_text(errors="replace")
    expect(log, "networking.filter-velocity-packet was false and is now true. It is in effect now.", "This setting is true or false.",
           "Not saved. Expected value > 0.0, got -5.0", 'Not saved. "NOPE" is not a value this setting takes. /sugarcane get server region-scheduler.guard-severity explains it.',
           'Not saved. Single word must not contain whitespace, got: "two words"', "This is a secret, and commands are logged.", "The menu needs a player.",
           "misc.max-joins-per-tick was 5 and is now 7. It takes effect after a restart.", "There is no settings file nothing.",
           "sugarcane.villagers.search-radius.acquire-poi was 48 and is now 32. It is loaded.",
           "purpur-containers.barrel-rows was 3 and is now 6. It takes effect after a restart.",
           "server-mod-name was Sugarcane and is now Canefield.", "Loaded Paper's settings files", "Forgot the refused plugin actions")
    if log.count("INFO]: Not saved. ") != 4:
        raise ValueError("Expected four refused values, the menu's included")
    changed = {}
    for name in FILES:
        after = (folder / ("first-" + name)).read_text()
        if after != (folder / ("restart-" + name)).read_text():
            raise ValueError(name + " changed during a restart")
        changed[name] = after
    for name, lines in (("canvas-server.yml", ("filter-velocity-packet: true", "overloaded-log-millis: 5000", 'guard-severity: "THROW"',
                                               'server-mod-name: "Canefield"', "barrel-rows: 6")),
                        ("canvas-worlds.yml", ("disable-criterion-trigger: true", "disable-snow-light-checks: true",
                                               "disable-grass-light-checks: true", "cactus-check-survival-before-growth: false")),
                        ("paper-global.yml", ("max-joins-per-tick: 7",)),
                        ("paper-world-defaults.yml", ("acquire-poi: 32", "baby-zombie-movement-modifier: 0.5"))):
        expect(changed[name], *lines)
        if changed[name].count("#") < 20:
            raise ValueError(name + " lost its comments")
    expect((folder / "restart.log").read_text(errors="replace"), "networking.filter-velocity-packet = true", "misc.max-joins-per-tick = 7",
           "disable-snow-light-checks = true", "disable-grass-light-checks = true", "disable-criterion-trigger = true",
           "sugarcane.villagers.search-radius.acquire-poi = 32")
    if notes["first"]["barrel"] != [63, 63, 63] or notes["restart"]["barrel"] != [90]:
        raise ValueError(f"Barrel sizes: {notes}")
    if notes["first"]["refused"] != [0, 0]:
        raise ValueError("A player without permission used the command")
    pages = notes["first"]["menus"]
    if len({pid for pid, *_ in pages}) != 1 or any(secret for *_, secret in pages):
        raise ValueError(f"Unexpected menus: {pages}")
    wanted = ("sugarcane menu server", "sugarcane menu worlds combat", "sugarcane menu worlds combat.",
              "sugarcane menu set worlds disable-criterion-trigger true", "sugarcane menu set worlds disable-criterion-trigger false",
              "sugarcane menu set server region-scheduler.overloaded-log-millis $(value)",
              "sugarcane menu set server region-scheduler.overloaded-log-millis $(value)", "sugarcane menu paper")
    for (_, commands, *_), start in zip(pages, wanted, strict=True):
        if not any(command.startswith(start) for command in commands):
            raise ValueError(f"No button for {start}: {commands}")
    reports = sorted((folder / "world-copy/logs").glob("sugarcane-report-*.txt"))
    text = reports[0].read_text()
    expect(text, "Worth a look", "AdminProbe v1 (automatic, owner and async)", "Busiest regions")
    if len(reports) != 2 or any(name in text for name in ("FieldTest", "RidgeTest", "4104", "12296")):
        raise ValueError("The shared report names a player or a place")


if __name__ == "__main__":
    os.umask(0o077)
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    for name in ("server", "mojang", "eula", "libraries", "out"):
        parser.add_argument(name, type=lambda value: Path(value).resolve())
    args = parser.parse_args()
    args.out.mkdir(mode=0o700)
    cp = os.pathsep.join(map(str, sorted(args.libraries.rglob("*.jar"))))
    args.jars = []
    for name in ("AdminProbe", "DeniedProbe"):
        classes = args.out / name
        subprocess.run(["javac", "-proc:none", "--release", "25", "-cp", cp, "-d", classes, HERE / "AdminProbe.java"], check=True)
        (classes / "plugin.yml").write_text(f"name: {name}\nversion: '1'\nmain: lab.AdminProbe\napi-version: '26.4'\n")
        jar = args.out / (name + ".jar")
        subprocess.run(["jar", "--create", "--file", jar, "--date=2026-01-01T00:00:00Z", "-C", classes, "."], check=True)
        args.jars.append(jar)
    args.region, args.players, args.delay, args.profiles, args.auto = True, True, 0, None, True
    args.out = args.out / "run"
    boot.main(args, runner=run)
    check(args.out)
    print("PASS reports, live settings, refused values, the menu, two admins at once and a restart")
