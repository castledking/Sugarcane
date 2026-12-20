"""Compare menu and reward behavior across two 26.4.1 starts, using local licensed fixtures."""
import argparse
import json
import os
from pathlib import Path
import shutil

import yaml

import boot
from client import java_uuid

TARGETS = {
    "AdvancedKits": "64e0fb01a0a80052e9806874142fb4c18cadb93a69ab2ba3b5a3039db84a3332",
    "DailyRewardsPlus": "53559a54f7ef197b6efa73a2f320f925866ffaa37ac87cc13e753252e9be6647",
    "EcoSkills": "1f00019d33a3626054f8d74d2cf42a2a3aeeb6d543ccd60695d8ac3205698b9d",
}
HELPERS = {"Vault", "ProtocolLib", "packetevents", "PlaceholderAPI", "Essentials",
           "LuckPerms", "eco", "EcoEnchants"}
KIT = "AdvancedKits/kits.yml"
DAILY = "DailyRewardsPlus/Rewards.yml"


def require(condition, message):
    if not condition:
        raise ValueError(message)


def prepare(inputs, root):
    # Accept generated defaults only. Never take permissions, worlds or player records.
    for path, digest in ((KIT, "f35111c7457fb2bc9cbb499c9b6334723f9d76e511c67e452641b94a25499073"),
                         (DAILY, "11da88e7636cf5b85f7e1fa68194e0a793934477edd917e89bab73a58d67582a")):
        src = inputs/"plugins"/path
        require(boot.digest(src) == digest, "Expected the unedited default "+path)
        text = src.read_text()
        if path == KIT:
            text = text.replace("cooldown: 30", "cooldown: 3600", 1).replace(
                "console-commands: []", "console-commands:\n            - 'minecraft:give FieldTest minecraft:snowball 1'", 1)
        else:
            text = text.replace('Day 1:\n  RewardName: ""\n  RewardCommands:\n    - ""\n  RewardIcon: ""',
                                'Day 1:\n  RewardName: "Lab reward"\n  RewardCommands:\n'
                                '    - "minecraft:give <playerName> minecraft:diamond 1"\n  RewardIcon: "DIAMOND"')
        target = root/"plugins"/path
        target.parent.mkdir()
        target.write_text(text)
    for rel in ("plugins/AdvancedKits/libraries", "plugins/LuckPerms/libs", "libraries"):
        cache = inputs/rel
        for src in cache.rglob("*"):
            require(not src.is_symlink() and inputs in src.resolve().parents, "Unexpected cache link")
            if src.is_file() and src.suffix in (".jar", ".pom"):
                target = root/src.relative_to(inputs)
                target.parent.mkdir(parents=True, exist_ok=True)
                shutil.copyfile(src, target)


def saved(root, name):
    import nbtlib
    uid = str(java_uuid(("OfflinePlayer:"+name).encode()))
    player = root/"world/players/data"/(uid+".dat")
    kits = root/"plugins/AdvancedKits/playerdata"/(uid+".yml")
    for path in (player, kits):
        require(root in path.resolve().parents and path.is_file() and not path.is_symlink(), "Missing guest data")
    items = [(str(i["id"]), int(i["count"])) for i in nbtlib.load(player)["Inventory"]]
    kit = yaml.safe_load(kits.read_text())["kits"]["Snowman"]
    return items, kit["usages"], kit["cooldown"]


def score(data, log, first, second):
    require(data["online"] == [True, True], "Lost a guest")
    for key in ("kit", "kit_again", "daily", "daily_again", "skills"):
        x = 4104.5 if key.startswith("kit") else 12296.5
        require(data[key]["position"] == [x, -60.0, 8.5], "Guest left its destination")
    for command in ("advancedkits:kit Snowman", "daily"):
        require(log.count("issued server command: /"+command) == 2, "Missing command "+command)
    granted = ("[LP] Set daily.claim to true for ridgetest in context global.",
               "[LP] ridgetest already has daily.claim set in context global.")
    require(any(line in log for line in granted) and second[1] == 0,
            "Wrong reward permissions or recipient")
    kit_items, uses, cooldown = first
    result = dict(kit_uses=uses, cooldown_saved=cooldown > 0, skills_menu=data["skills"]["menu"],
                  kit_paid=kit_items == [("minecraft:snowball", 1)],
                  daily_paid=second[0] == [("minecraft:diamond", 1)],
                  daily_clicks=sum(data[key]["clicked"] for key in ("daily", "daily_again")),
                  dispatch_errors=log.count("Command exception: /advancedkits:kit Snowman"),
                  daily_denials=log.count("DailyRewardsPlus schedule owner=unknown"))
    result["passed"] = (uses == 1 and cooldown > 0 and result["kit_paid"] and result["daily_paid"]
                        and result["skills_menu"] and result["daily_clicks"] == 2
                        and not result["dispatch_errors"] and not result["daily_denials"])
    return result


def main(a):
    require(boot.digest(a.mojang) == boot.MC["26.4.1"], "Requires protocol 779")
    a.jars = sorted((a.inputs/"plugins").glob("*.jar"))
    found = [boot.describe(j) for j in a.jars]
    require({r["name"] for r in found} == set(TARGETS) | HELPERS, "Wrong fixture plugins")
    require({r["name"]: r["sha256"] for r in found if r["name"] in TARGETS} == TARGETS,
            "Changed target build")
    require(not a.out.resolve().is_relative_to(a.inputs), "Use a detached output")
    a.players, a.region, a.delay = "rewards", bool(a.profiles), 0
    results = []

    def run(root, phase, jars, delay, players):
        if phase == "first":
            prepare(a.inputs, root)
        record = boot.boot(root, phase, jars, delay, players)
        log = root.parent/(phase+".log")
        if record["exit"] or not record["stopped"]:
            return record
        missing = [k for k, v in record["jar_results"].items() if not v["status"].startswith("started")]
        require(not missing, "Incomplete fixture, check "+", ".join(missing))
        for file in ("ops.json", phase+"-rewards.json"):
            require((root/file).is_file() and not (root/file).is_symlink(), "Missing guest evidence")
        require(json.loads((root/"ops.json").read_text()) == [], "Guest became operator")
        data = json.loads((root/(phase+"-rewards.json")).read_text())
        row = score(data, log.read_text(errors="replace"), saved(root, "FieldTest"), saved(root, "RidgeTest"))
        record["rewards"] = dict(**row, log_sha256=boot.digest(log))
        results.append(row)
        print(phase, row, flush=True)
        return record

    boot.main(a, runner=run)
    return 0 if len(results) == 2 and all(r["passed"] for r in results) else 1


if __name__ == "__main__":
    os.umask(0o077)
    parser = argparse.ArgumentParser(description=__doc__)
    for arg in ("server", "mojang", "eula", "inputs", "out"):
        parser.add_argument(arg, type=lambda s: Path(s).resolve())
    parser.add_argument("--profiles", type=Path, help="Use the region build with reviewed pins")
    raise SystemExit(main(parser.parse_args()))
