"""Isolated two-start AdvancedBan regression. A saved ban alone is insufficient."""
import argparse
import json
import os
from pathlib import Path
import subprocess

import boot

HERE = Path(__file__).resolve().parent
CLIENT = HERE.parent/"region-tests/client.py"
PLUGIN = "7b4965adab8a8110e28fcc14603be7148273c2e543014d915ddf44a639031dd8"
RULE = "AdvancedBan=owner-and-async:3843ceb7da94f5805f86d4e0d9eb68d32cf850e4586be41b48acdaec6c0ac7aa"
EXPECTED = {
    "first": dict(initial="joined", after_ban="kicked", retry="refused", rejoined="joined",
                  after_player_ban="kicked", other_guest="joined"),
    "restart": dict(initial="refused", after_unban="joined", other_guest="joined"),
}


def failures(phase, run):
    result = run["jar_results"]["AdvancedBan"]
    errors = [key for key, expected in EXPECTED[phase].items() if run["behavior"].get(key) != expected]
    if result["status"] != "started" or not result["disabled_at_stop"]:
        errors.append("lifecycle or callback failure")
    if result["owner_denied"] or run["unsafe_diagnostics"]:
        errors.append("ownership")
    return errors


def launch(root, phase, jars, delay, players):
    cmd = boot.BOX+[root, "/lab", "--chdir", "/lab",
          "--ro-bind", HERE/"ban_players.py", "/test/ban_players.py",
          "--ro-bind", CLIENT, "/test/client.py", "python3", "-Bu",
          "/test/ban_players.py", phase]+boot.JAVA
    log = root.parent/(phase+".log")
    with log.open("xb") as stream:
        code = subprocess.run(cmd, cwd=root, stdin=subprocess.DEVNULL, stdout=stream,
                              stderr=subprocess.STDOUT, timeout=250).returncode
    run = boot.summarize(log, code, jars)
    record = root/(phase+"-ban.json")
    run["behavior"] = json.loads(record.read_text()) if record.exists() else {}
    run["failures"] = failures(phase, run)
    return run


def main(args):
    args.out = args.out.resolve()  # Bubblewrap runs with the disposable world as its working directory.
    if boot.digest(args.jars[0]) != PLUGIN:
        raise ValueError("Use the unmodified AdvancedBan 2.3.0 bundle")
    if args.auto and (not args.region or args.profiles):
        raise ValueError("Automatic admission needs the region build and no profile")
    if args.region and not args.auto and (not args.profiles or args.profiles.read_text().splitlines() != [RULE]):
        raise ValueError("Expected the single exact AdvancedBan trial profile")
    boot.main(args, runner=launch)
    report = json.loads((args.out/"result.json").read_text())
    errors = {k:report[k]["failures"] for k in EXPECTED if report[k]["failures"]}
    if errors:
        raise SystemExit("AdvancedBan trial blocked "+str(errors))


if __name__ == "__main__":
    os.umask(0o077)
    parser = argparse.ArgumentParser(description=__doc__)
    for arg in ("server", "mojang", "eula", "out"):
        parser.add_argument(arg, type=Path)
    parser.add_argument("jars", nargs=1, type=Path)
    parser.add_argument("--region", action="store_true")
    parser.add_argument("--profiles", type=Path)
    parser.add_argument("--auto", action="store_true", help="Use automatic admission in place of a pinned profile")
    parser.set_defaults(players=True, delay=0)
    main(parser.parse_args())
