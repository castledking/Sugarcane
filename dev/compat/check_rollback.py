"""Check a cross-region InventoryRollbackPlus 1.8.6 backup and restore on 26.4.1."""
import argparse
from functools import partial
import gzip
import json
import os
from pathlib import Path
import re
import subprocess
import sys

import boot

HERE = Path(__file__).resolve().parent
IRP = "3b31bb96ec8721920949b0f3dd438406bbb4df3b481031be9ff63c529c1d0f71"


def run(root, phase, jars, delay, players, *, disconnect=False, ender=False):
    cmd = boot.BOX + [root, "/lab", "--chdir", "/lab",
                      "--ro-bind", HERE / "stock_players.py", "/test/stock_players.py",
                      "--ro-bind", HERE.parent / "region-tests/client.py", "/test/client.py",
                      "--ro-bind", HERE / "trade_players.py", "/test/trade_players.py",
                      "--ro-bind", HERE / "rollback_players.py", "/test/players.py",
                      "python3", "-Bu", "/test/players.py", phase] + (["--disconnect"] if disconnect else []) + (["--ender"] if ender else []) + boot.JAVA
    log = root.parent / (phase + ".log")
    with log.open("xb") as stream:
        result = subprocess.run(cmd, stdout=stream, stderr=subprocess.STDOUT, timeout=175)
    return boot.summarize(log, result.returncode, jars)


def inventory(text, offline=False):
    # Each probe issues clear with count zero, first diamonds then helmets, in player order.
    rows = re.findall(r"System chat: (?:Found (\d+) matching item\(s\)|No items were found) on player (FieldTest|RidgeTest)\b", text)
    expected = ["FieldTest"] * 2 + ([] if offline else ["RidgeTest"] * 2)
    if [name for _, name in rows] != expected:
        raise ValueError(f"Incomplete or ambiguous inventory observations: {rows}")
    return [int(amount or 0) for amount, _ in rows]


def saved_slots(data, main, ender):
    # Exact 26.4.1 NBT for these synthetic players only. Require a single stack
    # in slot zero, with the other inventory empty, or both empty on refusal.
    stack = (b"\x0a\0\0\0\1\1\0\4Slot\0\x08\0\2id\0\x11minecraft:diamond"
             b"\3\0\5count\0\0\0\7\0")
    empty = bytes(5)
    for name, expected in ((b"\t\0\tInventory", main), (b"\t\0\nEnderItems", ender)):
        if data.count(name + (stack if expected else empty)) != 1:
            raise ValueError(f"Unexpected saved slots for {name!r}")
    helmet = b"\x0a\0\4head\x08\0\2id\0\x15minecraft:iron_helmet\3\0\5count\0\0\0\1\0"
    if data.count(helmet) != int(main) or data.count(b"minecraft:iron_helmet") != int(main):
        raise ValueError("Wrong helmet slot or quantity")


def feedback(messages, disconnect, ender):
    staff, target = [[text for _, text in rows if "InventoryRollbackPlus" in text] for rows in messages]
    kind = "ender chest" if ender else "inventory"
    if disconnect:
        refusal = f"can't restore RidgeTest's {kind} while they are offline."
        if len(staff) != 1 or refusal not in staff[0] or target or "has been restored" in staff[0]:
            raise ValueError("Expected only the offline refusal")
    else:
        label = kind if ender else "main inventory"
        if (len(staff) != 1 or f"RidgeTest's {label} has been restored." not in staff[0]
                or len(target) != 1 or f"Your {kind} has been restored by FieldTest from backup." not in target[0]):
            raise ValueError("Missing or duplicate restore confirmation")


def check(folder, paper=False, disconnect=False, ender=False):
    result = json.loads((folder / "result.json").read_text())
    if (result["minecraft"] != "26.4.1" or result["network"] != "isolated" or result["players"] != 2
            or [p["sha256"] for p in result["plugins"]] != [IRP]):
        raise ValueError("Unexpected lab or archive")
    root = folder / "world-copy"
    positions = [[4104.5, -60, 8.5], [12296.5, -60, 8.5]]
    for phase in ("first", "restart"):
        run = result[phase]
        plugin = run["jar_results"]["InventoryRollbackPlus"]
        if (run["exit"] or not run["ready"] or not run["stopped"] or run["unsafe_diagnostics"]
                or run["workers"] != (None if paper else 4) or plugin["status"] != "started"
                or not plugin["disabled_at_stop"] or plugin["plugin_errors"] or plugin["event_or_task_error"]
                or plugin["owner_denied"] or plugin["early_disable"] or plugin["lifecycle_error"]):
            raise ValueError(f"Unclean {phase} lifecycle")
        clients = json.loads((root / (phase + "-rollback.json")).read_text())
        offline = disconnect and phase == "restart"
        if clients["positions"] != positions or clients["connected"] != [True, not offline]:
            raise ValueError(f"Unexpected {phase} clients")
        log = (folder / (phase + ".log")).read_text()
        command = "forcebackup player RidgeTest" if phase == "first" else "restore RidgeTest"
        before, after = log.split("FieldTest issued server command: /irp " + command)
        counts = inventory(after, offline)
        if phase == "first":
            if (counts != [0] * 4 or clients["windows"] != [[], [[1, 2], [2, 2]] if ender else []]
                    or f"Removed {7 if ender else 8} item(s) from player RidgeTest" not in after
                    or sum("RidgeTest's inventory has been force saved." in m for _, m in clients["messages"][0]) != 1):
                raise ValueError("Backup or subsequent clear failed")
        else:
            clicks = [[1, 45, 6], [2, 81, 0]] + ([[3, 90, 50], [4, 72, 31]] if ender else [[3, 90, 48]])
            windows = [[1, 0], [2, 4], [3, 5]] + ([[4, 3]] if ender else [])
            if (before.count("No items were found on player RidgeTest") != 2
                    or clients["clicks"] != clicks or clients["windows"] != [windows, []]
                    or counts != ([0, 0] if offline else [0, 0, 0, 0] if ender else [0, 0, 7, 1])):
                raise ValueError("Incorrect preview, restore or item counts")
            feedback(clients["messages"], offline, ender)
    for player, uuid in (("staff", "e3205d8c-0507-3edc-a06c-256bd61ad9ae"),
                         ("target", "46574448-61a3-35ed-8642-d4bc95407bd7")):
        path = root / "world/players/data" / (uuid + ".dat")
        for save in (path, path.with_suffix(".dat_old")):
            restored = save == path and player == "target" and not disconnect
            saved_slots(gzip.decompress(save.read_bytes()), restored and not ender, restored and ender)
    return dict(positions=positions, clicks=clicks, outcome="refused offline" if disconnect else "restored",
                main_counts=counts, target_head="iron_helmet" if not disconnect and not ender else None,
                target_ender_diamonds=7 if not disconnect and ender else 0)


if __name__ == "__main__":
    os.umask(0o077)
    parser = argparse.ArgumentParser(description=__doc__)
    for arg in ("server", "mojang", "eula", "out", "irp"):
        parser.add_argument(arg, type=Path)
    parser.add_argument("--paper", action="store_true")
    parser.add_argument("--disconnect", action="store_true")
    parser.add_argument("--ender", action="store_true")
    args = parser.parse_args()
    if boot.digest(args.irp) != IRP:
        parser.error("Expected original InventoryRollbackPlus 1.8.6 JAR")
    args.out = args.out.resolve()
    args.region, args.players, args.delay, args.jars = not args.paper, True, 0, [args.irp]
    args.profiles = None
    if args.region:
        sys.path.insert(0, str(HERE.parent / "legacy"))
        from fingerprint import fingerprint
        args.profiles = args.out.with_suffix(".properties")
        with args.profiles.open("x") as profile:
            profile.write("admission.default=strict\nInventoryRollbackPlus=owner-and-async:" + fingerprint(args.irp) + "\n")
    boot.main(args, runner=partial(run, disconnect=args.disconnect, ender=args.ender))
    print("PASS", check(args.out, args.paper, args.disconnect, args.ender))
