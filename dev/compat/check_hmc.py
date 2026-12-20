"""Exercise HMCCosmetics 2.9.3 hats, menu ownership and SQLite across two 26.3 boots."""
import argparse
from contextlib import closing
from functools import partial
import json
import os
from pathlib import Path
import shutil
import sqlite3
import struct
import subprocess
from zipfile import ZipFile

import boot
from client import java_uuid, take


HERE = Path(__file__).resolve().parent
HMC = "94afb3248b99342d59aa1d1b746442ef41b9884245d94cfbb0044002be108378"
COMMONS = "8f92c799ee64caa14625d8642b79e4d071835692f53d69865e7039ffef1a183e"
LANG_JAR = Path("org/apache/commons/commons-lang3/3.17.0/commons-lang3-3.17.0.jar")
LANG_SHA = "6ee731df5c8e5a2976a1ca023b6bb320ea8d3539fbe64c8a1d5cb765127c33b4"
DEBUG_CONFIG = "96e14d49575b97b4697789e09314d07acc489dff62f81c5329ab3726c8d93a29"
RULE = "HMCCosmetics=owner-and-async:84bf441b5a4d69fa2580e4ab86561148d24ab7a130546c0c1998d25c1729c215"
PROFILE = "admission.default=strict\n" + RULE + "\n"
MARKER = "Routing HMCCosmetics 2.9.3 joins to player owners"
PERMISSIONS = {
    "granted": """hmccosmetics.baseball_hat:
  default: true
hmccosmetics.frog_hat:
  default: true
""",
    "denied": """hmctest.hats:
  default: true
  children:
    hmccosmetics.baseball_hat: true
    hmccosmetics.frog_hat: true
"""
}
PERMISSIONS["rejoin"] = PERMISSIONS["granted"]
PLAYERS = {"FieldTest": (4104.5, 2, "baseball_hat", b"Baseball Hat"),
           "RidgeTest": (12296.5, 3, "frog_hat", b"Frog Hat")}


def database(root):
    path = root / "plugins/HMCCosmetics/database.db"
    with closing(sqlite3.connect(path.as_uri() + "?mode=ro", uri=True)) as db:
        rows = db.execute("select UUID, COSMETICS from COSMETICDATABASE").fetchall()
        if len(dict(rows)) != len(rows):
            raise ValueError("Duplicate cosmetic users")
        return dict(rows)


def run(root, phase, jars, delay, players, *, cache, case, plugin, stop_online=False):
    if phase == "first":
        # A private offline Maven cache supplies the POMs and one runtime dependency.
        for source in [cache / LANG_JAR, *cache.rglob("*.pom")]:
            target = root / "libraries" / source.relative_to(cache)
            target.parent.mkdir(parents=True, exist_ok=True)
            shutil.copyfile(source, target)
        (root / "permissions.yml").write_text(PERMISSIONS[case])
        with ZipFile(plugin) as jar:
            cfg = jar.read("config.yml").replace(b"debug-mode: false", b"debug-mode: true")
        path = root / "plugins/HMCCosmetics/config.yml"
        path.parent.mkdir()
        path.write_bytes(cfg)
    if (boot.digest(root / "libraries" / LANG_JAR) != LANG_SHA
            or boot.digest(root / "plugins/HMCCosmetics/config.yml") != DEBUG_CONFIG
            or (root / "permissions.yml").read_text() != PERMISSIONS[case]
            or (root / "config/sugarcane-legacy.properties").read_text() != PROFILE):
        raise ValueError("Unexpected runtime dependency, configuration or profile before " + phase)
    java = ["-Xmx1300M" if s.startswith("-Xmx") else "-XX:ActiveProcessorCount=2"
            if s.startswith("-XX:ActiveProcessorCount=") else s for s in boot.JAVA]
    extra = []
    if case == "rejoin":
        extra = ["--ro-bind", HERE / "hmc_race.py", "/test/hmc_race.py"]
    options = (["--stop-online"] if stop_online else []) + (["--rejoin"] if case == "rejoin" else [])
    cmd = boot.BOX[:-1] + ["--hostname", "localhost", boot.BOX[-1], root, "/lab", "--chdir", "/lab",
                          "--ro-bind", HERE / "stock_players.py", "/test/stock_players.py",
                          "--ro-bind", HERE.parent / "region-tests/client.py", "/test/client.py",
                          *extra,
                          "--ro-bind", HERE / "hmc_players.py", "/test/players.py",
                          "python3", "-Bu", "/test/players.py", phase] + options + java
    log = root.parent / (phase + ".log")
    with log.open("xb") as stream:
        result = subprocess.run(cmd, stdout=stream, stderr=subprocess.STDOUT, timeout=245)
    if not result.returncode:
        (root.parent / (phase + "-db.json")).write_text(json.dumps(database(root), indent=2) + "\n")
    return boot.summarize(log, result.returncode, jars)


def verify_windows(sample, slot, reequip=False):
    actions = [["click", 1, slot], ["close", 1]]
    if reequip:
        actions.append(["click", 2, slot])
    if sample["windows"] != [[1, 5], [2, 5]] or sample["actions"] != actions:
        raise ValueError("Wrong menu windows, click sequence or close event")
    for window in (1, 2):
        found, slots = False, set()
        for pid, win, payload in sample["gui"]:
            if win != window or pid not in (19, 21):
                continue
            packet_window, data = take(bytes.fromhex(payload))
            if packet_window != window:
                raise ValueError("Mismatched menu packet")
            _, data = take(data)  # Container state
            if pid == 19:
                count, contents = take(data)
                if count != 90 or not all(label in contents for _, _, _, label in PLAYERS.values()):
                    raise ValueError("Expected 54 menu and 36 inventory slots with both hats")
                found = True
            else:
                index = struct.unpack_from(">h", data)[0]
                for _, target, _, label in PLAYERS.values():
                    if index == target and label in data[2:]:
                        slots.add(index)
        if not found or slots != {2, 3}:
            raise ValueError("Missing hat contents or slot updates")


def player_uuid(name):
    return str(java_uuid(("OfflinePlayer:" + name).encode()))


def verify_actions(sample, name, phase, case, control, log, *, stop_online=False):
    x, slot, hat, label = PLAYERS[name]
    uid = player_uuid(name)
    reconnects = int(case == "rejoin" and name == "FieldTest")
    if (sample["protocol"] != 777 or not sample["online"] or sample["positions"][-1] != [x, -60., 8.5]
            or not isinstance(sample["entity"], int)
            or log.count(name + " issued server command: /cosmetics") != 2
            or log.count(name + " has the following entity data: []") != 1
            or log.partition("Stopping server")[0].count(name + " left the game") != reconnects + int(not stop_online)):
        raise ValueError("Client, commands, inventory or quit failed for " + name)
    # 26.3 sends the default shutdown reason as a single unnamed NBT string.
    if stop_online and (log.partition("Stopping server")[0].count(name + " lost connection") != reconnects
                        or sample.get("disconnect") != b"\x08\x00\x0dServer closed".hex()):
        raise ValueError("Missing server-initiated shutdown disconnect for " + name)
    messages = [bytes.fromhex(packet) for packet in sample["messages"]]
    invalid = sum(b"Invalid Player!" in m for m in messages)
    denied = sum(b"You do not have permission for this cosmetic!" in m for m in messages)
    if control:
        if (sample["windows"] or sample["equipment"] or sample["actions"] or invalid != 2 or denied
                or log.count("Unable to load Cosmetic User " + uid) != 1):
            raise ValueError("Expected ownerless join and two Invalid Player replies for " + name)
        return dict(position=sample["positions"][-1], invalid_player=invalid)
    if invalid or denied != int(case == "denied") or log.count("Run User Join for " + uid) != 1:
        raise ValueError("Unexpected join or permission result for " + name)
    verify_windows(sample, slot, case == "rejoin" and phase == "restart")
    tagged, cleared = set(), set()
    for stage, entity, packet in sample["equipment"]:
        raw = bytes.fromhex(packet)
        if entity != sample["entity"]:
            raise ValueError("Equipment sent to another player")
        if raw == b"\x05\x00":
            cleared.add(stage)
        elif (raw.startswith(b"\x05\x01") and label in raw
              and b"hibiscuscommons:owner\x00$" + uid.encode() in raw
              and b"hmccosmetics:cosmetic" + struct.pack(">H", len(hat)) + hat.encode() in raw):
            tagged.add(stage)
        else:
            raise ValueError("Unexpected equipment or owner for " + name)
    if case == "denied":
        if tagged or cleared:
            raise ValueError("Denied clicks sent equipment")
    elif phase == "first":
        if tagged != {"click", "close"} or cleared:
            raise ValueError("Expected helmet after equip and close")
    elif case == "rejoin":
        if not {"open", "reequip"} <= tagged <= {"joining", "open", "reequip"} or cleared != {"click"}:
            raise ValueError("Expected restored helmet, removal and a second equip")
    elif "open" not in tagged or tagged - {"joining", "open"} or cleared != {"click"}:
        raise ValueError("Expected restored helmet then removal")
    return dict(position=sample["positions"][-1], denied=denied, slot=slot, windows=2,
                helmet=sorted(tagged), cleared=sorted(cleared))


def verify_log(log, case, control, *, stop_online=False, phase="first"):
    if stop_online:
        remaining = log
        for marker in ("Stopping the server", "[RegionShutdownThread] Scheduler halted", "Stopping server",
                       "[HMCCosmetics] Disabling HMCCosmetics v2.9.3", "[RegionShutdownThread] Removing players",
                       "[RegionShutdownThread] Players removed", "Saved all player data"):
            _, found, remaining = remaining.partition(marker)
            if not found:
                raise ValueError("Missing or out of order during online shutdown: " + marker)
    counts = {
        "Admitted HMCCosmetics v2.9.3 using experimental OWNER_AND_ASYNC": 1,
        "Successfully Enabled HMCCosmetics": 1,
        "Data storage is set to sqlite": 1,
        "16 Cosmetics Successfully Setup": 1,
        "4 Menus Successfully Setup": 1,
        "1 Wardrobes Successfully Setup": 1,
        "Saved all player data": 1,
        MARKER: 0 if control else 1,
        "Running Cosmetic Click Type": 0 if control else (4 if case == "rejoin" and phase == "restart" else 2),
        "No Cosmetic Permission": 2 if case == "denied" and not control else 0,
        "HMCCosmetics schedule owner=unknown thread=ForkJoinPool.commonPool-worker": 2 if control else 0,
        "Unable to load Cosmetic User": 2 if control else 0,
        "Run User Join for": 0 if control else 2,
    }
    for label, expected in counts.items():
        if log.count(label) != expected:
            raise ValueError(f"Expected {expected} occurrences of {label!r}, got {log.count(label)}")
    faults = [" ERROR]", "Could not pass event", "generated an exception", "Exception in thread", "failed to execute"]
    if not control:
        faults.extend(("missing owner", "UnsupportedOperationException", "owner=unknown"))
    for fault in faults:
        if fault in log:
            raise ValueError("Unexpected callback error: " + fault)


def verify_storage(path, phase, case, control):
    equipped = case == "rejoin" or (case == "granted" and phase == "first")
    expected = {} if control else {player_uuid(name): "HELMET=" + hat if equipped else ""
                                   for name, (_, _, hat, _) in PLAYERS.items()}
    if (json.loads((path / (phase + "-db.json")).read_text()) != expected
            or (phase == "restart" and database(path / "world-copy") != expected)):
        raise ValueError("Unexpected SQLite state on " + phase)
    return expected


def check(path, case, launcher, control, *, stop_online=False):
    run = json.loads((path / "result.json").read_text())
    if stop_online:
        run["stop_online"] = True
    world = path / "world-copy"
    plugins = world / "plugins"
    jars = sorted(boot.digest(file) for file in plugins.glob("*.jar"))
    props = (world / "server.properties").read_text().splitlines()
    if (run["server"] != launcher or boot.digest(world / "server.jar") != launcher
            or run["minecraft"] != "26.3" or run["java"] != 25 or run["network"] != "isolated"
            or run["players"] != 2 or json.loads((world / "ops.json").read_text()) != []
            or run["profiles"] != PROFILE.splitlines()
            or (world / "config/sugarcane-legacy.properties").read_text() != PROFILE
            or (world / "permissions.yml").read_text() != PERMISSIONS[case]
            or not {"server-ip=127.0.0.1", "management-server-enabled=false", "white-list=true"}.issubset(props)
            or boot.digest(plugins / "HMCCosmetics/config.yml") != DEBUG_CONFIG
            or jars != sorted((HMC, COMMONS))
            or [(p["name"], p["version"], p["sha256"], p["declares_folia"]) for p in run["plugins"]]
            != [("HMCCosmetics", "2.9.3", HMC, False), ("HibiscusCommons", "0.9.4", COMMONS, True)]):
        raise ValueError("Unexpected profile, permissions, debug config, plugin or platform")
    for phase in ("first", "restart"):
        log_path = path / (phase + ".log")
        log = log_path.read_text()
        page = run[phase]
        rows = page["jar_results"]
        if (page != boot.summarize(log_path, 0, run["plugins"]) or not page["ready"] or not page["stopped"]
                or page["workers"] != 4 or page["unsafe_diagnostics"]
                or rows["HibiscusCommons"]["status"] != "started"
                or rows["HMCCosmetics"]["status"] != ("started-with-errors" if control else "started")
                or rows["HMCCosmetics"]["owner_denied"] != control
                or any(not row["disabled_at_stop"] or row["event_or_task_error"] or row["plugin_errors"]
                       for row in rows.values())):
            raise ValueError("Unexpected lifecycle or callback diagnostics in " + str(log_path))
        verify_log(log, case, control, stop_online=stop_online, phase=phase)
        packets = world / (phase + "-hmc.json")
        records = json.loads(packets.read_text())
        if set(records) != set(PLAYERS) or len({r["entity"] for r in records.values()}) != 2:
            raise ValueError("Expected two distinct players")
        page["clients"] = {name: verify_actions(records[name], name, phase, case, control, log, stop_online=stop_online)
                           for name in PLAYERS}
        expected = verify_storage(path, phase, case, control)
        if case == "rejoin":
            import hmc_race
            page["rejoin"] = hmc_race.verify(world, phase, log, records["FieldTest"], player_uuid("FieldTest"), expected)
            page["race_sha256"] = boot.digest(world / (phase + "-race.json"))
        page.update(sqlite=expected, log_sha256=boot.digest(log_path), packets_sha256=boot.digest(packets))
    return run


def main():
    os.umask(0o077)
    parser = argparse.ArgumentParser(description=__doc__)
    for key in ("server", "out", "mojang", "eula", "plugin", "commons", "cache"):
        parser.add_argument(key, type=lambda p: Path(p).resolve())
    parser.add_argument("--case", choices=["granted", "denied", "both", "rejoin"])
    parser.add_argument("--control", action="store_true", help="Require the original failed joins on both boots")
    parser.add_argument("--stop-online", action="store_true", help="Stop with both clients still in their second menu")
    parser.add_argument("--verify-only", action="store_true", help="Recheck an existing run without booting")
    args = parser.parse_intermixed_args()
    if (boot.digest(args.plugin) != HMC or boot.digest(args.commons) != COMMONS
            or boot.digest(args.mojang) != boot.MC["26.3"]):
        parser.error("Expected the pinned HMCCosmetics assembly, HibiscusCommons 0.9.4 and Minecraft 26.3")
    case = args.case or ("granted" if args.control else "both")
    if args.control and case == "rejoin":
        parser.error("The delayed-login test requires a candidate")
    cases = ("granted", "denied") if case == "both" else (case,)
    output = args.out
    args.profiles = output / "profile.properties"
    if not args.verify_only:
        output.mkdir(mode=0o700)
        args.profiles.write_text(PROFILE)
    args.region, args.players, args.delay, args.jars = True, True, 0, [args.plugin, args.commons]
    launcher = boot.digest(args.server)
    evidence = {}
    for case in cases:
        args.out = output / case
        if not args.verify_only:
            runner = partial(run, cache=args.cache, case=case, plugin=args.plugin, stop_online=args.stop_online)
            boot.main(args, runner=runner, player_version="26.3")
        evidence[case] = check(args.out, case, launcher, args.control, stop_online=args.stop_online)
        print("PASS", case, "expected failed joins" if args.control else "menus, clicks and SQLite on both boots")
    report = output / "evidence.json"
    if not args.verify_only:
        report.write_text(json.dumps(evidence, indent=2) + "\n")
    elif json.loads(report.read_text()) != evidence:
        raise ValueError("Recorded evidence differs")


if __name__ == "__main__":
    main()
