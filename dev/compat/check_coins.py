"""Check isolated CoinsEngine confirmations, outstanding balances and both offline SQLite snapshots."""
import argparse
from functools import partial
import json
import os
import shutil
import re
import subprocess
from pathlib import Path

import boot
import check_services

HERE = Path(__file__).resolve().parent
RULES = ["admission.default=strict", "CoinsEngine=reviewed"]
PINS = {
    "nightcore": "52fda51031bdea510ca84550c8c0d73ee6a084ebed237014623a3ca71ee53fc3",
    "Vault": "4e9fcae67e4fc8253d8025fe82a31ae847b27fff680dcbb29c5af1f7ec9410d3",
    "CoinsEngine": "cbb18ee42388acd2b1eac58eacba44db6de6b2f8939981e7e6eb106314db31a2"
}


def run(root, phase, jars, delay, players, *, cache, assets):
    if phase == "first":
        for name, digest in check_services.PINS["files"].items():
            if not name.startswith(("libraries/", "plugins/nightcore/")):
                continue
            source = cache / name if name.startswith("libraries/") else assets
            dest = root / name
            dest.parent.mkdir(parents=True, exist_ok=True)
            shutil.copyfile(source, dest)
            if boot.digest(dest) != digest:
                raise ValueError("Unexpected dependency " + name)
    cmd = boot.BOX[:-1] + ["--hostname", "localhost", boot.BOX[-1], root, "/lab", "--chdir", "/lab",
                           "--ro-bind", HERE / "stock_players.py", "/test/stock_players.py",
                           "--ro-bind", HERE.parent / "region-tests/client.py", "/test/client.py",
                           "--ro-bind", HERE / "coin_players.py", "/test/players.py",
                           "python3", "-Bu", "/test/players.py", phase, boot.JAVA[0], "-Dsugarcane.coinProbe=true"] + boot.JAVA[1:]
    log = root.parent / (phase + ".log")
    with log.open("xb") as stream:
        result = subprocess.run(cmd, stdout=stream, stderr=subprocess.STDOUT, timeout=205)
    return boot.summarize(log, result.returncode, jars)



def messages(step, name):
    result = []
    for frame in step[name]["chat"]:
        data = bytes.fromhex(frame)
        pieces = []
        for match in re.finditer(b"\x08\x00\x04text", data):
            pos = match.end()
            length = int.from_bytes(data[pos:pos+2], "big")
            pieces.append(data[pos+2:pos+2+length].decode())
        result.append("".join(pieces))
    return result


def load(root, phase):
    world = root / "world-copy"
    probe = json.loads((world / (phase + "-coins.json")).read_text())
    db = json.loads((world / (phase + "-balances.json")).read_text())
    return probe, db


def check(root):
    root = Path(root)
    result = json.loads((root / "result.json").read_text())
    plugins = {p["name"]: p["sha256"] for p in result["plugins"]}
    if (result["minecraft"] != "26.4.1" or result["network"] != "isolated" or result["players"] != 2
            or result["profiles"] != RULES or len(result["plugins"]) != len(PINS) + 1
            or not plugins.pop("CoinPermissions", None) or plugins != PINS):
        raise ValueError("Unexpected plugin, environment or profile")
    names = ("FieldTest", "RidgeTest")
    world = root / "world-copy"
    if json.loads((world / "ops.json").read_text()) != []:
        raise ValueError("Unexpected operator")
    balances = {}
    for phase in ("first", "restart"):
        summary = result[phase]
        if not summary["ready"] or not summary["stopped"] or summary["exit"] != 0 or summary["unsafe_diagnostics"]:
            raise ValueError(f"{phase}: boot or ownership failure")
        log = (root / (phase + ".log")).read_text()
        if any(log.count("[CoinPermissions] Granted balance and send to " + name) != 1 for name in names):
            raise ValueError("Expected both non-operator permission grants")
        if (summary["workers"] != 4 or any(msg in log for msg in (" ERROR]:", "generated an exception", "Could not pass event"))
                or any(row["status"] != "started" or not row["disabled_at_stop"] or row["event_or_task_error"]
                       or row["owner_denied"] for row in (summary["jar_results"][name] for name in [*PINS, "CoinPermissions"]))):
            raise ValueError(f"{phase}: plugin lifecycle failure")
        probe, db = load(root, phase)
        if not all(p["connected"] for p in probe["clients"]) or {
            p["name"]: p["position"][0] for p in probe["clients"]
        } != dict(zip(names, (4104.5, 12296.5))):
            raise ValueError(f"{phase}: expected two connected players 8192 blocks apart")
        steps = probe["steps"]
        expected = {"funded": (75, 0), "after-rejection": (75, 0), "paid": (56, 19)} if phase == "first" else {
            "persisted": (56, 19), "returned": (63, 12)
        }
        for key, pair in expected.items():
            for name, amount in zip(names, pair):
                actual = messages(steps[f"{key}-{name}"], name)
                if actual != [f"Coins » Balance: {amount}⛂."]:
                    raise ValueError(f"{key} {name}: unexpected balance message {actual}")
            balances[key] = pair
        final = expected["paid" if phase == "first" else "returned"]
        if db != [[name, coins, 0] for name, coins in zip(names, final)]:
            raise ValueError(f"{phase}: wrong SQLite balances {db}")
        if phase == "first":
            if [messages(steps["overdraft"], n) for n in names] != [["Coins » You don't have enough Coins!"], []]:
                raise ValueError("Missing or unexpected insufficient funds response")
            key, payer, recipient, amount = "transfer", *names, 19
        else:
            key, payer, recipient, amount = "reverse", *reversed(names), 7
        if (messages(steps[key], payer) != [f"Coins » You sent {amount}⛂ to {recipient}!"]
                or messages(steps[key], recipient) != [f"Coins » You received {amount}⛂ from {payer}."]):
            raise ValueError(f"{key}: expected one confirmation for each player")
    return balances


if __name__ == "__main__":
    os.umask(0o077)
    parser = argparse.ArgumentParser(description=__doc__)
    for name in ("server", "mojang", "eula", "cache", "assets", "out"):
        parser.add_argument(name, type=Path)
    parser.add_argument("jars", nargs=len(PINS), type=Path)
    args = parser.parse_args()
    if {boot.describe(p)["name"]: boot.digest(p) for p in args.jars} != PINS:
        parser.error("Use the three pinned JARs")
    args.out.mkdir(mode=0o700)
    classes = args.out / "classes"
    cp = os.pathsep.join(map(str, sorted((args.cache / "libraries").rglob("*.jar"))))
    subprocess.run(["javac", "-proc:none", "--release", "25", "-cp", cp, "-d", classes,
                    HERE / "CoinPermissions.java"], check=True)
    (classes / "plugin.yml").write_text("name: CoinPermissions\nversion: '1'\nmain: lab.CoinPermissions\n"
                                        "api-version: '26.4.1'\nfolia-supported: true\n")
    probe = args.out / "CoinPermissions.jar"
    subprocess.run(["jar", "--create", "--file", probe, "--date=2026-01-01T00:00:00Z", "-C", classes, "."], check=True)
    args.jars.append(probe)
    args.profiles = args.out / "profiles.properties"
    args.profiles.write_text("\n".join(RULES) + "\n")
    args.out = args.out / "run"
    args.region, args.players, args.delay = True, True, 0
    boot.main(args, runner=partial(run, cache=args.cache, assets=args.assets))
    print("PASS", check(args.out))
