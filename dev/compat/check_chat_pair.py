"""Validate 26.4.1 unsigned chat delivery, text changes and default ChatControl anti-spam."""
import argparse
import json
import os
import subprocess
from pathlib import Path
import re
import uuid


import boot

HERE = Path(__file__).resolve().parent
RULES = ["admission.default=strict",
         "ChatControl=owner-and-async:fac5430307b2956944f8e064a8dac5fcf2cb66c428908defbe4a835ebe58dc25"]
PINS = {
    "ChatControl": "955a6fa85c0dc17e3ea88708284a63af735dbf84b6fe3b04eed7360e84805d93",
    "ProtocolLib": "aa35fdddb288c0d76838605e5af8d5f86fd90af85c4835212158ef0c0ce8ce5c",
}
PLAYERS = {"FieldTest": "e3205d8c-0507-3edc-a06c-256bd61ad9ae", "RidgeTest": "46574448-61a3-35ed-8642-d4bc95407bd7"}
WARNINGS = {
    "immobile": "You cannot chat until you move!",
    "duplicate": "Please do not repeat the same (or similar) message.",
}


def verify_single(frame, sender, text):
    # This fixture emits only short, unsigned, plain-text chat. All three indexes
    # (global index, player sequence and body length) fit single-byte VarInts.
    pid, encoded = frame
    data = bytes.fromhex(encoded)
    original = text.encode()
    rendered = (text.capitalize() + ".").encode()
    if (pid != 67 or data[1:17] != uuid.UUID(PLAYERS[sender]).bytes
            or data[18:20] != bytes((0, len(original))) or data[20:20+len(original)] != original
            or b"\x01\x08" + len(rendered).to_bytes(2, "big") + rendered not in data
            or sender.encode() not in data):
        raise ValueError(f"Wrong sender, body or formatting in packet for {sender} {text}")


def check(root):
    root = Path(root)
    world = root / "world-copy"
    result = json.loads((root / "result.json").read_text())
    if (result["minecraft"] != "26.4.1" or result["players"] != 2 or result["network"] != "isolated"
            or result["profiles"] != RULES or len(result["plugins"]) != len(PINS)
            or {p["name"]: p["sha256"] for p in result["plugins"]} != PINS
            or json.loads((world / "ops.json").read_text()) != []):
        raise ValueError("Unexpected server, plugins, connectivity or operator privileges")
    outcomes = {}
    for phase in ("first", "restart"):
        log = (root / (phase + ".log")).read_text()
        run = result[phase]
        if (not run["ready"] or not run["stopped"] or run["exit"] or run["unsafe_diagnostics"]
                or run["workers"] != 4 or any(row["status"] != "started" or not row["disabled_at_stop"]
                                              or row["owner_denied"] or row["event_or_task_error"]
                                              for row in (run["jar_results"][n] for n in PINS))
                or "Hooked into: ProtocolLib (Packet Features)" not in log
                or re.search(r"Cannot enable packet features|Could not pass event|Thread failed main thread check|ERROR\]:", log)):
            raise ValueError(f"{phase}: startup, hook or event error")
        evidence = json.loads((world / (phase + "-chat.json")).read_text())
        clients = evidence["clients"]
        if set(clients) != set(PLAYERS) or not all(p["connected"] for p in clients.values()):
            raise ValueError(f"{phase}: disconnected client")
        target_x = 4108.5 if phase == "first" else 4112.5
        for name, x in zip(PLAYERS, (target_x, target_x+8192)):
            if f"{name} has the following entity data: [{x}d, -60.0d, 8.5d]" not in log:
                raise ValueError(f"{phase}: missing server position for {name}")
        expected = ["outbound", "inbound", "duplicate", "different"]
        if phase == "restart":
            expected.insert(0, "immobile")
        steps = evidence["steps"]
        if list(steps) != expected or steps["duplicate"]["text"] != steps["outbound"]["text"]:
            raise ValueError(f"{phase}: missing challenge")
        for key, details in steps.items():
            sender = "RidgeTest" if key == "inbound" else "FieldTest"
            if details["sender"] != sender:
                raise ValueError(f"{phase} {key}: sender")
            for name in PLAYERS:
                packets = details["received"][name]
                if key in WARNINGS:
                    if name != sender and packets:
                        raise ValueError(f"{phase} {key}: reached recipient")
                    if name == sender and (len(packets) != 1 or packets[0][0] != 125
                            or WARNINGS[key].encode() not in bytes.fromhex(packets[0][1])):
                        raise ValueError(f"{phase} {key}: missing or incorrect warning")
                else:
                    if len(packets) != 1:
                        raise ValueError(f"{phase} {key}: missing or duplicate message on {name}")
                    verify_single(packets[0], sender, details["text"])
        for player in clients.values():
            if sum(pid == 67 for pid, data in player["chat"]) != 3:
                raise ValueError(f"{phase}: unexpected delayed or duplicated player message")
        outcomes[phase] = {"delivered": 3, "blocked": len(steps)-3}
    return outcomes


def run(root, phase, jars, delay, players):
    cmd = boot.BOX[:-1] + ["--hostname", "localhost", boot.BOX[-1], root, "/lab", "--chdir", "/lab",
                           "--ro-bind", HERE / "stock_players.py", "/test/stock_players.py",
                           "--ro-bind", HERE.parent / "region-tests/client.py", "/test/client.py",
                           "--ro-bind", HERE / "chat_pair.py", "/test/players.py",
                           "python3", "-Bu", "/test/players.py", phase] + boot.JAVA
    log = root.parent / (phase + ".log")
    with log.open("xb") as stream:
        result = subprocess.run(cmd, stdout=stream, stderr=subprocess.STDOUT, timeout=200)
    return boot.summarize(log, result.returncode, jars)


if __name__ == "__main__":
    from check_proto_control import compare
    os.umask(0o077)
    parser = argparse.ArgumentParser(description=__doc__)
    for name in ("server", "mojang", "eula", "out", "chatcontrol", "protocol"):
        parser.add_argument(name, type=Path)
    args = parser.parse_args()
    if boot.digest(args.chatcontrol) != PINS["ChatControl"] or boot.digest(args.protocol) != PINS["ProtocolLib"]:
        parser.error("Use the pinned ChatControl and ProtocolLib builds")
    base = args.out
    base.mkdir(mode=0o700)
    args.region, args.players, args.delay = True, True, 0
    args.jars = [args.chatcontrol, args.protocol]
    args.profiles = base / "profiles.properties"
    args.profiles.write_text("\n".join(RULES) + "\n")
    args.out = base / "pair"
    boot.main(args, runner=run)
    check(args.out)
    args.jars, args.profiles, args.out = [args.protocol], None, base / "control"
    boot.main(args, runner=run)
    print("PASS", compare(args.out, base / "pair"))
