"""Compare the same player scenario with only ProtocolLib present."""
from check_chat_pair import PINS, PLAYERS, check
import json
from pathlib import Path
import sys
import uuid


def compare(root, paired):
    root, paired = Path(root), Path(paired)
    check(paired)
    report = json.loads((root / "result.json").read_text())
    paired_report = json.loads((paired / "result.json").read_text())
    world = root / "world-copy"
    if (report["server"] != paired_report["server"] or report["network"] != "isolated"
            or report["players"] != 2 or json.loads((world / "ops.json").read_text())
            or {p["name"]: p["sha256"] for p in report["plugins"]} != {"ProtocolLib": PINS["ProtocolLib"]}):
        raise ValueError("Expected an isolated ProtocolLib-only control on the same build")
    counts = {}
    for phase in ("first", "restart"):
        run = report[phase]
        if (not run["ready"] or not run["stopped"] or run["exit"] or run["unsafe_diagnostics"]
                or run["jar_results"]["ProtocolLib"]["status"] != "started"):
            raise ValueError(f"{phase} startup or owner error")
        evidence = json.loads((world / (phase + "-chat.json")).read_text())
        reference = json.loads((paired / "world-copy" / (phase + "-chat.json")).read_text())
        if not all(p["connected"] for p in evidence["clients"].values()):
            raise ValueError("Disconnected control client")
        for name, expected in reference["steps"].items():
            entry = evidence["steps"][name]
            if (entry["sender"], entry["text"]) != (expected["sender"], expected["text"]):
                raise ValueError(f"{phase} {name} script mismatch")
            for player in PLAYERS:
                messages = entry["received"][player]
                if name == "immobile" and player == "RidgeTest":
                    if messages:
                        raise ValueError("Unconnected player received a message")
                    continue
                if len(messages) != 1 or messages[0][0] != 67:
                    raise ValueError(f"{phase} {name} {player} missing normal chat")
                data = bytes.fromhex(messages[0][1])
                body = entry["text"].encode()
                if (data[1:17] != uuid.UUID(PLAYERS[entry["sender"]]).bytes or data[20:20+len(body)] != body
                        or (entry["text"].capitalize()+".").encode() in data):
                    raise ValueError("Unexpected sender or formatted text in control")
        counts[phase] = len(reference["steps"])
    return counts


if __name__ == "__main__":
    print("PASS", compare(sys.argv[1], sys.argv[2]))
