"""Compare two-player traces for the unmodified GP and EssentialsX core pair on 26.4.1."""
import argparse
import json
from pathlib import Path


def inspect(folder, region):
    report = json.loads((folder/"result.json").read_text())
    plugins = {j["name"]: j["sha256"] for j in report["plugins"]}
    if (set(plugins) != {"GriefPrevention", "Essentials"}
            or report["players"] != 2 or report["minecraft"] != "26.4.1"):
        raise ValueError("Use only the core pair with --players on 26.4.1")
    checks = {}
    for phase in ("first", "restart"):
        result = report[phase]
        if (not result["ready"] or result["exit"] or not result["stopped"]
                or result["workers"] != (4 if region else None)):
            raise ValueError("Incomplete test or wrong server")
        text = (folder/(phase+".log")).read_text(errors="replace")
        client, = [json.loads(line[7:]) for line in text.splitlines() if line.startswith("CLIENT ")]
        if client["phase"] != phase:
            raise ValueError("Mismatched client phase")
        messages = {k:" ".join(s for pid, s in v if pid == 125) for k, v in client["commands"].items()}
        players = client["players"]
        checks[phase] = {
            "lifecycle": all(r["enable_attempt"] and r["disabled_at_stop"] and
                             not r["lifecycle_error"] and not r["early_disable"]
                             for r in result["jar_results"].values()),
            "both_connected": len(players) == 2 and all(p["connected"] for p in players.values()),
            "outside_broken": client["outside"]["updates"][-1:] == [0],
            "inside_protected": client["inside"]["updates"][-1:] == [9]
                and "FieldTest's permission" in str(client["inside"]["feedback"]),
            "claim_list": "x4099, z3 (-121 blocks)" in messages["griefprevention:claimslist"],
            "balance": "$37" in messages["essentials:balance"],
            "remote": client["moved_to_remote"],
            "home_arrival": client["home_arrival"],
            "tpr_arrival": client["tpr_arrival"],
            "day_set": "time was set to" in messages["day"] and "Cannot modify time" not in text,
            "no_owner_violation": "Thread failed main thread check" not in text,
            "no_event_failure": "Could not pass event" not in text,
        }
        if phase == "first":
            checks[phase].update(claim_created="Claim created!" in messages["griefprevention:claim 5"],
                                 home_set="Home set" in messages["essentials:sethome test"])
    return plugins, checks


def main(paper, canvas):
    plugins, reference = inspect(paper, False)
    other, candidate = inspect(canvas, True)
    if other != plugins or not all(all(v.values()) for v in reference.values()):
        raise ValueError("Mismatched builds or failed Paper control")
    passed = all(all(v.values()) for v in candidate.values())
    print(json.dumps({"paper":reference, "canvas":candidate, "complete_parity":passed}, indent=2))
    return 0 if passed else 1


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("paper", type=Path)
    parser.add_argument("canvas", type=Path)
    args = parser.parse_args()
    raise SystemExit(main(args.paper, args.canvas))
