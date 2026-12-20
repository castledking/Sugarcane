"""Exercise Parties, Plan, RocketPlaceholders and the ExcellentCrates editor offline."""
import argparse
from functools import partial
import json
import os
from pathlib import Path
import re
import shutil
import sqlite3
import subprocess
import sys
from zipfile import ZipFile

import boot

HERE = Path(__file__).resolve().parent
PINS = json.loads((HERE / "services.json").read_text())
PLAYERS = {"FieldTest": "e3205d8c-0507-3edc-a06c-256bd61ad9ae", "RidgeTest": "46574448-61a3-35ed-8642-d4bc95407bd7"}
PIN = "Parties=owner-and-async:c03014ba4e289e45891212f33b1385a616ad13611116e9b3ba2eb37445158926"


def seed(root, cache, parties):
    for relative, digest in PINS["files"].items():
        source = (cache / relative).resolve(strict=True)
        if not source.is_relative_to(cache) or not source.is_file() or boot.digest(source) != digest:
            raise ValueError(f"Invalid service input {relative}")
        dest = root / relative
        dest.parent.mkdir(parents=True, exist_ok=True)
        shutil.copyfile(source, dest)
        if boot.digest(dest) != digest:
            raise ValueError(f"Service input changed {relative}")
    with ZipFile(parties) as jar:
        config = jar.read("bukkit/config.yml")
    (root / "plugins/Parties/config.yml").write_bytes(config.replace(b"    check: true", b"    check: false", 1))
    (root / "plugins/Plan/config.yml").write_text(
        "Data_gathering:\n    Geolocations: false\nPlugin:\n    Update_notifications:\n        Check_for_updates: false\n")


def run(root, phase, jars, delay, players, *, cache, parties):
    if phase == "first":
        seed(root, cache, parties)
    cmd = boot.BOX[:-1] + ["--hostname", "localhost", boot.BOX[-1], root, "/lab", "--chdir", "/lab",
                           "--ro-bind", HERE / "stock_players.py", "/test/stock_players.py",
                           "--ro-bind", HERE.parent / "region-tests/client.py", "/test/client.py",
                           "--ro-bind", HERE / "service_players.py", "/test/players.py",
                           "python3", "-Bu", "/test/players.py", phase] + boot.JAVA
    log = root.parent / (phase + ".log")
    with log.open("xb") as stream:
        result = subprocess.run(cmd, stdout=stream, stderr=subprocess.STDOUT, timeout=200)
    report = boot.summarize(log, result.returncode, jars)
    db = sqlite3.connect((root / "plugins/Plan/database.db").as_uri() + "?mode=ro", uri=True)
    try:
        report["sessions"] = db.execute(
            "SELECT u.name,u.uuid,s.session_start,s.session_end FROM plan_sessions s "
            "JOIN plan_users u ON s.user_id=u.id ORDER BY s.session_start").fetchall()
    finally:
        db.close()
    return report


def verify_sessions(rows, previous):
    if len(rows) != len(previous) + 2 or rows[:len(previous)] != previous:
        raise ValueError("Missing, duplicated or rewritten Plan sessions")
    added = rows[-2:]
    if (dict((name, uid) for name, uid, _, _ in added) != PLAYERS
            or any(end <= start for _, _, start, end in added)
            or previous and min(r[2] for r in added) <= max(r[3] for r in previous)):
        raise ValueError("Wrong player, time or restart boundaries")


def verify_actions(phase, clients, replies, log):
    for i, (name, x) in enumerate(zip(PLAYERS, (4104.5, 12296.5))):
        p = clients[name]
        if not p["connected"] or p["position"] != [x, -60, 8.5] or p["windows"] != ([[1, 2]] if not i else []):
            raise ValueError(f"Unexpected client or crate editor state for {name}")
        for message in ("FirstHello", "SecondHello"):
            if sum("[Party]" in line and message in line for line in replies["p " + message][i]) != 1:
                raise ValueError("Party chat missing or duplicated")
    if not all(term in " ".join(replies["party info"][1]) for term in ("Horizon", *PLAYERS)):
        raise ValueError("Party membership missing")
    if phase == "first":
        if ("created the party Horizon" not in " ".join(replies["party create Horizon"][0])
                or any(replies["party create Vetoed"]) or "Vetoed" in str(replies["party info"])
                or "You invited RidgeTest" not in " ".join(replies["party invite RidgeTest"][0])
                or "RidgeTest accepted" not in " ".join(replies["party accept Horizon"][0])):
            raise ValueError("Invalid party invitation, creation or veto")
    for who, text in (("me", "Example text with a permission condition"), ("RidgeTest", "This is an example")):
        result, other = replies["papi parse " + who + " %rp_test%"]
        if len(result) != 1 or text not in result[0] or other:
            raise ValueError("Incorrect RocketPlaceholders permission result")
    events = re.findall(r"\[ServiceProbe\] SERVICE BukkitParties(\w+)Event veto=(\w+) async=(\w+) primary=(\w+) global=(\w+)", log)
    expected = [("PartyPreCreate", "true"), ("PartyPreCreate", "false"),
                ("PlayerPreInvite", "false"), ("PlayerPreJoin", "false")] if phase == "first" else []
    expected += [("PlayerPreChat", "false")] * 2
    if ([(name, veto) for name, veto, active, primary, glob in events if active == "false"
         and primary == glob == "true"] != expected
            or sum(e[2] == "false" for e in events) != len(expected)
            or sum(e[0] == "PartyPostCreate" for e in events) != int(phase == "first")):
        raise ValueError("Unexpected event delivery, veto or owner")


def check(folder, paper=False):
    report = json.loads((folder / "result.json").read_text())
    jars = {p["name"]: p["sha256"] for p in report["plugins"]}
    if (not jars.pop("ServiceProbe", None) or jars != PINS["plugins"] or report["minecraft"] != "26.4.1"
            or report["network"] != "isolated" or report["players"] != 2
            or report["profiles"] != ([] if paper else ["admission.default=strict", PIN])):
        raise ValueError("Unexpected plugin or profile")
    previous = []
    for phase in ("first", "restart"):
        state = report[phase]
        log = (folder / (phase + ".log")).read_text()
        if (not state["ready"] or not state["stopped"] or state["exit"] or state["unsafe_diagnostics"]
                or state["workers"] != (None if paper else 4) or "Could not pass event" in log
                or log.count("[PlaceholderAPI] Failed to download anti malware hash check list") != 1):
            raise ValueError("Unexpected startup, event or shutdown error")
        for name in [*jars, "ServiceProbe"]:
            row = state["jar_results"][name]
            papi = name == "PlaceholderAPI"
            if (row["status"] != ("started-with-errors" if papi else "started") or row["plugin_errors"] != int(papi)
                    or not row["disabled_at_stop"] or row["event_or_task_error"] or row["owner_denied"]):
                raise ValueError("Service error in " + name)
        verify_sessions(state["sessions"], previous)
        previous = state["sessions"]
        sample = json.loads((folder / "world-copy" / (phase + "-services.json")).read_text())
        verify_actions(phase, sample["clients"], sample["replies"], log)
    return len(previous)


if __name__ == "__main__":
    os.umask(0o077)
    parser = argparse.ArgumentParser(description=__doc__)
    for name in ("server", "mojang", "eula", "libraries", "cache", "out"):
        parser.add_argument(name, type=Path)
    parser.add_argument("jars", nargs=6, type=Path)
    parser.add_argument("--paper", action="store_true")
    args = parser.parse_args()
    paths = {boot.describe(path)["name"]: path for path in args.jars}
    if {name: boot.digest(path) for name, path in paths.items()} != PINS["plugins"]:
        parser.error("Supply the six exact builds listed in services.json")
    args.out = args.out.resolve()
    args.out.mkdir(mode=0o700)
    classes = args.out / "classes"
    cp = os.pathsep.join(map(str, [paths["Parties"], *sorted(args.libraries.rglob("*.jar"))]))
    subprocess.run(["javac", "-proc:none", "--release", "25", "-cp", cp, "-d", classes, HERE / "ServiceProbe.java"], check=True)
    (classes / "plugin.yml").write_text("name: ServiceProbe\nversion: '1'\nmain: lab.ServiceProbe\napi-version: '26.4.1'\n"
                                         "folia-supported: true\ndepend: [Parties]\n")
    probe = args.out / "ServiceProbe.jar"
    subprocess.run(["jar", "--create", "--file", probe, "--date=2026-01-01T00:00:00Z", "-C", classes, "."], check=True)
    args.jars.append(probe)
    args.region, args.players, args.delay = not args.paper, True, 0
    args.profiles = None
    if args.region:
        args.profiles = args.out / "profile.properties"
        args.profiles.write_text("admission.default=strict\n" + PIN + "\n")
    args.out = args.out / "run"
    boot.main(args, runner=partial(run, cache=args.cache.resolve(), parties=paths["Parties"]))
    print("PASS services, persisted Plan sessions", check(args.out, args.paper))
