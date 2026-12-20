"""Verify the pinned AuraSkills 2.4.2 menu adapter on 26.3 through 26.4.1."""
import argparse
from functools import partial
import json
from pathlib import Path
import shutil
import subprocess

import boot

HERE = Path(__file__).resolve().parent
RULE = "bridge.auraskills-fill=c1fb8cd4c5bb74d10a856493abeb1f0b5f7877cccb845081f2f8c1aabadb7148"
PROTOCOLS = {"26.3": 777, "26.4": 778, "26.4.1": 779}
SKILLS = "2d5095c64975567e6dd9e6c4ea25baae5c8ceaaf5a6fce89741fa39030c87c2d"
JOIN = "b2c3ac60ea5cbda43f9446a6c22a23c6e370aa4beb85847a65e6564592b4e9d1"


def run(root, phase, jars, delay, players, *, cache, protocol):
    if phase == "first":
        for rel in ("net/kyori", "org/jetbrains/annotations", "org/jspecify", "com/google/auto",
                    "com/google/guava", "org/sonatype/oss", "org/xerial/sqlite-jdbc/3.42.0.0"):
            for source in (cache / rel).rglob("*"):
                if source.suffix not in (".jar", ".pom"):
                    continue
                if not source.is_file() or not source.resolve().is_relative_to(cache):
                    raise ValueError("Unexpected library " + str(source))
                dest = root / "libraries" / source.relative_to(cache)
                dest.parent.mkdir(parents=True, exist_ok=True)
                shutil.copyfile(source, dest)
    cmd = boot.BOX[:-1] + ["--hostname", "localhost", boot.BOX[-1], root, "/lab", "--chdir", "/lab",
                           "--ro-bind", HERE / "stock_players.py", "/test/stock_players.py",
                           "--ro-bind", HERE.parent / "region-tests/client.py", "/test/client.py",
                           "--ro-bind", HERE / "wire_players.py", "/test/wire_players.py",
                           "--ro-bind", HERE / "fill_players.py", "/test/players.py",
                           "python3", "-Bu", "/test/players.py", f"{phase}-{protocol}"] + boot.JAVA
    log = root.parent / (phase + ".log")
    with log.open("xb") as stream:
        result = subprocess.run(cmd, stdout=stream, stderr=subprocess.STDOUT, timeout=220)
    return boot.summarize(log, result.returncode, jars)


def check(root):
    data = json.loads((root / "result.json").read_text())
    world = root / "world-copy"
    protocol = PROTOCOLS[data["minecraft"]]
    pins = {p["name"]: p["sha256"] for p in data["plugins"]}
    paired = "ItemJoin" in pins
    expected = {"AuraSkills": SKILLS}
    if paired and protocol == 777:
        expected["ItemJoin"] = JOIN
    if (data["network"] != "isolated" or data["java"] != 25 or data["players"] != 2 or pins != expected
            or data["profiles"] != ["admission.default=strict", RULE] or json.loads((world / "ops.json").read_text())):
        raise ValueError("Unexpected fixture, privileges or profile")
    for phase in ("first", "restart"):
        run = data[phase]
        log = (root / (phase + ".log")).read_text()
        if (run["exit"] or run["workers"] != 4 or not run["ready"] or not run["stopped"] or run["unsafe_diagnostics"]
                or any(row["status"] != "started" or not row["disabled_at_stop"] for row in run["jar_results"].values())
                or log.count("Isolated AuraSkills 2.4.2 menu fillers per viewer") != 1
                or any(s in log for s in (" ERROR]", "EncoderException", "Could not pass event", "generated an exception"))
                or "[AuraSkills] Loaded 7 menus" not in log
                or paired and "[ItemJoin] 24/24 Custom item(s) loaded!" not in log):
            raise ValueError(f"{phase} lifecycle, adapter or packet error")
        people = json.loads((world / (phase + "-skills.json")).read_text())
        for name, x in [("FieldTest", 4104.5), ("RidgeTest", 12296.5)]:
            p = people[name]
            if (not p["connected"] or p["protocol"] != protocol or p["position"] != [x, -60., 8.5]
                    or len(p["screens"]) != 18 or len(p["contents"]) != 18
                    or log.count(name + " issued server command: /skills") != 18):
                raise ValueError(f"{phase} {name} incomplete session")
            for i, (screen, contents) in enumerate(zip(p["screens"], p["contents"]), 1):
                if (screen != [i, 4, "08000b596f757220536b696c6c73"] or contents[:2] != [i, 81]
                        or not contents[3]):
                    raise ValueError(f"{phase} {name} wrong inventory {i}")
            if paired:
                swords = [s for s in log.splitlines() if name + " has the following entity data:" in s]
                if len(swords) != 2 or any(not all(t in s for t in ('id: "minecraft:diamond_sword"', 'count: 1',
                        '"ItemJoin Name": "devine-item"', 'text: "Blazefury"')) for s in swords):
                    raise ValueError(f"{phase} {name} missing default ItemJoin sword")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    for key in ("server", "mojang", "eula", "cache", "out", "skills"):
        parser.add_argument(key, type=Path)
    parser.add_argument("--itemjoin", type=Path)
    args = parser.parse_args()
    version = next(v for v, digest in boot.MC.items() if digest == boot.digest(args.mojang))
    if boot.digest(args.skills) != SKILLS or args.itemjoin and (version != "26.3" or boot.digest(args.itemjoin) != JOIN):
        parser.error("Expected AuraSkills 2.4.2 and optionally ItemJoin 6.1.9-b1154 on 26.3 only")
    args.jars = [args.skills] + ([args.itemjoin] if args.itemjoin else [])
    args.out.mkdir(mode=0o700)
    args.profiles = args.out / "profiles.properties"
    args.profiles.write_text(RULE + "\n")
    args.out = args.out / "run"
    args.region, args.players, args.delay = True, True, 0
    runner = partial(run, cache=args.cache.resolve(strict=True), protocol=PROTOCOLS[version])
    boot.main(args, runner=runner, player_version=version)
    check(args.out)
    print(f"PASS {version} 72 complete skills menus across two boots")


if __name__ == "__main__":
    main()
