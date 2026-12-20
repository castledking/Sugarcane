"""Two-player DeluxeMenus regression on isolated Minecraft 26.4.1 servers."""
import argparse
import base64
import gzip
import json
import os
from pathlib import Path
import re
import subprocess
import sys

import yaml

import boot

HERE = Path(__file__).resolve().parent
PINS = {"DeluxeMenus": "ec10a1317152aa57d76eec8cb3e1e7dc7f52e45c7a5d742c0baa1e394496ec20",
        "PlaceholderAPI": "fde03259f5af6938f3c33eeb4d814000a1adabf1d2304ce14970be81f609a437"}


def configure(root):
    menus = root / "plugins/DeluxeMenus/gui_menus"
    menus.mkdir(parents=True)
    config = {"check_updates": False, "gui_menus": {}}
    for name in ("North", "South", "Locked"):
        key = "lab" + name.lower()
        north = name == "North"
        config["gui_menus"][key] = {"file": key + ".yml"}
        item = {"slot": 4, "material": "EMERALD" if north else "DIAMOND",
                "display_name": ("Gate" if north else "Return") + " %lab_viewer% Cycle%lab_cycle%",
                "nbt_string": "LabViewer:%lab_viewer%", "nbt_int": "LabNumber:417",
                "nbt_short": "LabShort:1234", "nbt_byte": "LabByte:37",
                "nbt_strings": ["LabFirst:green", "LabSecond:blue"], "nbt_ints": ["LabExtra:71"],
                "update": True, "left_click_commands": ["[message] Hit" + name + " %lab_viewer%",
                                                        "[openguimenu] labsouth" if north else "[close]"]}
        refresh = {"slot": 6, "material": "CLOCK", "left_click_commands": ["[message] Renew" + name, "[refresh]"]}
        menu = {"open_command": key, "menu_title": name + " %lab_viewer%", "size": 54,
                "update_interval": 1, "items": {"button": item, "refresh": refresh}}
        if name == "Locked":
            menu["open_requirement"] = {"requirements": {"permission": {"type": "has permission",
                "permission": "lab.never", "deny_commands": ["[message] GateDenied"]}}}
        (menus / (key + ".yml")).write_text(yaml.safe_dump(menu))
    (menus.parent / "config.yml").write_text(yaml.safe_dump(config))


def run(root, phase, jars, delay, players):
    if phase == "first":
        configure(root)
    cmd = boot.BOX + [root, "/lab", "--chdir", "/lab",
                      "--ro-bind", HERE / "stock_players.py", "/test/stock_players.py",
                      "--ro-bind", HERE.parent / "region-tests/client.py", "/test/client.py",
                      "--ro-bind", HERE / "trade_players.py", "/test/trade_players.py",
                      "--ro-bind", HERE / "deluxe_players.py", "/test/players.py",
                      "python3", "-Bu", "/test/players.py", phase, boot.JAVA[0], "-Dlab.deluxe=true", *boot.JAVA[1:]]
    log = root.parent / (phase + ".log")
    with log.open("xb") as stream:
        result = subprocess.run(cmd, stdout=stream, stderr=subprocess.STDOUT, timeout=175)
    return boot.summarize(log, result.returncode, jars)


def verify_client(client, name):
    field = name == "FieldTest"
    labels = [["Gate", name], ["Return", name]]
    if (not client["connected"] or client["position"] != [4104.5 if field else 12296.5, -60, 8.5]
            or client["denied"] != 0 or client["windows"] != [[1, 5], [2, 5]]
            or client["pages"] != [["North", name], ["South", name]]
            or client["labels"] != labels or client["current"] != 0
            or [i for i in client["closed"] if i] != [2] or client["reopened"] != 3):
        raise ValueError("Unexpected window state for " + name)
    actions = ["HitNorth " + name, "HitSouth " + name]
    actions.insert(0 if field else 1, "RenewNorth" if field else "RenewSouth")
    received = [message for message in client["messages"] if re.search(r"GateDenied|HitNorth|HitSouth|Renew", message)]
    if received != ["extra " + label + " text" for label in ["GateDenied", *actions]]:
        raise ValueError("Incorrect click feedback for " + name)


def verify_items(log, name, paper):
    # Independent Bukkit stack serialization. Match typed NBT fields with
    # their exact lengths and values, not just the strings in the lore.
    fields = [b"\x08\x00\x09LabViewer\x00\x09" + name.encode(), b"\x03\x00\x09LabNumber\x00\x00\x01\xa1",
              b"\x02\x00\x08LabShort\x04\xd2", b"\x01\x00\x07LabByte\x25",
              b"\x08\x00\x08LabFirst\x00\x05green", b"\x08\x00\x09LabSecond\x00\x04blue",
              b"\x03\x00\x08LabExtra\x00\x00\x00\x47"]
    records = []
    cycles = []
    for stage, material, payload in re.findall(r"\[DeluxeProbe\] (OPEN|VISIBLE) " + name + r" (\w+) (\S+)", log):
        stack = gzip.decompress(base64.b64decode(payload, validate=True))
        # Stock 1.14.1 omits its marker on the explicitly refreshed button.
        # Preserve that Paper observation separately, and require it on every fork item.
        missing = paper and len(records) == (2 if name == "FieldTest" else 4)
        if (stack.count(b"\x01\x00\x0edeluxemenus:dm\x01") != int(not missing)
                or any(stack.count(key) != int(not paper) for key in fields)):
            raise ValueError("Incorrect marker or custom data on " + name)
        label = (b"Gate" if material == "EMERALD" else b"Return") + b" " + name.encode() + b" Cycle"
        cycle, = re.findall(label + rb"(\d+)", stack)
        cycles.append(int(cycle))
        records.append((stage, material))
    north, south = ("VISIBLE", "EMERALD"), ("VISIBLE", "DIAMOND")
    expected = [("OPEN", "EMERALD"), north, ("OPEN", "DIAMOND"), south, ("OPEN", "EMERALD")]
    expected.insert(2 if name == "FieldTest" else 3, north if name == "FieldTest" else south)
    if records != expected or cycles != sorted(set(cycles)):
        raise ValueError("Missing refresh or wrong button for " + name)
    return cycles


def check(folder, paper=False):
    result = json.loads((folder / "result.json").read_text())
    jars = {p["name"]: p["sha256"] for p in result["plugins"]}
    if (not jars.pop("DeluxeProbe", None) or jars != PINS or result["minecraft"] != "26.4.1"
            or result["network"] != "isolated" or result["players"] != 2):
        raise ValueError("Unexpected DeluxeMenus fixture")
    observations = {}
    for phase in ("first", "restart"):
        run = result[phase]
        log = (folder / (phase + ".log")).read_text()
        if (run["exit"] or not run["ready"] or not run["stopped"] or run["unsafe_diagnostics"]
                or run["workers"] != (None if paper else 4) or "[DeluxeMenus] 3 GUI menus loaded!" not in log
                or "[PlaceholderAPI] Failed to download anti malware hash check list" not in log
                or ("[DeluxeMenus] Could not setup a NMS hook" in log) != paper
                or ("[DeluxeMenus] NMS hook has been setup successfully!" in log) == paper
                or ("[DeluxeProbe] PLACEHOLDER_OFF_OWNER" in log) != paper):
            raise ValueError("Unexpected hooks, placeholder ownership or server state on " + phase)
        for plugin in ("DeluxeProbe", *PINS):
            row = run["jar_results"][plugin]
            # The offline lab cannot download PlaceholderAPI's hash list. No external expansions are installed.
            unavailable = plugin == "PlaceholderAPI"
            if (row["status"] != ("started-with-errors" if unavailable else "started")
                    or not row["disabled_at_stop"] or row["plugin_errors"] != int(unavailable)
                    or row["event_or_task_error"] or row["owner_denied"] or row["lifecycle_error"]):
                raise ValueError("Unexpected plugin diagnostics for " + plugin)
        clients = json.loads((folder / "world-copy" / (phase + "-deluxe.json")).read_text())
        observations[phase] = {}
        for name, slots in (("FieldTest", ["6", "4", "4"]), ("RidgeTest", ["4", "6", "4"])):
            verify_client(clients[name], name)
            if (re.findall(r"\[DeluxeProbe\] CLICK " + name + r" (\d+) true$", log, re.M) != slots
                    or re.findall(r"\[DeluxeProbe\] CLEAN " + name + r" (\w+)", log) != ["true"]):
                raise ValueError("Unexpected click or inventory leak for " + name)
            observations[phase][name] = verify_items(log, name, paper)
    return observations


if __name__ == "__main__":
    os.umask(0o077)
    parser = argparse.ArgumentParser(description=__doc__)
    for arg in ("server", "mojang", "eula", "libraries", "out"):
        parser.add_argument(arg, type=Path)
    parser.add_argument("jars", nargs=2, type=Path)
    parser.add_argument("--paper", action="store_true")
    args = parser.parse_args()
    names = {boot.describe(path)["name"]: path for path in args.jars}
    if {name: boot.digest(path) for name, path in names.items()} != PINS:
        parser.error("Expected the reviewed DeluxeMenus and PlaceholderAPI builds")
    args.out = args.out.resolve()
    args.out.mkdir(mode=0o700)
    classes = args.out / "classes"
    cp = os.pathsep.join(map(str, [names["PlaceholderAPI"], *sorted(args.libraries.rglob("*.jar"))]))
    subprocess.run(["javac", "-proc:none", "--release", "25", "-cp", cp, "-d", classes, HERE / "DeluxeProbe.java"], check=True)
    (classes / "plugin.yml").write_text("name: DeluxeProbe\nversion: '1'\nmain: lab.DeluxeProbe\napi-version: '1.21'\n"
                                         "folia-supported: true\ndepend: [PlaceholderAPI, DeluxeMenus]\n")
    probe = args.out / "DeluxeProbe.jar"
    subprocess.run(["jar", "--create", "--file", probe, "--date=2026-01-01T00:00:00Z", "-C", classes, "."], check=True)
    args.jars.append(probe)
    args.region, args.players, args.delay = not args.paper, True, 0
    args.profiles = None
    if args.region:
        sys.path.insert(0, str(HERE.parent / "legacy"))
        from fingerprint import fingerprint
        args.profiles = args.out / "profile.properties"
        args.profiles.write_text("admission.default=strict\nDeluxeMenus=owner-and-async:" + fingerprint(names["DeluxeMenus"]) + "\n")
    args.out = args.out / "run"
    boot.main(args, runner=run)
    print("PASS DeluxeMenus viewer cycles", check(args.out, args.paper))
