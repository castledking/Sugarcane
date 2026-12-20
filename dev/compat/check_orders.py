"""Verify the stock DonutOrders 1.0.3 board and personal menu in separate regions."""
import argparse
from contextlib import closing
import json
import os
from pathlib import Path
import sqlite3
import subprocess
import sys

import boot

HERE = Path(__file__).resolve().parent
PINS = {"DonutOrders": "3b793cc5898b27cace9d20e1cc0b0ff47ac45087746e3bbd7456c3204c849ab6",
        "Vault": "a6b5ed97f43a5cf5bbaf00a7c8cd23c5afc9bd003f849875af8b36e6cf77d01d",
        "Essentials": "bda4685105977fca2e209820a9f0ad24275bd103390a03236f38e59bfdac58e6"}


def run(root, phase, jars, delay, players):
    cmd = boot.BOX + [root, "/lab", "--chdir", "/lab",
                      "--ro-bind", HERE / "stock_players.py", "/test/stock_players.py",
                      "--ro-bind", HERE.parent / "region-tests/client.py", "/test/client.py",
                      "--ro-bind", HERE / "trade_players.py", "/test/trade_players.py",
                      "--ro-bind", HERE / "orders_players.py", "/test/players.py",
                      "python3", "-Bu", "/test/players.py", phase] + boot.JAVA
    log = root.parent / (phase + ".log")
    with log.open("xb") as stream:
        result = subprocess.run(cmd, stdout=stream, stderr=subprocess.STDOUT, timeout=175)
    return boot.summarize(log, result.returncode, jars)


def verify_pages(clients):
    default = ["Money per item", "All items"]
    sort = [["Recently listed", "All items"], ["Most delivered", "All items"]]
    filters = [["Money per item", "Blocks"], ["Money per item", "Tools"]]
    pages = ["board", "board", "board", "mine", "board", "mine"]
    for name, x, changes in (("FieldTest", 4104.5, sort), ("RidgeTest", 12296.5, filters)):
        client = clients[name]
        if (not client["connected"] or client["position"] != [x, -60, 8.5] or client["slots"] != 90
                or client["pages"] != pages or client["windows"] != [[i, 5] for i in range(1, 7)]
                or client["choices"] != [default, *changes, [], changes[-1], []]):
            raise ValueError(f"Unexpected DonutOrders navigation for {name}: {client}")


def check(folder, paper=False):
    result = json.loads((folder / "result.json").read_text())
    if ({p["name"]: p["sha256"] for p in result["plugins"]} != PINS or result["minecraft"] != "26.4.1"
            or result["network"] != "isolated" or result["players"] != 2):
        raise ValueError("Unexpected inputs")
    root = folder / "world-copy"
    observations = {}
    for phase in ("first", "restart"):
        run = result[phase]
        log = (folder / (phase + ".log")).read_text()
        if (run["exit"] or not run["ready"] or not run["stopped"] or run["unsafe_diagnostics"]
                or run["workers"] != (None if paper else 4)
                or "[DonutOrders] Hooked Vault economy provider: EssentialsX Economy" not in log
                or "[DonutOrders] Database ready (SQLite)." not in log):
            raise ValueError(f"Bad {phase} lifecycle or hooks")
        for name in PINS:
            plugin = run["jar_results"][name]
            # The exact Essentials build reports an unsupported version on both
            # servers. Preserve that error in result.json and reject any other.
            warning = name == "Essentials"
            if (plugin["status"] != ("started-with-errors" if warning else "started")
                    or not plugin["disabled_at_stop"] or plugin["early_disable"] or plugin["lifecycle_error"]
                    or plugin["owner_denied"] or plugin["event_or_task_error"] or plugin["plugin_errors"] != int(warning)
                    or (warning and log.count("[Essentials] You are running an unsupported server version!") != 1)):
                raise ValueError(f"Unexpected {phase} {name} diagnostics")
        observations[phase] = json.loads((root / (phase + "-orders.json")).read_text())
        verify_pages(observations[phase])
    path = root / "plugins/DonutOrders/orders.db"
    with closing(sqlite3.connect(path.as_uri() + "?mode=ro", uri=True)) as db:
        if db.execute("PRAGMA integrity_check").fetchall() != [("ok",)]:
            raise ValueError("Order database integrity check failed")
        for table in ("donut_orders", "donut_order_payouts", "donut_order_mailbox"):
            if db.execute(f"SELECT count(*) FROM {table}").fetchone() != (0,):
                raise ValueError(f"Unexpected rows in {table}")
    return observations


if __name__ == "__main__":
    os.umask(0o077)
    parser = argparse.ArgumentParser(description=__doc__)
    for arg in ("server", "mojang", "eula", "out"):
        parser.add_argument(arg, type=Path)
    parser.add_argument("jars", nargs=3, type=Path)
    parser.add_argument("--paper", action="store_true")
    args = parser.parse_args()
    names = {boot.describe(path)["name"]: path for path in args.jars}
    if {name: boot.digest(path) for name, path in names.items()} != PINS:
        parser.error("Expected the reviewed DonutOrders, Vault and Essentials builds")
    args.out = args.out.resolve()
    args.region, args.players, args.delay = not args.paper, True, 0
    args.profiles = None
    if args.region:
        sys.path.insert(0, str(HERE.parent / "legacy"))
        from fingerprint import fingerprint
        args.profiles = args.out.with_suffix(".properties")
        with args.profiles.open("x") as profile:
            profile.write("admission.default=strict\n")
            for name, path in names.items():
                profile.write(name + "=owner-and-async:" + fingerprint(path) + "\n")
    boot.main(args, runner=run)
    check(args.out, args.paper)
    print("PASS DonutOrders menu navigation. Essentials reported an unsupported server version.")
