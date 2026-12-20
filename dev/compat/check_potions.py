"""Check real PotionStacker pickups, throws, interrupted use and survival drinks on two boots."""
import argparse
import json
import os
from pathlib import Path
import re
import subprocess

import boot

HERE = Path(__file__).resolve().parent
PLUGIN = "b5aedd1bd0765d6657968d9ee7c3b09923af9d00fdafebcfc4e829cedd2e8230"
RULE = "PotionStacker=owner-and-async:ec52147b84b958cb07b59566721d60b48824628629f41a803b777cf9cea23d7e"


def run(world, phase, jars, delay, players):
    java = ["-Xmx1200M" if s.startswith("-Xmx") else "-XX:ActiveProcessorCount=3"
            if "ActiveProcessorCount" in s else s for s in boot.JAVA]
    cmd = boot.BOX[:-1] + ["--hostname", "localhost", boot.BOX[-1], world, "/lab", "--chdir", "/lab",
                           "--ro-bind", HERE / "stock_players.py", "/test/stock_players.py",
                           "--ro-bind", HERE.parent / "region-tests/client.py", "/test/client.py",
                           "--ro-bind", HERE / "potions_players.py", "/test/players.py",
                           "python3", "-Bu", "/test/players.py", phase] + java
    log = world.parent / (phase + ".log")
    with log.open("xb") as stream:
        result = subprocess.run(cmd, stdout=stream, stderr=subprocess.STDOUT, timeout=190)
    return boot.summarize(log, result.returncode, jars)


STAGES = ["initial", "ready", "veto", "early", "after", "release", "drink", "swap", "end"]
CLIENTS = {"FieldTest": (4104.5, "water"), "RidgeTest": (12296.5, "awkward")}


def inventory(log, name, phase, control):
    if re.findall(r"^POTION_INVENTORY (\w+)$", log, re.M) != STAGES:
        raise ValueError("Missing inventory checkpoint")
    row = r"\{Slot: (\d+)b, id: \"minecraft:(\w+)\", count: (\d+)"
    groups = re.findall(rf"{name} has the following entity data: (\[.*\])$", log, re.M)
    if len(groups) != len(STAGES):
        raise ValueError("Missing or extra inventory report")
    snapshots = {}
    for stage, value in zip(STAGES, groups):
        if stage == "initial" and phase == "first":
            if value != "[]":
                raise ValueError("Non-empty first inventory")
            snapshots[stage] = []
            continue
        restored = int(phase == "restart")
        active = int(not control)
        changes = active * (restored + int(stage in ("drink", "swap", "end")))
        throws = active * (2 if stage == "initial" or STAGES.index(stage) >= 4 else int(stage == "early"))
        remainder = 3 if control and restored and stage != "initial" else 1
        expected = [(0, "splash_potion", 16 - throws), (1, "splash_potion", remainder),
                    (2, "potion", 3 - changes)]
        if stage != "swap":
            expected.append((3, "lingering_potion", 3 - active * (restored + int(stage == "end"))))
        expected.append((4, "stone", 2))
        if changes:
            expected.append((5, "glass_bottle", changes))
        actual = [(int(slot), kind, int(count)) for slot, kind, count in re.findall(row, value)]
        if actual != expected or value.count("Slot: ") != len(actual):
            raise ValueError(f"{name} inventory mismatch at {stage}: {actual}")
        for item in re.split(r", (?=\{Slot: )", value[1:-1]):
            if "potion" not in item:
                if "components:" in item:
                    raise ValueError("Changed unrelated item")
                continue
            if ('"minecraft:max_stack_size": 16' not in item
                    or f'potion: "minecraft:{CLIENTS[name][1]}"' not in item
                    or ('"minecraft:use_cooldown": {seconds: 1.0f}' in item) != (not control)):
                raise ValueError(f"Wrong potion components for {name}")
        snapshots[stage] = [n for _, _, n in expected]
    return snapshots


def verify_actions(player, phase, log, control=False):
    name = player["name"]
    if (not player["connected"] or player["protocol"] != 779
            or player["position"] != [CLIENTS[name][0], -60., 8.5]):
        raise ValueError("Wrong or disconnected player")
    events = player["events"]
    if sorted(e[0] for e in events) != [e[0] for e in events]:
        raise ValueError("Out-of-order captures")

    def select(label):
        return [e for e in events if e[2] == label]

    uses = select("use")
    if ([(e[1], e[3], e[4]) for e in uses] != [
            ("veto", 1, 0), ("first", 2, 0), ("early", 3, 0), ("after", 4, 0),
            ("interrupted", 5, 0), ("drink", 7, 0), ("offhand", 9, 1), ("retry", 10, 1)]
            or [(e[1], e[3]) for e in select("action")] != [("release", 6), ("swap", 8), ("return", 8)]):
        raise ValueError("Missing use, release, or hand swap")

    # Protocol 779 item entities use type 74. Check exact pickup recipient and amount.
    drops = [(e[1], e[3]) for e in select("entity") if e[4] == 74]
    expected = (["splash_potion"] * 17 + ["potion"] * 3 + ["lingering_potion"] * 3 + ["stone"] * 2
                if phase == "first" else ["splash_potion"] * 2)
    pickups = select("pickup")
    if ([kind for kind, _ in drops] != expected or len(set(x for _, x in drops)) != len(expected)
            or sorted((e[1], e[3]) for e in pickups) != sorted(drops)
            or not all(e[4:] == [player["entity"], 1] for e in pickups)):
        raise ValueError("Missing, duplicated, or misdirected pickup")

    observed = re.findall(rf"\[PotionProbe\] {name} (.*)$", log, re.M)
    projectiles = [(e[1], e[3], e[4]) for e in select("entity") if e[4] in (110, 111)]
    summary = dict(entity=player["entity"], pickups=len(pickups), projectiles=projectiles)
    summary["slots"] = inventory(log, name, phase, control)
    if control:
        if observed or projectiles or [e[4] for e in select("cooldown")] != [20, 0] * 5:
            raise ValueError("Expected blocked uses on the old launcher")
        summary["premature_cooldowns"] = len(select("cooldown")) // 2
        return summary

    if [re.sub(r" id=\d+$", "", entry) for entry in observed] != [
            "veto SPLASH_POTION", "launch SPLASH_POTION", "launch SPLASH_POTION",
            "consume POTION", "launch LINGERING_POTION"]:
        raise ValueError("Unexpected projectile or consumption event")
    veto, first, after, offhand = [int(x.split(" id=")[1]) for x in observed if " id=" in x]
    if (len({veto, first, after, offhand}) != 4
            or projectiles != [("first", first, 110), ("after", after, 110), ("offhand", offhand, 111)]):
        raise ValueError("Missing or extra projectile, or cancelled launch was delivered")
    handed = [(e[1], e[4]) for e in select("slot") if e[3] == 45 and e[1] != "login"]
    before = 3 if phase == "first" else 2
    if handed != [("swap", before), ("offhand", before - 1), ("retry", before - 1), ("return", 0)]:
        raise ValueError("Unexpected off-hand stack")
    cooldowns = select("cooldown")
    expected = ["splash_potion", "splash_potion", "potion", "lingering_potion"]
    if [e[3:] for e in cooldowns] != [["minecraft:" + key, ticks] for key in expected for ticks in (20, 0)]:
        raise ValueError("Missing or duplicated cooldown")
    times = {e[1]: e[0] for e in uses}
    millis = []
    for index, stage in enumerate(("first", "after", "drink", "offhand")):
        start, end = cooldowns[2 * index:2 * index + 2]
        if start[1] != stage or not 800 <= end[0] - start[0] <= 1400:
            raise ValueError("Premature cooldown, missing expiry, or wrong duration")
        millis.append(end[0] - start[0])
    if not (cooldowns[0][0] <= times["early"] < cooldowns[1][0] <= times["after"]
            and cooldowns[6][0] <= times["retry"] < cooldowns[7][0]
            and 1400 <= cooldowns[4][0] - times["drink"] <= 2200):
        raise ValueError("Retry not within cooldown or drink cooldown started before consumption")
    summary.update(cooldown_ms=millis, consume_ms=cooldowns[4][0] - times["drink"], veto=veto)
    return summary


def check(root, control=False):
    data = json.loads((root / "result.json").read_text())
    world = root / "world-copy"
    if (data["minecraft"] != "26.4.1" or data["java"] != 25 or data["network"] != "isolated"
            or data["players"] != 2 or json.loads((world / "ops.json").read_text())
            or data["profiles"] != ["admission.default=strict", RULE]
            or (world / "config/sugarcane-legacy.properties").read_text().splitlines() != data["profiles"]
            or data["server"] != boot.digest(world / "server.jar")
            or [(p["name"], p["version"], p["sha256"], p["declares_folia"]) for p in data["plugins"]] != [
                ("PotionStacker", "1.0.0", PLUGIN, False),
                ("PotionProbe", "1", boot.digest(root.parent / "PotionProbe.jar"), True)]
            or sorted(boot.digest(p) for p in (world / "plugins").glob("*.jar")) != sorted(p["sha256"] for p in data["plugins"])):
        raise ValueError("Unexpected server, network, plugins or profile")
    for phase in ("first", "restart"):
        trial = data[phase]
        log_path = root / (phase + ".log")
        log = log_path.read_text()
        if (not trial["ready"] or not trial["stopped"] or trial["exit"] or trial["workers"] != 4
                or trial["unsafe_diagnostics"] or boot.summarize(log_path, 0, data["plugins"]) != trial
                or any(j["status"] != "started" or not j["disabled_at_stop"] for j in trial["jar_results"].values())
                or any(s in log for s in (" ERROR]", "Could not pass event", "generated an exception", "Traceback"))):
            raise ValueError("Unsafe or incomplete " + phase)
        capture = world / (phase + "-potions.json")
        rows = json.loads(capture.read_text())
        if [c["name"] for c in rows] != list(CLIENTS) or len({c["entity"] for c in rows}) != 2:
            raise ValueError("Expected two distinct players")
        trial.update(clients={c["name"]: verify_actions(c, phase, log, control) for c in rows},
                     log_sha256=boot.digest(log_path), packets_sha256=boot.digest(capture))
    return data


def main():
    os.umask(0o077)
    parser = argparse.ArgumentParser(description=__doc__)
    for name in ("server", "mojang", "eula", "libraries", "out", "plugin"):
        parser.add_argument(name, type=Path)
    parser.add_argument("--control", action="store_true", help="Require the original premature cooldown failure")
    args = parser.parse_args()
    if boot.digest(args.plugin) != PLUGIN or boot.digest(args.mojang) != boot.MC["26.4.1"]:
        parser.error("Expected PotionStacker 1.0.0 and Minecraft 26.4.1")
    args.out = args.out.resolve()
    args.out.mkdir(mode=0o700)
    classes = args.out / "classes"
    cp = os.pathsep.join(map(str, sorted(args.libraries.rglob("*.jar"))))
    subprocess.run(["javac", "-J-Xmx512M", "-proc:none", "--release", "25", "-cp", cp, "-d", classes,
                    HERE / "PotionProbe.java"], check=True)
    (classes / "plugin.yml").write_text("name: PotionProbe\nversion: '1'\nmain: lab.PotionProbe\napi-version: '26.4.1'\n"
                                        "folia-supported: true\ndepend: [PotionStacker]\n")
    probe = args.out / "PotionProbe.jar"
    subprocess.run(["jar", "--create", "--file", probe, "--date=2026-01-01T00:00:00Z", "-C", classes, "."], check=True)
    args.profiles = args.out / "profile.properties"
    args.profiles.write_text("admission.default=strict\n" + RULE + "\n")
    args.region, args.players, args.delay, args.jars = True, True, 0, [args.plugin, probe]
    args.out = args.out / "run"
    boot.main(args, runner=run)
    check(args.out, args.control)
    print("PASS", "blocked-use control" if args.control else "pickup, veto, throws, drinks and cooldowns", "on both boots")


if __name__ == "__main__":
    main()
