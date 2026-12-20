"""Check the stock PrimeSeller-Fork 2.1.2 sell-inventory action through Vault on 26.4.1."""
import argparse
from functools import partial
import io
import json
import os
from pathlib import Path
import re
import shutil
import subprocess
from zipfile import ZipFile

import yaml
import boot
import check_coins
import check_services

HERE = Path(__file__).resolve().parent
TOOLS = Path(boot.__file__).resolve().parent
PINS = {**check_coins.PINS, "PrimeSeller-Fork": "ea4f790bff4ea142cdb7066924cb5496a4faf778e06a6fcd90a398085d09db88"}
RULES = ["admission.default=strict", "PrimeSeller-Fork=owner-and-async:e90b54f3b50336e48f687865e378ed22336eb6dd57a5bdd233e70c267d7bc8ff",
         "CoinsEngine=reviewed",
         "bridge.nightcore-format=edc8e5ad677f6208412859b5099ea4a0995b73ed9221743f954cc2ea266ee592"]


def settings(auto):
    ids = ("e3205d8c-0507-3edc-a06c-256bd61ad9ae", "46574448-61a3-35ed-8642-d4bc95407bd7")
    return {uid: {"enabled": auto, "materials": [item] if auto else []}
            for uid, item in zip(ids, ("EMERALD", "GOLD_INGOT"))}


def seed(root, cache, assets, game, prime, auto):
    for name, digest in check_services.PINS["files"].items():
        if not name.startswith(("libraries/", "plugins/nightcore/")):
            continue
        source = cache / name if name.startswith("libraries/") else assets
        dest = root / name
        dest.parent.mkdir(parents=True, exist_ok=True)
        shutil.copyfile(source, dest)
        if boot.digest(dest) != digest:
            raise ValueError("Unexpected dependency " + name)
    with ZipFile(game) as bundle:
        name, = [n for n in bundle.namelist() if n.startswith("META-INF/versions/") and n.endswith(".jar")]
        with ZipFile(io.BytesIO(bundle.read(name))) as archive:
            strings = json.loads(archive.read("assets/minecraft/lang/en_us.json"))
    material = {k.split(".")[-1]: v for k, v in strings.items()
                if k.startswith(("item.minecraft.", "block.minecraft.")) and k.count(".") == 2}
    folder = root / "plugins/PrimeSeller-Fork"
    (folder / "translations").mkdir(parents=True)
    translation = folder / "translations/en_us.yml"
    translation.write_text(yaml.safe_dump(dict(material=material)))
    if boot.digest(translation) != "714a112610fedc73e41c30fc199902f5c25884b8e898f4e5012389a22bc3d67e":
        raise ValueError("Different material translations")
    with ZipFile(prime) as jar:
        data = yaml.safe_load(jar.read("items.yml"))
        config = yaml.safe_load(jar.read("config.yml"))
    config["understating-price"]["enable"] = False
    config["autosell"]["check-interval"] = 20
    (folder / "config.yml").write_text(yaml.safe_dump(config, sort_keys=False))
    data["unlimited"]["items"] = {"DIAMOND": {"min-price": 10.0, "max-price": 10.0}}
    if auto:
        for item in ("EMERALD", "GOLD_INGOT"):
            data["unlimited"]["items"][item] = {"min-price": 4.0, "max-price": 4.0}
        (folder / "autosell-data.yml").write_text(yaml.safe_dump({"players": settings(True)}))
        (root / "test-autosell").touch()
    data["limited"]["enable"] = False
    (folder / "items.yml").write_text(yaml.safe_dump(data, sort_keys=False))


def run(root, phase, jars, delay, players, *, cache, assets, game, prime, auto):
    if phase == "first":
        seed(root, cache, assets, game, prime, auto)
    cmd = boot.BOX[:-1] + ["--hostname", "localhost", boot.BOX[-1], root, "/lab", "--chdir", "/lab",
                           "--ro-bind", TOOLS / "stock_players.py", "/test/stock_players.py",
                           "--ro-bind", TOOLS.parent / "region-tests/client.py", "/test/client.py",
                           "--ro-bind", HERE / "prime_players.py", "/test/players.py",
                           "python3", "-Bu", "/test/players.py", phase] + boot.JAVA
    log = root.parent / (phase + ".log")
    with log.open("xb") as stream:
        result = subprocess.run(cmd, stdout=stream, stderr=subprocess.STDOUT, timeout=185)
    return boot.summarize(log, result.returncode, jars)


def fields(frame):
    data = bytes.fromhex(frame)
    texts = []
    for found in re.finditer(b"\x08\x00\x04text", data):
        start = found.end()
        size = int.from_bytes(data[start:start+2], "big")
        # Java's modified UTF-8 encodes NUL as C0 80. Keep the original field for diagnostics.
        text = data[start+2:start+2+size].replace(b"\xc0\x80", b"\0").decode()
        texts.append(text)
    return texts


def check(folder, auto=False):
    folder = Path(folder)
    world = folder / "world-copy"
    report = json.loads((folder / "result.json").read_text())
    plugins = {p["name"]: p["sha256"] for p in report["plugins"]}
    if (report["minecraft"] != "26.4.1" or report["network"] != "isolated" or report["players"] != 2
            or report["profiles"] != RULES or plugins != PINS or json.loads((world / "ops.json").read_text()) != []):
        raise ValueError("Wrong plugin builds, profiles or test environment")
    if (world / "test-autosell").exists() != auto:
        raise ValueError("Unexpected auto-sale fixture")
    saved = yaml.safe_load((world / "plugins/PrimeSeller-Fork/autosell-data.yml").read_text())
    if saved.get("players") != settings(auto):
        raise ValueError("Settings lost or crossed accounts after simultaneous disconnects")
    errors = []
    for phase in ("first", "restart"):
        pre = phase == "first"
        result = report[phase]
        log = (folder / (phase + ".log")).read_text()
        if (not result["ready"] or not result["stopped"] or result["exit"] or result["unsafe_diagnostics"]
                or result["workers"] != 4 or any(s in log for s in (" ERROR]:", "Could not pass event",
                                                                 "generated an exception", "denied ("))
                or log.count("Isolated nightcore 2.15.1 decimal formatter") != 1
                or log.count("[PrimeSeller-Fork] Vault economy provider: Money") != 1):
            raise ValueError("Server or provider failure in " + phase)
        for name in PINS:
            row = result["jar_results"][name]
            if (row["status"] != "started" or not row["disabled_at_stop"]
                    or row["event_or_task_error"] or row["owner_denied"]):
                raise ValueError("Lifecycle failed for " + name)
        inputs = [3, 7] if pre else [2, 1]
        expected = [30, 70] if pre else [50, 80]
        if auto:
            expected = [34, 82] if pre else [58, 104]
        after = [0, 2, 0, 4]
        # Each pair of count-only vanilla clear commands samples diamonds then unsellable sticks.
        observations = re.findall(r"System chat: (?:Found (\d+) matching item\(s\)|No items were found) on player (FieldTest|RidgeTest)\b", log)
        before = [inputs[0], 2, inputs[1], 4]
        counts = (before if pre else after + before) + after * 2
        if auto:
            counts += [0, 0]
        if (observations != [(str(n) if n else "", name) for n, name in
                            zip(counts, ["FieldTest", "FieldTest", "RidgeTest", "RidgeTest"] * (len(counts)//4)
                                + (["FieldTest", "RidgeTest"] if auto else []))]):
            raise ValueError("Unexpected inventory observations during " + phase)
        probe = json.loads((world / (phase + "-prime.json")).read_text())
        rows = json.loads((world / (phase + "-balances.json")).read_text())
        if len(probe["players"]) != 2 or len(rows) != 2 or len(probe["snapshots"]) != 2:
            raise ValueError("Missing accounts, clients or clicks in " + phase)
        for i, name in enumerate(("FieldTest", "RidgeTest")):
            x = (4104.5, -4087.5)[i if pre else 1-i]
            if probe["players"][i] != dict(name=name, connected=True, position=[x, -60, 8.5], windows=[[1, 5], [2, 5]]):
                raise ValueError("Disconnected or wrong window for " + name)
            # PrimeSeller samples between min and max + 1e-9 even with equal configuration bounds.
            if rows[i][:2] != [name, 0] or not expected[i] <= rows[i][2] <= expected[i] + 2e-8:
                raise ValueError("Wrong CoinsEngine balances in " + phase + ": " + str(rows))
            for step, sample in enumerate(probe["snapshots"]):
                if sample["menus"][i][:3] != [name, step+1, 90]:
                    raise ValueError("Wrong seller window for " + name)
                replies = [fields(data) for data in sample["replies"][i]]
                amount = 0 if step else inputs[i]
                if (len(replies) != 1 or replies[0].count(f"x{amount} ") != 1
                        or replies[0].count(f"${amount * 10}!") != 1
                        or replies[0].count("You have successfully sold ") != 1):
                    errors.append(f"{phase} {name} expected x{amount} for ${amount * 10}, got {replies!r}")
    if errors:
        raise ValueError("Incorrect sale receipt despite correct inventory and ledger: " + "; ".join(errors))


def main():
    os.umask(0o077)
    parser = argparse.ArgumentParser(description=__doc__)
    for name in ("server", "mojang", "eula", "cache", "assets", "out"):
        parser.add_argument(name, type=Path)
    parser.add_argument("jars", nargs=4, type=Path)
    parser.add_argument("--auto", action="store_true", help="Also verify a second material sold only by timer")
    args = parser.parse_args()
    paths = {boot.describe(p)["name"]: p for p in args.jars}
    if {name: boot.digest(p) for name, p in paths.items()} != PINS:
        parser.error("Use the four exact plugin builds")
    args.out.mkdir(mode=0o700)
    args.profiles = args.out / "profiles.properties"
    args.profiles.write_text("\n".join(RULES) + "\n")
    args.out = args.out / "run"
    args.region, args.players, args.delay = True, True, 0
    runner = partial(run, cache=args.cache, assets=args.assets, game=args.mojang, prime=paths["PrimeSeller-Fork"], auto=args.auto)
    boot.main(args, runner=runner)
    check(args.out, args.auto)
    print("PASS PrimeSeller-Fork manual sale, empty retry, persistence", "and automatic sale" if args.auto else "")


if __name__ == "__main__":
    main()
