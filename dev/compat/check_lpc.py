"""Test LPC 3.7.2 and EasyCommandBlocker 1.20.1 on Canvas 26.4.1 with real LuckPerms permissions."""
import argparse
from functools import partial
import json
import os
from pathlib import Path
import re
import shutil
import subprocess
import uuid
from zipfile import ZipFile

import boot

HERE = Path(__file__).resolve().parent
LAB = Path(boot.__file__).resolve().parent
RULES = [
    "admission.default=strict",
    "LPC=owner-and-async:339efd4656aee7890ecac9bf9e45baa7071a17feb56135df4e460841bf9a1581",
    "EasyCommandBlocker=owner-and-async:b5bc554701f4a5ec4637b0ba24d9582d9f6acfa29472b3fa5c50c8789a5667bb",
]
PINS = {
    "LPC": "1ed82992c2d315392d4ff2a4eb963e056f262359d4f23655aa4bfa8222b2ec6f",
    "EasyCommandBlocker": "8fe688ab77d0a99cfc7d168ad6b1f2a91e1a5d8239157a15d48671670ee34eb2",
    "LuckPerms": "6b6ed766d20ace64c238ef86343c9b1d5474152491436f7c838132aba11f2602",
}


PLAYERS = {"FieldTest": "e3205d8c-0507-3edc-a06c-256bd61ad9ae", "RidgeTest": "46574448-61a3-35ed-8642-d4bc95407bd7"}
PREFIX = {"FieldTest": ("Meadow", "green"), "RidgeTest": ("Cliff", "aqua")}
KICK = "You can't see the version of the server!"
MARKER = "Routing EasyCommandBlocker 1.20.1 stock kicks to player owners"
WARNING = "EasyCommandBlocker custom console_command actions are unsupported"


def require(value, reason):
    if not value:
        raise ValueError(reason)


def chat_packet(frame, sender, text):
    # Short unsigned chat with one-byte indexes, no last-seen signatures and just two speakers.
    pid, encoded = frame
    data = bytes.fromhex(encoded)
    body = text.encode()
    prefix, color = PREFIX[sender]
    display = f"[{prefix}]{sender}".encode()
    expected = (b"\x08\0\x05color\0" + bytes([len(color)]) + color.encode()
                + b"\x08\0\x04text\0" + bytes([len(display)]) + display
                + b"\0\x08\0\0\0\x02: \0\x08\0\0\0" + bytes([len(body)]) + body)
    require(pid == 67 and data[1:17] == uuid.UUID(PLAYERS[sender]).bytes
            and data[18:20] == bytes((0, len(body))) and data[20:20+len(body)] == body
            and data.count(expected) == 1, "Wrong chat identity, message or colored prefix")


def verify_version(received, case):
    a, b = PLAYERS
    for player in PLAYERS:
        frames = received[player]
        if player == b or case == "control":
            require(all(pid == 125 for pid, _ in frames) and sum(b"26.4.1-DEV-" in bytes.fromhex(pkt)
                    and b"Sugarcane" in bytes.fromhex(pkt) for _, pkt in frames) == 1,
                    "Expected one version reply")
        elif case == "stock":
            require(len(frames) == 1 and frames[0][0] == 33
                    and bytes.fromhex(frames[0][1]) == b"\x08" + len(KICK).to_bytes(2, "big") + KICK.encode(),
                    "Missing stock kick or leaked version")
        else:
            require(not frames, "Unsupported custom action must leave command blocked")


def verify_player_actions(phase, data, log, case):
    entries = data["steps"]
    a, b = PLAYERS
    require(data["phase"] == phase and list(entries) == [a, b, "list", "plugins", "bukkit:pl", "ver"]
            and set(data["clients"]) == set(PLAYERS)
            and all(set(observations) == set(PLAYERS) for observations in entries.values()), "Wrong client set or steps")
    first = phase == "first"
    texts = ("maple forest", "evening walk") if first else ("open valley", "new sunrise")
    for speaker, text in zip(PLAYERS, texts):
        for frames in entries[speaker].values():
            require(len(frames) == 1, "Missing or duplicate chat")
            chat_packet(frames[0], speaker, text)
    for player, x in zip(PLAYERS, (4104.5, 12296.5)):
        c = data["clients"][player]
        require(c["teleports"][-1] == [x, -60, 8.5]
                and f"{player} has the following entity data: [{x}d, -60.0d, 8.5d]" in log, "Position mismatch")
        require(c["connected"] == (player != a or case != "stock"), "Unexpected disconnect or failed kick")
        wanted = [packet for step in entries.values() for packet in step[player]]
        require(c["packets"][-len(wanted):] == wanted and sum(pid == 67 for pid, _ in c["packets"]) == 2,
                "Capture differs from action windows or delayed chat")
        for cmd in ("list", "plugins", "bukkit:pl", "ver"):
            require(log.count(player + " issued server command: /" + cmd + "\n") == 1, "Missing or duplicate command")
        allowed = entries["list"][player]
        require(len(allowed) == 1 and allowed[0][0] == 125 and all(token in bytes.fromhex(allowed[0][1])
                for token in (b"commands.list.players", a.encode(), b.encode())), "Expected unblocked player list")
    for alias in ("plugins", "bukkit:pl"):
        require([pid for pid, _ in entries[alias][a]] == [125], "Unexpected reply count to denied player")
        denied = bytes.fromhex(entries[alias][a][0][1])
        require(b"ECB" in denied and b"You don't have permissions to use that command." in denied
                and b"Server Plugins" not in denied, "Denied player received plugin data or no warning")
        replies = entries[alias][b]
        require([pid for pid, _ in replies] == [125, 125, 125], "Unexpected bypass responses")
        title, header, names = [bytes.fromhex(pkt) for _, pkt in replies]
        require(b"Server Plugins (3)" in title and b"Bukkit Plugins" in header
                and all(k.encode() in names for k in PINS), "Bypass did not list all plugins")
    verify_version(entries["ver"], case)
    if case != "control":
        require(not any(b"26.4.1-DEV-" in bytes.fromhex(pkt) or b"Server Plugins (" in bytes.fromhex(pkt)
                        for _, pkt in data["clients"][a]["packets"]), "Suppressed response escaped action window")
    require("ECB_TEST_SENTINEL" not in log and all(b"ECB_TEST_SENTINEL" not in bytes.fromhex(packet)
            for player in data["clients"].values() for _, packet in player["packets"]), "Refused console action leaked")
    require(log.count(WARNING) == int(case == "custom") and log.count(MARKER) == int(case != "control"),
            "Wrong adapter or custom-action diagnostic")
    grants = [f"{p.lower()} had prefix '[{PREFIX[p][0]}]' set at a priority of 25" for p in PLAYERS]
    grants += [f"Set {node} to true for {p.lower()}" for p in PLAYERS
               for node in ("bukkit.command.plugins", "minecraft.command.list", "bukkit.command.version")]
    grants += ["Set easycommandblocker.bypass.commands to true for ridgetest"]
    require(log.count("[LP] ") == (len(grants) if first else 0) and all(log.count(x) == int(first) for x in grants),
            "Unexpected or replayed permissions")
    return {"colored_messages": 2, "recipient_packets": 4, "lists": 2, "blocked_aliases": 2,
            "allowed_aliases": 2, "version_on_denied_player": {"control": "leaked", "stock": "kicked",
                                                                "custom": "blocked"}[case]}


def check(root, case="stock"):
    root = Path(root)
    world = root / "world-copy"
    result = json.loads((root / "result.json").read_text())
    require(case in ("control", "stock", "custom") and result["minecraft"] == "26.4.1"
            and result["players"] == 2 and result["network"] == "isolated" and result["java"] == 25
            and result["profiles"] == RULES and (world / "config/sugarcane-legacy.properties").read_text().splitlines() == RULES
            and result["server"] == boot.digest(world / "server.jar")
            and boot.digest(world / "cache/mojang_26.4.1.jar") == boot.MC["26.4.1"]
            and json.loads((world / "ops.json").read_text()) == [], "Unexpected platform or profiles")
    artifacts = list((world / "plugins").glob("*.jar"))
    require(len(artifacts) == len(result["plugins"]) == 3 and {p["name"]: p["sha256"] for p in result["plugins"]} == PINS
            and {boot.describe(p)["name"]: boot.digest(p) for p in artifacts} == PINS, "Plugin inputs changed")
    config = "039e11cc6e9fea22130d2c952fdadef4900bacbccc1cd1d1267e82dd45461c66" if case == "custom" else (
        "6e5290e5e756c5e23a15847e9f5cfe33716e8d224a8ffaac2685d9a996f901aa")
    require(boot.digest(world / "plugins/EasyCommandBlocker/config.yml") == config
            and boot.digest(world / "plugins/LPC/config.yml") == "4c95516c62d629bd180ff4dfe09aa2b9de9730826429a3e5b8c3b35a8ab67346",
            "Configuration does not match case")
    for phase in ("first", "restart"):
        page = result[phase]
        path = root / (phase + ".log")
        log = path.read_text()
        require(page == boot.summarize(path, page["exit"], result["plugins"])
                and page["ready"] and page["stopped"] and page["exit"] == 0 and page["workers"] == 4
                and not page["unsafe_diagnostics"], "Unexpected lifecycle or diagnostics")
        for name, row in page["jar_results"].items():
            fail = case == "control" and name == "EasyCommandBlocker"
            require(row["enable_attempt"] and row["disabled_at_stop"] and row["event_or_task_error"] == fail
                    and row["status"] == ("started-with-errors" if fail else "started")
                    and not any(row[k] for k in ("owner_denied", "plugin_errors", "lifecycle_error", "early_disable")),
                    "Unexpected plugin state")
        faults = re.findall(r"ERROR\]: (.+)", log)
        require(faults == (["[RegionizedServer] Dispatching command async",
                            "Could not pass event PlayerCommandPreprocessEvent to EasyCommandBlocker v1.20.1"]
                           if case == "control" else []), "Unexpected server errors")
        captures = world / (phase + "-lpc.json")
        page["clients"] = verify_player_actions(phase, json.loads(captures.read_text()), log, case)
        page.update(packets_sha256=boot.digest(captures), log_sha256=boot.digest(path))
    result.update(case=case, ecb_config_sha256=config)
    return result


def run(root, phase, jars, delay, players, *, cache, case):
    if case == "custom" and phase == "first":
        config = root / "plugins/EasyCommandBlocker/config.yml"
        config.parent.mkdir()
        jar, = [path for path in (root / "plugins").glob("*.jar") if boot.digest(path) == PINS["EasyCommandBlocker"]]
        with ZipFile(jar) as z:
            defaults = z.read("config.yml")
        template = b"console_command: kick %player% You can't see the version of the server!"
        if defaults.count(template) != 1:
            raise ValueError("Unexpected default action")
        config.write_bytes(defaults.replace(template, b"console_command: say ECB_TEST_SENTINEL"))
    if phase == "first":
        dest = root / "plugins/LuckPerms/libs"
        dest.mkdir(parents=True)
        for file in sorted(cache.glob("*.jar")):
            if not file.resolve().is_relative_to(cache):
                raise ValueError("Invalid library")
            shutil.copyfile(file, dest / file.name)
    java = ["-Xmx1200M" if s.startswith("-Xmx") else "-XX:ActiveProcessorCount=2" if "ActiveProcessorCount" in s
            else s for s in boot.JAVA]
    cmd = boot.BOX[:-1] + ["--hostname", "localhost", boot.BOX[-1], root, "/lab", "--chdir", "/lab",
                           "--ro-bind", LAB / "stock_players.py", "/test/stock_players.py",
                           "--ro-bind", LAB.parent / "region-tests/client.py", "/test/client.py",
                           "--ro-bind", HERE / "lpc_players.py", "/test/players.py",
                           "python3", "-Bu", "/test/players.py", phase] + java
    log = root.parent / (phase + ".log")
    with log.open("xb") as stream:
        result = subprocess.run(cmd, stdout=stream, stderr=subprocess.STDOUT, timeout=200)
    return boot.summarize(log, result.returncode, jars)


def main():
    os.umask(0o077)
    parser = argparse.ArgumentParser(description=__doc__)
    for name in ("server", "mojang", "eula", "cache", "out"):
        parser.add_argument(name, type=lambda x: Path(x).resolve())
    parser.add_argument("jars", nargs=3, type=Path)
    parser.add_argument("--case", choices=["stock", "custom", "control"], default="stock")
    parser.add_argument("--verify-only", action="store_true")
    args = parser.parse_args()
    if {boot.describe(p)["name"]: boot.digest(p) for p in args.jars} != PINS:
        parser.error("Use LPC 3.7.2, EasyCommandBlocker 1.20.1 and LuckPerms 5.5.96")
    evidence = args.out / "evidence.json"
    if args.verify_only:
        result = check(args.out / "run", args.case)
        require(result["server"] == boot.digest(args.server), "Launcher differs")
        require(json.loads(evidence.read_text()) == result, "Review evidence differs")
        print("PASS", args.case, result["restart"]["clients"])
        return
    args.out.mkdir(mode=0o700)
    args.region, args.players, args.delay = True, True, 0
    args.profiles = args.out / "profiles.properties"
    args.profiles.write_text("\n".join(RULES) + "\n")
    args.out = args.out / "run"
    boot.main(args, runner=partial(run, cache=args.cache, case=args.case))
    result = check(args.out, args.case)
    evidence.write_text(json.dumps(result, indent=2) + "\n")
    print("PASS", args.case, result["restart"]["clients"])


if __name__ == "__main__":
    main()
