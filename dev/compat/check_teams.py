"""Verify cross-region membership, placeholders and chat colors on Canvas 26.4.1."""
import argparse
import json
import os
from pathlib import Path
import subprocess
from zipfile import ZipFile

import boot

HERE = Path(__file__).resolve().parent
PINS = {
    "BetterTeams": "0c6db0a27f94756f0c61ddbc9076131283c9cbc6ad78eb11a8fda3ed42002423",
    "ChatColor2": "ce3299ae9bc63429ff58950874ee2f574a01c85226bf7e83957fe4f2469c4901",
    "PlaceholderAPI": "fde03259f5af6938f3c33eeb4d814000a1adabf1d2304ce14970be81f609a437",
}
RULES = ["admission.default=strict", "BetterTeams=reviewed",
         "ChatColor2=owner-and-async:249db8eff268d41072608412e4e190a3a362596b8d1978815f1a6f0171c69c10"]


def run(root, phase, jars, delay, players):
    if phase == "first":
        target = root / "plugins/BetterTeams/config.yml"
        target.parent.mkdir()
        teams = next(p for p in (root / "plugins").glob("*.jar") if boot.digest(p) == PINS["BetterTeams"])
        with ZipFile(teams) as jar:
            config = jar.read("config.yml")
        for key, value in [(b"useTeams: true", b"useTeams: false"), (b"checkUpdates: true", b"checkUpdates: false"),
                           (b"invite: 120", b"invite: 4")]:
            if config.count(key) != 1:
                raise ValueError("Unexpected BetterTeams defaults")
            config = config.replace(key, value)
        target.write_bytes(config)
    cmd = boot.BOX[:-1] + ["--hostname", "localhost", boot.BOX[-1], root, "/lab", "--chdir", "/lab",
                           "--ro-bind", HERE / "stock_players.py", "/test/stock_players.py",
                           "--ro-bind", HERE.parent / "region-tests/client.py", "/test/client.py",
                           "--ro-bind", HERE / "team_players.py", "/test/players.py",
                           "python3", "-Bu", "/test/players.py", phase] + boot.JAVA
    log = root.parent / (phase + ".log")
    with log.open("xb") as stream:
        result = subprocess.run(cmd, stdout=stream, stderr=subprocess.STDOUT, timeout=220)
    return boot.summarize(log, result.returncode, jars)


def verify_actions(sample, first):
    def once(messages, needle):
        if sum(needle in msg for msg in messages) != 1:
            raise ValueError("Missing or duplicate response: " + needle)

    results = sample["replies"]
    if first:
        for key, phrase in [("create", "has been created"), ("offline", "not been invited"),
                            ("expired", "not been invited"), ("accepted", "joined that team")]:
            once([text for _, text in results[key]], phrase)
        for i in range(1, 4):
            once([text for _, text in results["invite" + str(i)]], "That player has been invited")
    else:
        once([text for _, text in results["left"]], "have left the team")
        if results["after"] != [["extra result=-end text"], ["extra Cedar text"]]:
            raise ValueError("Remote team placeholder stale after leaving")
    if results["identity"] != [["extra Cedar/2 text"], ["extra Cedar/2 text"]]:
        raise ValueError("Expected two members in both team views")
    if results["lookup"] != [["extra result=2-end text"], ["extra result=#d734a3-end text"]]:
        raise ValueError("Wrong remote color or lost persistence")

    if len(sample["clients"]) != 2:
        raise ValueError("Expected two players")
    for index, client in enumerate(sample["clients"]):
        if not client["connected"] or client["position"] != [4104.5 + 8192 * index, -60, 8.5]:
            raise ValueError("Disconnected or wrong destination")
        if len(client["expired"]) != int(first and index == 1):
            raise ValueError("Expiry was missing, duplicated or sent to the wrong user")
        once(results["info"][index], "Name: Cedar")
        desc = results["check"][index]
        once(desc, "Your color is currently:")
        once(desc, "dark_green" if index else "#D734A3")
        if any("text null" in msg for msg in desc):
            raise ValueError("Color description was null")
        if first:
            once(results["color"][index], "Successfully set your color")
        packets = [bytes.fromhex(packet) for packet in client["chat"]]
        if len(packets) != 2:
            raise ValueError("Expected exactly two chat packets")
        for name, color in [(b"FieldTest", b"#D734A3"), (b"RidgeTest", b"dark_green")]:
            # Protocol 779 NBT string tags. Match the color and message in the same component.
            payload = b"\x08\x00\x05color\x00" + bytes([len(color)]) + color + b"\x08\x00\x04text\x00\x13ColorProbe" + name
            matches = [p for p in packets if payload in p]
            if len(matches) != 1 or (b"\x00\x05Cedar" in matches[0]) != (first or name == b"FieldTest"):
                raise ValueError("Wrong team prefix or chat color for " + name.decode())


def check(folder):
    report = json.loads((folder / "result.json").read_text())
    if (report["minecraft"] != "26.4.1" or report["network"] != "isolated" or report["players"] != 2
            or report["profiles"] != RULES or {j["name"]: j["sha256"] for j in report["plugins"]} != PINS):
        raise ValueError("Wrong test inputs")
    for phase in ("first", "restart"):
        state = report[phase]
        log = (folder / (phase + ".log")).read_text()
        if (not state["ready"] or not state["stopped"] or state["exit"] or state["workers"] != 4
                or state["unsafe_diagnostics"] or log.count(" ERROR]:") != 1
                or log.count(" ERROR]: [PlaceholderAPI] Failed to download anti malware hash check list") != 1
                or any(s in log for s in ("ChatColor2 | Error:", "Legacy Minecraft version detected",
                                          "denied (", "Could not pass event", "generated an exception"))):
            raise ValueError("Unexpected log or lifecycle error on " + phase)
        for name in PINS:
            row = state["jar_results"][name]
            papi = name == "PlaceholderAPI"
            if (row["status"] != ("started-with-errors" if papi else "started") or row["plugin_errors"] != int(papi)
                    or not row["disabled_at_stop"] or row["event_or_task_error"] or row["owner_denied"]):
                raise ValueError("Plugin error in " + name)
        verify_actions(json.loads((folder / "world-copy" / (phase + "-team.json")).read_text()), phase == "first")


if __name__ == "__main__":
    os.umask(0o077)
    parser = argparse.ArgumentParser(description=__doc__)
    for name in ("server", "mojang", "eula", "out"):
        parser.add_argument(name, type=Path)
    parser.add_argument("jars", nargs=3, type=Path)
    args = parser.parse_args()
    if {boot.describe(p)["name"]: boot.digest(p) for p in args.jars} != PINS:
        parser.error("Expected pinned BetterTeams, ChatColor2 and PlaceholderAPI JARs")
    args.out.mkdir(mode=0o700)
    args.profiles = args.out / "profiles.properties"
    args.profiles.write_text("\n".join(RULES) + "\n")
    args.out = args.out / "run"
    args.region, args.players, args.delay = True, True, 0
    boot.main(args, runner=run)
    check(args.out)
    print("PASS teams")
