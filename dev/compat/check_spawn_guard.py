"""Check a global timer and two concurrent player owners with a pinned, synthetic legacy plugin."""
import argparse
from functools import partial
import json
import os
from pathlib import Path
import subprocess
import sys

import boot
import check_wire

HERE = Path(__file__).resolve().parent
sys.path.insert(0, str(HERE.parent / "legacy"))
from fingerprint import fingerprint


def check(root):
    data = json.loads((root / "result.json").read_text())
    jar = root.parent / "SpawnGuardProbe.jar"
    if (data["minecraft"] != "26.4.1" or data["plugins"] != [boot.describe(jar)]
            or data["players"] != 2 or data["network"] != "isolated" or data["profiles"] !=
            ["admission.default=strict", "SpawnGuardProbe=owner-timers:" + fingerprint(jar)]):
        raise ValueError("Unexpected spawn test setup")
    for phase in ("first", "restart"):
        log = (root / (phase + ".log")).read_text()
        state = data[phase]
        row = state["jar_results"]["SpawnGuardProbe"]
        if (not state["ready"] or not state["stopped"] or state["exit"] or state["unsafe_diagnostics"]
                or state["workers"] != 4 or row["status"] != "started" or not row["disabled_at_stop"]
                or log.count("[SpawnGuardProbe] Global spawn refused before consumer") != 1
                or any(s in log for s in (" ERROR]:", "generated an exception", "Could not pass event"))):
            raise ValueError(f"{phase}: lifecycle or spawn guard failed")
        records = json.loads((root / "world-copy" / (phase + "-wire.json")).read_text())
        check_wire.verify_replies(records, log, "SpawnGuardProbe", phase, "spawn", "26.4.1")


if __name__ == "__main__":
    os.umask(0o077)
    parser = argparse.ArgumentParser(description=__doc__)
    for name in ("server", "mojang", "eula", "libraries", "out"):
        parser.add_argument(name, type=Path)
    args = parser.parse_args()
    args.out.mkdir(mode=0o700)
    classes = args.out / "classes"
    cp = os.pathsep.join(map(str, sorted(args.libraries.rglob("*.jar"))))
    subprocess.run(["javac", "-proc:none", "--release", "25", "-cp", cp, "-d", classes,
                    HERE / "SpawnGuardProbe.java"], check=True)
    (classes / "plugin.yml").write_text("name: SpawnGuardProbe\nversion: '1'\nmain: lab.SpawnGuardProbe\n"
                                        "api-version: '26.4.1'\ncommands:\n  wireprobe: {}\n")
    jar = args.out / "SpawnGuardProbe.jar"
    subprocess.run(["jar", "--create", "--file", jar, "--date=2026-01-01T00:00:00Z", "-C", classes, "."], check=True)
    args.jars, args.profiles = [jar], args.out / "profiles.properties"
    args.profiles.write_text("admission.default=strict\nSpawnGuardProbe=owner-timers:" + fingerprint(jar) + "\n")
    args.region, args.players, args.delay = True, True, 0
    args.out = args.out / "run"
    boot.main(args, runner=partial(check_wire.run, mode="spawn", version="26.4.1"))
    check(args.out)
    print("PASS global refusal, remote refusal and owner-local spawns")
