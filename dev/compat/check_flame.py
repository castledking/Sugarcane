"""Use one plugin from the FlameMC list with two real clients in separate regions, across two boots.

Give the plugin first, then its dependencies. The plugin comes from its author and runs in drop-in mode with no
compatibility profile. A native probe reads inventories, entities and balances on the region that owns them,
so the result does not depend on what the plugin says about itself. Every missing behaviour is listed.
--cached gives a Maven folder with the libraries a plugin downloads, since the test server has no network.
"""
import argparse
import functools
import hashlib
import json
import os
from pathlib import Path
import re
import shutil
import subprocess
from zipfile import ZipFile

import boot

HERE = Path(__file__).resolve().parent


# These load their downloaded libraries from their own folder. InteractiveChat needs a permission plugin next to Vault.
CACHES = {"Kingdoms": "plugins/Kingdoms/libs", "InteractiveChat": "plugins/LuckPerms/libs"}


def seed(root, plugin, phase):
    """Shorten requirements that would otherwise need minutes of play. Everything else stays at its default."""
    if plugin == "HeadDatabase" and phase == "first":
        # Synthetic heads in the plugin's own offline format. The menu also wants its default seasonal heads.
        kinds = "alphabet animals blocks decoration food-drinks humans humanoid miscellaneous monsters plants".split()
        heads = [(kind, 12 * i + n + 1, f"Lab {kind} {n}") for i, kind in enumerate(kinds) for n in range(12)]
        source, = [p for p in (root / "plugins").glob("*.jar") if boot.describe(p)["name"] == plugin]
        with ZipFile(source) as jar:
            tags = re.findall(r'^ *- "[\w.]+:([\d,]+):', jar.read("config.yml").decode(), re.M)
        if len(tags) < 10:
            raise ValueError("Unexpected HeadDatabase config")
        used = {n for _, n, _ in heads}
        heads += [("decoration", n, f"Lab season {n}") for n in sorted({int(n) for tag in tags for n in tag.split(",")} - used)]
        folder = root / "plugins/HeadDatabase"
        folder.mkdir()
        (folder / "local.database").write_text("".join(
            f"{kind};{n};{name};{hashlib.sha256(str(n).encode()).hexdigest()};0;lab\n" for kind, n, name in heads))
        return
    if plugin == "UltimateAutoRestart":
        (root / "start.sh").write_text(f"echo {phase} >> restarts.txt\n")
        return
    if phase != "first" or plugin not in ("BattlePass", "CombatLog"):
        if plugin == "CombatLog":
            config = root / "plugins/CombatLog/config.yml"
            text = config.read_text()
            if text.count("mode: commands") != 1:
                raise ValueError("Unexpected CombatLog config")
            config.write_text(text.replace("mode: commands", "mode: kill"))
        return
    folder = root / "plugins" / plugin
    folder.mkdir()
    if plugin == "BattlePass":
        (folder / "quests.yml").write_text("quests:\n  digger:\n    name: Digger\n    description: Dig one grass block\n"
                                           "    type: BREAK_BLOCKS\n    target-value: GRASS_BLOCK\n    required-amount: 1\n"
                                           "    experience-reward: 50\n    repeatable: true\n")
        return
    source, = [p for p in (root / "plugins").glob("*.jar") if boot.describe(p)["name"] == plugin]
    with ZipFile(source) as jar:
        text = jar.read("config.yml").decode()
    for old, new in (("mode: none ", "mode: commands "), ("commands: [] ", "commands: ['say LOGOUT {player}'] ")):
        if text.count(old) != 1:
            raise ValueError("Unexpected CombatLog config")
        text = text.replace(old, new)
    (folder / "config.yml").write_text(text)


def run(root, phase, jars, delay, players, cached=None):
    plugin = jars[0]["name"]
    if cached and phase == "first":
        shutil.copytree(cached, root / CACHES.get(plugin, "libraries"))
    seed(root, plugin, phase)
    java = ["-Xmx1700M" if s.startswith("-Xmx") else "-XX:ActiveProcessorCount=4" if "ActiveProcessorCount" in s
            else s for s in boot.JAVA]
    cmd = boot.BOX[:-1] + ["--hostname", "localhost", boot.BOX[-1], root, "/lab", "--chdir", "/lab",
                           "--ro-bind", HERE / "stock_players.py", "/test/stock_players.py",
                           "--ro-bind", HERE.parent / "region-tests/client.py", "/test/client.py",
                           "--ro-bind", HERE / "flame_players.py", "/test/players.py",
                           "python3", "-Bu", "/test/players.py", plugin + ":" + phase] + java
    log = root.parent / (phase + ".log")
    with log.open("xb") as stream:
        result = subprocess.run(cmd, stdout=stream, stderr=subprocess.STDOUT, timeout=220)
    return boot.summarize(log, result.returncode, jars)


def late_timer(log, jar):
    """InteractionVisualizer's furnace timer can still fire while the plugin shuts down, and is then refused.

    Paper also cancels a plugin's timers only after it is disabled, so this is not a thread problem.
    Returns the result without that one error, or None if it is not there.
    """
    before, disabling, after = log.partition("[InteractionVisualizer] Disabling InteractionVisualizer ")
    kept, count = re.subn(r"Async task for InteractionVisualizer \S+ generated an exception\n"
                          r"org\.bukkit\.plugin\.IllegalPluginAccessException: Plugin attempted to register task while disabled\n"
                          r"(?=(?:\tat .*\n)*\tat .*\.blocks\.FurnaceDisplay\.)", "", after)
    return boot.assess(before + disabling + kept, jar) if count == 1 else None


def problems(plugin, phase, log, seen, state, starts):
    """Compare what the clients and the probe saw with what the plugin promises."""
    first = phase == "first"
    lines = [line.partition("FLAME ")[2] for line in log.splitlines() if "FLAME " in line]
    pets = [re.sub(r"ITEM=\d+, ", "", line) for line in lines]  # Pets drop items now and then.
    bad = []

    def want(what, good):
        if not good:
            bad.append(what)

    want("a client was disconnected", all(seen["connected"]) or plugin == "UltimateAutoRestart")
    want("the plugin or server reported an error: " + json.dumps(state),
         state["jar_results"][plugin]["status"] == "started" and not state["unsafe_diagnostics"])
    if plugin == "Anti-Silverfish-Farm":
        want("infested farm silverfish were not stopped", all(f"silverfish infested {x} present=0" in lines for x in (4104, 12296)))
        want("ordinary silverfish were stopped", all(f"silverfish healthy {x} present=1" in lines for x in (4104, 12296)))
        want("/asfreload", seen["reload"])
    elif plugin == "Badwords":
        want("a blocked word reached another player", not seen["blocked"])
        want("ordinary chat was lost", seen["allowed"])
        want("a removed word stayed blocked", first or seen["after_remove"])
    elif plugin == "PlayerWarps":
        for key in ("command_teleport", "menu_teleport", "search_hidden", "search_menu"):
            want(key, seen[key])
        want("menu contents", seen["menu"] == 90)
        want("another player could rename a warp", not first or seen["not_owner"])
    elif plugin == "SetModelData":
        want("operator's item", any(line.startswith("items model FieldTest") and line.endswith("model=77") for line in lines))
        want("an ordinary player could change an item", any(line.startswith("items model RidgeTest") and line.endswith("model=none") for line in lines))
        want("refusal message", seen["refused"])
    elif plugin == "BattlePass":
        prize = "{DIAMOND=5, EXPERIENCE_BOTTLE=5, GOLDEN_APPLE=3}" if first else "{}"
        for name in ("FieldTest", "RidgeTest"):
            got = [line.removeprefix(f"items {when} {name} ").removesuffix(" model=none")
                   for when in ("once", "twice") for line in lines if line.startswith(f"items {when} {name} ")]
            want(f"{name} should hold {prize} after one and two claims, got {got}", got == [prize, prize])
            want(f"{name} quest progress", seen[name]["quest"])
            want(f"{name} claim messages {seen[name]}", (seen[name]["claimed"], seen[name]["already"]) == ((1, 1) if first else (0, 2)))
    elif plugin == "CombatLog":
        want("combat timers", all(seen["timers"]))
        want("the timer did not follow its player", seen["timer_followed"])
        want("the timer did not end", seen["timer_ended"])
        want("logout broadcast", seen["broadcast"] == 1)
        want("logout punishment command", seen["punished"] == (1 if first else 0))
        want("logout punishment kill", seen["dead"] != first)
    elif plugin == "ChatBubbles":
        want(f"the hologram plugin itself does not work, got {seen['control']}", [bool(n) for n in seen["control"]] == [True, True, False])
        want(f"nearby players and nobody else should see the bubble, got {seen['bubble']}", [bool(n) for n in seen["bubble"]] == [True, True, False])
        want(f"a distant player sees only their own bubble, got {seen['distant']}", [bool(n) for n in seen["distant"]] == [False, False, True])
    elif plugin == "osNewbie":
        want(f"protection timers, got {seen['timers']}", seen["timers"] == [first, True])
        for key in ("shielded_attack", "shielded_fall", *(("shielded_attacker", "renewed_fall") if first else ())):
            want(f"a protected player was hurt or could attack: {key} {seen[key]}", seen[key] == 0)
        for key in ("open_attack", *(("open_fall",) if first else ())):
            want(f"a player without protection was not hurt: {key} {seen[key]}", seen[key] == 1)
    elif plugin == "PlayerAuctions":
        want("the listed item stayed in the seller's inventory", any(line.startswith("items listed FieldTest {}") for line in lines))
        want("auction menu", seen["market"] == 90 and seen["seller_market"] == 90 and seen["mailbox"])
        want("the buyer did not get the item", any(line.startswith("items bought RidgeTest {DIAMOND=3}") for line in lines))
        want("the buyer was not charged once", any(line.startswith("money bought ") and "RidgeTest=75.0" in line for line in lines))
        want("the seller was not paid", any(line.startswith("money claimed ") and "FieldTest=123.75" in line for line in lines))
    elif plugin == "UltraCosmetics":
        if first:
            want("cosmetics menu", seen["menu"] == 90)
            want("the pet did not appear for its owner and a neighbour", "near spawned FieldTest {PIG=1}" in pets and seen["pet_shown"])
            want("the pet did not follow into another region", "near followed FieldTest {PIG=1}" in pets)
            want("the neighbour did not see the morph start and end", seen["morph_shown"] and seen["morph_cleared"])
            for when in ("lifted", "carried"):
                want(f"a flying owner's pet and its lift: {when}", f"near {when} FieldTest {{HAPPY_GHAST=1, PIG=1}}" in pets)
            want("the lift stayed after landing", "near landed FieldTest {PIG=1}" in pets)
            want("the pet did not follow into another world and back",
                 "near nether FieldTest {PIG=1}" in pets and "near returned FieldTest {PIG=1}" in pets)
            want("the pet did not walk after its owner", "near walked FieldTest {PIG=1}" in pets)
        else:
            want("the pet did not return after a restart", "near rejoined FieldTest {PIG=1}" in pets)
            want("the pet stayed after clearing", "near cleared FieldTest {}" in pets)
    elif plugin == "InteractiveChat":
        for name in ("item", "inventory"):
            want(f"{name} was not shared once, got {seen[name + '_shared']}", seen[name + "_shared"] == 1)
            want(f"the shared {name} did not open for a player in another region",
                 any(line.startswith(f"menu {name} RidgeTest ") and "=DIAMONDx7'" in line for line in lines))
    elif plugin == "InteractionVisualizer":
        for name in ("FieldTest", "RidgeTest"):
            want(f"{name} should see the furnace display, got {seen[name]}", all(seen[name]))
        want(f"a distant player saw it too, got {seen['Sched0']}", not any(seen["Sched0"]))
    elif plugin == "Oraxen":
        if first:
            want("item menu", seen["menu"] == 90)
            want("custom item", any(line.startswith("items given RidgeTest {PAPER=2}") for line in lines))
            want("placing it did not use one", any(line.startswith("items placed RidgeTest {PAPER=1}") for line in lines))
            want("an ordinary player could give items", seen["refused"] and any(line.startswith("items refused RidgeTest {PAPER=1}") for line in lines))
        block = [line.removeprefix(f"block {phase} ") for line in lines if line.startswith(f"block {phase} ")]
        want(f"the custom block is missing, got {block}", len(block) == 1 and block[0].startswith("minecraft:note_block"))
    elif plugin == "UltimateAutoRestart":
        want("countdown for both players", seen["countdown"])
        want("the server did not restart", seen["restarting"])
        want(f"players were not told about a restart, got {seen['reasons']}", all("restarting" in text for text in seen["reasons"]))
        want("the start script did not run exactly once", "Attempting to restart with ./start.sh" in log
             and starts.read_text().split().count(phase) == 1)
    elif plugin == "HeadDatabase":
        want("an ordinary player could open it", not first or seen["refused"])
        want("main menu", any(line.startswith("menu main FieldTest ") and line.count("=PLAYER_HEADx1") >= 10 for line in lines))
        want("search", any(line.startswith("menu search RidgeTest ") and "0=PLAYER_HEADx1'Lab blocks 3'" in line for line in lines))
        had = 0 if first else 4
        want("clicking a head", any(line.startswith(f"items clicked RidgeTest {{PLAYER_HEAD={had + 1}}}") for line in lines))
        want("console gift", any(line.startswith(f"items given RidgeTest {{PLAYER_HEAD={had + 4}}}") for line in lines))
    elif plugin == "Kingdoms":
        want("creating two kingdoms at once", not first or all(seen["created"]))
        want("another kingdom's page", seen["shown"])
        want("a stranger was not warned", seen["protected"])
        want("a stranger broke a claimed block", any(line.startswith("block other minecraft:grass_block") for line in lines))
        want("the owner could not build", "block own minecraft:air" in lines)
        want("/k home into another region", seen["home"])
    elif plugin == "NotBounties":
        def owns(when, *balances):
            return any(line.startswith(f"money {when} ") and all(b in line for b in balances) for line in lines)

        if first:
            want("the first bounty should cost 10 once", owns("paid", "FieldTest=90.0"))
            want("the hunter should receive 10 once", owns("claimed", "FieldTest=90.0", "Sched0=110.0"))
            want("the second bounty should cost 4 once", owns("second", "FieldTest=86.0", "Sched0=110.0"))
        else:
            # The probe's bank starts every boot with 100 for each player.
            want("a saved bounty should pay 4 after a restart", owns("claimed", "RidgeTest=104.0"))
            want("a bounty paid twice", owns("again", "RidgeTest=104.0"))
    return bad


def check(folder):
    report = json.loads((folder / "result.json").read_text())
    plugin = report["plugins"][0]["name"]
    failed = False
    for phase in ("first", "restart"):
        state = report[phase]
        if not state["ready"] or not state["stopped"] or state["exit"] or state["workers"] != 4:
            raise ValueError("Unexpected server state on " + phase)
        log = (folder / (phase + ".log")).read_text(errors="replace")
        late = late_timer(log, report["plugins"][0]) if plugin == "InteractionVisualizer" else None
        if late:
            print("NOTE", phase, "a furnace timer was refused while the plugin shut down")
            state["jar_results"][plugin] = late
        seen = json.loads((folder / "world-copy" / (phase + "-flame.json")).read_text())
        for problem in problems(plugin, phase, log, seen, state, folder / "world-copy/restarts.txt"):
            failed = True
            print("PROBLEM", phase, problem)
    print("FAIL" if failed else "PASS", plugin, report["plugins"][0]["version"], report["plugins"][0]["sha256"])
    return failed


if __name__ == "__main__":
    os.umask(0o077)
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    for name in ("server", "mojang", "eula", "libraries", "out", "vault"):
        parser.add_argument(name, type=lambda value: Path(value).resolve())
    parser.add_argument("--cached", type=lambda value: Path(value).resolve())
    parser.add_argument("jars", nargs="+", type=lambda value: Path(value).resolve())
    args = parser.parse_args()
    args.out.mkdir(mode=0o700)
    classes, probe = args.out / "classes", args.out / "FlameProbe.jar"
    cp = os.pathsep.join([*map(str, sorted(args.libraries.rglob("*.jar"))), str(args.vault)])
    subprocess.run(["javac", "-proc:none", "-nowarn", "--release", "25", "-cp", cp, "-d", classes, HERE / "FlameProbe.java"], check=True)
    (classes / "plugin.yml").write_text("name: FlameProbe\nversion: '1'\nmain: lab.FlameProbe\napi-version: '26.4'\n"
                                        "folia-supported: true\nsoftdepend: [Vault]\nload: STARTUP\n"
                                        "commands: {flameprobe: {permission: flameprobe.use}}\n"
                                        "permissions: {flameprobe.use: {default: op}}\n")
    subprocess.run(["jar", "--create", "--file", probe, "--date=2026-01-01T00:00:00Z", "-C", classes, "."], check=True)
    args.jars.append(probe)
    args.region, args.players, args.delay, args.profiles, args.auto = True, True, 0, None, True
    args.out = args.out / "run"
    boot.main(args, runner=functools.partial(run, cached=args.cached))
    raise SystemExit(check(args.out))
