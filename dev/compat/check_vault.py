"""Exercise original Vault 1.7.3 providers on Canvas 26.4.1 with two non-operators."""
import argparse
from functools import partial
import json
import os
from pathlib import Path
import re
import shutil
import subprocess

import yaml

import boot

HERE = Path(__file__).resolve().parent
LAB = Path(boot.__file__).resolve().parent
RULES = [
    "admission.default=strict",
    "Vault=owner-and-async:8fd07124d2aa312ef69b82af673ccd0a1ac6d72fbf86aaa5dcb4a2384aafc9f7",
    "Essentials=owner-and-async:b5ae41f3172db314213bc5ebfece3d1a93aeb9cc8a4693175d76c2cd4f3caefe",
]
PINS = {
    "Essentials": "bda4685105977fca2e209820a9f0ad24275bd103390a03236f38e59bfdac58e6",
    "Vault": "a6b5ed97f43a5cf5bbaf00a7c8cd23c5afc9bd003f849875af8b36e6cf77d01d",
    "LuckPerms": "6b6ed766d20ace64c238ef86343c9b1d5474152491436f7c838132aba11f2602",
}


PLAYERS = {"FieldTest": "e3205d8c-0507-3edc-a06c-256bd61ad9ae", "RidgeTest": "46574448-61a3-35ed-8642-d4bc95407bd7"}
PROVIDERS = " | LuckPerms | LuckPerms | EssentialsX Economy"
GRANTS = [
    "fieldtest had prefix 'Meadow' set at a priority of 25 in context global.",
    "ridgetest had prefix 'Cliff' set at a priority of 25 in context global.",
    "Set vaultprobe.bonus to true for fieldtest in context global.",
    "Set vaultprobe.bonus to false for ridgetest in context global.",
]


def accounts(root):
    users = root / "plugins/Essentials/userdata"
    result = {}
    for name, uid in PLAYERS.items():
        data = yaml.safe_load((users / (uid + ".yml")).read_text())
        if data["last-account-name"] != name:
            raise ValueError("Unexpected account")
        result[name] = data["money"]
    return result


def verify_actions(phase, clients, balances, log):
    first = phase == "first"
    grants = re.findall(r"\[LP\] (.*)", log)
    if sorted(grants) != sorted(GRANTS if first else []):
        raise ValueError("Unexpected permissions or changes on restart")
    events = re.findall(r"\[VaultProbe\] (VAULT .*)", log)
    if len(events) != 10 or clients.keys() != PLAYERS.keys() or balances.keys() != PLAYERS.keys():
        raise ValueError("Missing player or unexpected operation count")
    observations = {}
    for name, x, prefix, allowed, deposit, withdrawn, net in (
        ("FieldTest", 4104.5, "Meadow", True, 37, 12, 30),
        ("RidgeTest", 12296.5, "Cliff", False, 62, 23, 39),
    ):
        client = clients[name]
        if (not client["connected"] or client["positions"][-1] != [x, -60, 8.5]
                or log.count(f"{name} has the following entity data: [{x}d, -60.0d, 8.5d]") != 1):
            raise ValueError("Missing position or client")
        start = 0 if first else net
        added, removed, final = start + deposit, start + deposit - withdrawn, start + net
        steps = [("check", start, "read", start), ("deposit", start, "SUCCESS", added),
                 ("withdraw", added, "SUCCESS", removed), ("bonus", removed, "SUCCESS" if allowed else "denied", final),
                 ("check", final, "read", final)]
        expected = [f"VAULT {name} {act} {prefix} {str(allowed).lower()} {a}.0 {state} {b}.0" for act, a, state, b in steps]
        if [msg for msg in events if msg.startswith("VAULT " + name + " ")] != [msg + PROVIDERS for msg in expected]:
            raise ValueError("Wrong Vault provider, permission, prefix or transaction")
        received = [msg[msg.index("VAULT "):].removesuffix(" text")
                    for pid, msg in client["messages"] if pid == 125 and "VAULT " in msg]
        if received != expected or balances[name] != f"{final}.0":
            raise ValueError("Unexpected player reply or persisted balance")
        observations[name] = dict(prefix=prefix, bonus=allowed, before=start, deposit=deposit, withdrawal=withdrawn,
                                  balance=final, replies=len(received))
    return observations


def check(root):
    world = root / "world-copy"
    data = json.loads((root / "result.json").read_text())
    if (data["minecraft"] != "26.4.1" or data["network"] != "isolated" or data["players"] != 2 or data["java"] != 25
            or data["server"] != boot.digest(world / "server.jar")
            or boot.digest(world / "cache/mojang_26.4.1.jar") != boot.MC["26.4.1"]
            or data["profiles"] != RULES or (world / "config/sugarcane-legacy.properties").read_text().splitlines() != RULES
            or json.loads((world / "ops.json").read_text()) != []):
        raise ValueError("Unexpected platform, profiles or operators")
    expected = {**PINS, "VaultProbe": boot.digest(root.parent / "VaultProbe.jar")}
    jars = list(map(boot.describe, (world / "plugins").glob("*.jar")))
    if (len(jars) != len(expected) or sorted(jars, key=lambda p: p["name"]) != sorted(data["plugins"], key=lambda p: p["name"])
            or {j["name"]: j["sha256"] for j in jars} != expected):
        raise ValueError("Incorrect plugin inputs")
    for phase in ("first", "restart"):
        path = root / (phase + ".log")
        log = path.read_text()
        trial = data[phase]
        if (trial != boot.summarize(path, 0, data["plugins"]) or not trial["ready"] or not trial["stopped"]
                or trial["workers"] != 4 or trial["unsafe_diagnostics"]
                or log.count("[LuckPerms] Registered Vault permission & chat hook.") != 1
                or re.findall(r"ERROR\]: (.*)", log) != ["[Essentials] You are running an unsupported server version!"]):
            raise ValueError("Lifecycle, provider or server diagnostics changed")
        for name, row in trial["jar_results"].items():
            warning = name == "Essentials"
            if (row["status"] != ("started-with-errors" if warning else "started")
                    or not row["disabled_at_stop"] or row["plugin_errors"] != int(warning)
                    or any(row[k] for k in ("early_disable", "lifecycle_error", "owner_denied", "event_or_task_error"))):
                raise ValueError(f"Unexpected {phase} state for {name}")
        capture = world / (phase + "-vault.json")
        snapshot = root / (phase + "-balances.json")
        balances = json.loads(snapshot.read_text())
        if phase == "restart" and balances != accounts(world):
            raise ValueError("Final account files changed")
        trial.update(clients=verify_actions(phase, json.loads(capture.read_text()), balances, log),
                     log_sha256=boot.digest(path), packets_sha256=boot.digest(capture), balances_sha256=boot.digest(snapshot))
    return data


def run(root, phase, jars, delay, players, *, cache):
    if phase == "first":
        dest = root / "plugins/LuckPerms/libs"
        dest.mkdir(parents=True)
        for file in sorted(cache.glob("*.jar")):
            if not file.resolve().is_relative_to(cache):
                raise ValueError("Invalid library")
            shutil.copyfile(file, dest / file.name)
    java = ["-Xmx1300M" if s.startswith("-Xmx") else "-XX:ActiveProcessorCount=3" if "ActiveProcessorCount" in s
            else s for s in boot.JAVA]
    cmd = boot.BOX[:-1] + ["--hostname", "localhost", boot.BOX[-1], root, "/lab", "--chdir", "/lab",
                           "--ro-bind", LAB / "stock_players.py", "/test/stock_players.py",
                           "--ro-bind", LAB.parent / "region-tests/client.py", "/test/client.py",
                           "--ro-bind", HERE / "vault_players.py", "/test/players.py",
                           "python3", "-Bu", "/test/players.py", phase] + java
    log = root.parent / (phase + ".log")
    with log.open("xb") as stream:
        result = subprocess.run(cmd, stdout=stream, stderr=subprocess.STDOUT, timeout=200)
    (root.parent / (phase + "-balances.json")).write_text(json.dumps(accounts(root)) + "\n")
    return boot.summarize(log, result.returncode, jars)


def main():
    os.umask(0o077)
    parser = argparse.ArgumentParser(description=__doc__)
    for key in ("server", "mojang", "eula", "libraries", "cache", "out"):
        parser.add_argument(key, type=lambda p: Path(p).resolve())
    parser.add_argument("jars", nargs=3, type=lambda p: Path(p).resolve())
    args = parser.parse_args()
    jars = {boot.describe(p)["name"]: p for p in args.jars}
    if {name: boot.digest(p) for name, p in jars.items()} != PINS or boot.digest(args.mojang) != boot.MC["26.4.1"]:
        parser.error("Use the reviewed Vault, LuckPerms and EssentialsX builds and Minecraft 26.4.1")
    args.out.mkdir(mode=0o700)
    classes = args.out / "classes"
    cp = os.pathsep.join(map(str, [jars["Vault"], *sorted(args.libraries.rglob("*.jar"))]))
    subprocess.run(["javac", "-J-Xmx384M", "-proc:none", "--release", "25", "-cp", cp,
                    "-d", classes, HERE / "VaultProbe.java"], check=True)
    (classes / "plugin.yml").write_text("name: VaultProbe\nversion: '1'\nmain: lab.VaultProbe\napi-version: '26.4'\n"
                                        "folia-supported: true\ndepend: [Vault, Essentials, LuckPerms]\n"
                                        "commands:\n  vaultprobe: {}\n")
    probe = args.out / "VaultProbe.jar"
    subprocess.run(["jar", "--create", "--file", probe, "--date=2026-01-01T00:00:00Z", "-C", classes, "."], check=True)
    args.jars.append(probe)
    args.profiles = args.out / "profiles.properties"
    args.profiles.write_text("\n".join(RULES) + "\n")
    args.out = args.out / "run"
    args.region, args.players, args.delay = True, True, 0
    boot.main(args, runner=partial(run, cache=args.cache))
    evidence = check(args.out)
    (args.out.parent / "evidence.json").write_text(json.dumps(evidence, indent=2) + "\n")
    print("PASS Vault and LuckPerms services. EssentialsX logged an unsupported server version on both boots.")


if __name__ == "__main__":
    main()
