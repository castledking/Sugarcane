"""Check ShopGUIPlus 1.115.0 with a funded buyer and an unfunded control across restart."""
import argparse
from functools import partial
import json
import os
from pathlib import Path
import re
import shutil
import sqlite3
import subprocess
from zipfile import ZipFile

import boot
import check_coins
import check_services

HERE = Path(__file__).resolve().parent
PINS = {
    **check_coins.PINS,
    "LuckPerms": "6b6ed766d20ace64c238ef86343c9b1d5474152491436f7c838132aba11f2602",
    "ShopGUIPlus": "1e98f1481d35750412993f63f3ae8fb7505fbbfdb6964caa5479ed61413f50e9",
}
RULES = [*check_coins.RULES, "bridge.nightcore-format=edc8e5ad677f6208412859b5099ea4a0995b73ed9221743f954cc2ea266ee592"]
NAMES = ("FieldTest", "RidgeTest")


def require(condition, reason):
    if not condition:
        raise ValueError(reason)


def seed(root, cache, assets):
    # Never copy permission records, credentials or worlds. Record the offline library set.
    dependencies = {}
    for source in sorted((cache / "plugins/LuckPerms/libs").glob("*.jar")):
        require(source.is_file() and source.resolve().is_relative_to(cache), "Invalid permissions library")
        dependencies[str(source.relative_to(cache))] = boot.digest(source)
    require(dependencies, "Supply the LuckPerms library cache")
    for name, digest in check_services.PINS["files"].items():
        if name.startswith(("libraries/", "plugins/nightcore/")):
            dependencies[name] = digest
    for name, digest in dependencies.items():
        source = assets if name.startswith("plugins/nightcore/") else cache / name
        dest = root / name
        dest.parent.mkdir(parents=True, exist_ok=True)
        shutil.copyfile(source, dest)
        require(boot.digest(dest) == digest, "Unexpected dependency " + name)
    (root.parent / "dependencies.json").write_text(json.dumps(dependencies, indent=2))


def run(root, phase, jars, delay, players, *, cache, assets):
    if phase == "first":
        seed(root, cache, assets)
    java = ["java", "-XX:ActiveProcessorCount=2", "-XX:+UseSerialGC", "-Xms256M", "-Xmx1200M",
            "-Duser.home=/lab/home", "-Djava.awt.headless=true", "-Dterminal.ansi=false",
            "-Dterminal.jline=false", "-jar", "server.jar", "nogui"]
    cmd = boot.BOX[:-1] + ["--hostname", "localhost", boot.BOX[-1], root, "/lab", "--chdir", "/lab",
                           "--ro-bind", check_coins.HERE / "stock_players.py", "/test/stock_players.py",
                           "--ro-bind", check_coins.HERE.parent / "region-tests/client.py", "/test/client.py",
                           "--ro-bind", HERE / "shop_players.py", "/test/players.py",
                           "--setenv", "TMPDIR", "/lab/home", "python3", "-Bu", "/test/players.py", phase] + java
    log = root.parent / (phase + ".log")
    with log.open("xb") as stream:
        process = subprocess.run(cmd, stdout=stream, stderr=subprocess.STDOUT, timeout=225)
    result = boot.summarize(log, process.returncode, jars)
    result["log_sha256"] = boot.digest(log)
    if not process.returncode:
        result["actions"] = json.loads((root / (phase + "-actions.json")).read_text())
        with sqlite3.connect((root / "plugins/CoinsEngine/data.db").as_uri() + "?mode=ro", uri=True) as db:
            result["balances"] = db.execute("SELECT name, coins, money FROM coinsengine_users ORDER BY name").fetchall()
    return result


def main():
    os.umask(0o077)
    parser = argparse.ArgumentParser(description=__doc__)
    for name in ("server", "mojang", "eula", "cache", "assets", "out"):
        parser.add_argument(name, type=lambda p: Path(p).resolve())
    parser.add_argument("jars", nargs=len(PINS), type=Path)
    args = parser.parse_args()
    if {boot.describe(p)["name"]: boot.digest(p) for p in args.jars} != PINS:
        parser.error("Supply the five pinned plugins")
    args.out.mkdir(mode=0o700)
    args.profiles = args.out / "profiles.properties"
    args.profiles.write_text("\n".join(RULES) + "\n")
    args.out = args.out / "run"
    args.region, args.players, args.delay = True, True, 0
    boot.main(args, runner=partial(run, cache=args.cache, assets=args.assets))
    print("PASS", check(args.out))


def check_player(world, phase, actions, index):
    name = NAMES[index]
    player = actions[name]
    require(player["connected"] and player["positions"][-1] == actions["origins"][index], name + " disconnected or moved")
    packets = json.loads((world / f"{phase}-{name}-menus.json").read_text())
    opened = [(p[1], bytes.fromhex(p[2])) for p in packets if p[0] == "open"]
    titles = [b"Ores (page 1)", b"Buying Diamond", b"Ores (page 1)",
              b"Ores (page 1)", b"Selling Diamond", b"Ores (page 1)"]
    require(len(opened) == len(titles) and all(title in raw for (_, raw), title in zip(opened, titles)),
            name + " missing or unexpected shop menus")
    require(player["windows"] == [[menu, raw[0]] for menu, raw in opened], "Screen IDs differ")
    require(len({menu for menu, _ in opened}) == 6, "Missing menu transition")
    for menu, raw in opened:
        require(any(p[0] == "contents" and p[1] == menu and p[3] == (raw[0] + 1) * 9 + 36 for p in packets),
                name + " missing full window contents")
    receipts = []
    for side, text in (("buy", ("You bought", "You need")), ("sell", ("You sold", "You don't have"))):
        action = actions[side][index]
        messages = [m for m in action["chat"] if "Shop >" in m[1]]
        require(len(messages) == 1 and messages[0][0] == 125, "Expected one system chat receipt")
        line = messages[0][1]
        require(text[index] in line and "8 x Diamond" in line, name + " incorrect receipt")
        if side == "buy" or index == 0:
            price = "$1,000" if side == "buy" else "$100"
            require(re.search(re.escape(price) + r"(?![\d,.])", line), name + " incorrect price")
        receipts.extend(messages)
    require([m for m in player["chat"] if "Shop >" in m[1]] == receipts, name + " extra or missing receipt")


def check_transactions(log, summary, initial):
    require(log.count("[ShopGUIPlus] FieldTest bought 8 x Diamond for $1,000 from ores shop") == 1
            and log.count("[ShopGUIPlus] FieldTest sold 8 x Diamond for $100 to ores shop") == 1
            and len(re.findall(r"\[ShopGUIPlus\] .* (?:bought|sold) ", log)) == 2, "Unexpected transaction log")
    stages = re.split(r"^COUNT (setup|bought|sold)$", log, flags=re.M)
    require(stages[1::2] == ["setup", "bought", "sold"], "Incomplete checkout sequence")
    for step, spent, count in zip(stages[2::2], (0, 1000, 900), (0, 8, 0)):
        for name, balance, items in (("FieldTest", initial - spent, count), ("RidgeTest", 0, 0)):
            inventory = f"Found {items} matching item(s) on player " if items else "No items were found on player "
            require(step.count(inventory + name + "\n") == 1, name + " wrong diamond count")
            require(step.count(f"{name}'s balance: ${balance:,}.\n") == 1, name + " wrong balance")
    require(summary["balances"] == [["FieldTest", 0, initial - 900], ["RidgeTest", 0, 0]], "Wrong saved balances")


def check(root):
    root = Path(root)
    result = json.loads((root / "result.json").read_text())
    world = root / "world-copy"
    plugins = result["plugins"]
    require(result["java"] == 25 and result["minecraft"] == "26.4.1" and result["players"] == 2
            and result["network"] == "isolated" and result["profiles"] == RULES
            and result["server"] == boot.digest(world / "server.jar"), "Wrong test environment")
    require(len(plugins) == len(PINS) and {p["name"]: p["sha256"] for p in plugins} == PINS,
            "Plugin set changed")
    require(json.loads((world / "ops.json").read_text()) == [], "Unexpected operator")
    jars = {boot.digest(path): path for path in (world / "plugins").glob("*.jar")}
    require(set(jars) == set(PINS.values()), "Changed or extra plugins")
    with ZipFile(jars[PINS["ShopGUIPlus"]]) as jar:
        for source, dest in (("config/1_21.yml", "config.yml"), ("shops/1_14-1_21/ores.yml", "shops/ores.yml")):
            require(jar.read(source) == (world / "plugins/ShopGUIPlus" / dest).read_bytes(), "Non-default shop")
    for phase, initial in (("first", 2000), ("restart", 1100)):
        summary = result[phase]
        log = root / (phase + ".log")
        require(summary["log_sha256"] == boot.digest(log), "Changed server log")
        actual = boot.summarize(log, summary["exit"], plugins)
        require(all(summary[k] == v for k, v in actual.items()), "Inconsistent lifecycle evidence")
        require(summary["ready"] and summary["stopped"] and not summary["exit"]
                and summary["workers"] == 4 and not summary["unsafe_diagnostics"], "Incomplete or unsafe boot")
        for name in PINS:
            row = summary["jar_results"][name]
            require(row["status"] == "started" and row["disabled_at_stop"] and not row["owner_denied"]
                    and not row["event_or_task_error"] and not row["plugin_errors"], name + " failed lifecycle")
        text = log.read_text()
        require("Loaded 9 shops with total of 164 items." in text and "Permissions support enabled." in text
                and "Using Vault as default economy provider." in text, "Incomplete shop startup")
        require(not re.search(r"(?:ERROR|SEVERE)\]:|WARN\]: \[ShopGUIPlus\]|Traceback ", text),
                "Investigate server error or ShopGUIPlus warning")
        funded = int(phase == "first")
        require(text.count("[LP] Set shopguiplus.shops.ores to true for default") == funded
                and text.count("Added $2,000 to FieldTest's balance") == funded, "Unexpected reseeding")
        actions = json.loads((world / (phase + "-actions.json")).read_text())
        require(actions == summary["actions"] and actions["complete"]
                and actions["origins"] == [[4104.5, -60, 8.5], [12296.5, -60, 8.5]], "Incomplete player trial")
        for i in range(2):
            check_player(world, phase, actions, i)
        check_transactions(text, summary, initial)
    return "ShopGUIPlus 1.115.0 buy, sell, both denials and saved balances on both boots without HeadDatabase"


if __name__ == "__main__":
    main()
