"""Verify join scheduling, saved spawn arrival and a cross-region payment in an offline copy."""
import argparse
import json
import os
from pathlib import Path
import re
import shutil
import subprocess
import sys

import boot

HERE = Path(__file__).resolve().parent
PINS = {
    "Essentials": "bda4685105977fca2e209820a9f0ad24275bd103390a03236f38e59bfdac58e6",
    "EssentialsSpawn": "dd5377c4c921b9b67814209f4f6646ffbb959729003e721ec5e63c47c7c010b8",
    "PlayerPoints": "4b15ba1654463a3f7363dc3d9b7330d5675b800d55efe70631b32eed03669ac3",
}


def run(root, phase, jars, delay, players, libraries):
    if phase == "first":
        for src in libraries.rglob("*"):
            if src.suffix not in (".jar", ".pom", ".sha1") or not src.is_file() or src.is_symlink():
                continue
            dest = root / "libraries" / src.relative_to(libraries)
            dest.parent.mkdir(parents=True, exist_ok=True)
            shutil.copyfile(src, dest)
    cmd = boot.BOX + [root, "/lab", "--chdir", "/lab",
                      "--ro-bind", HERE / "stock_players.py", "/test/stock_players.py",
                      "--ro-bind", HERE.parent / "region-tests/client.py", "/test/client.py",
                      "--ro-bind", HERE / "spawn_players.py", "/test/players.py",
                      "python3", "-Bu", "/test/players.py", phase] + boot.JAVA
    log = root.parent / (phase + ".log")
    with log.open("xb") as stream:
        result = subprocess.run(cmd, stdout=stream, stderr=subprocess.STDOUT, timeout=175)
    return boot.summarize(log, result.returncode, jars)


def check(folder, paper=False):
    report = json.loads((folder / "result.json").read_text())
    if (report["minecraft"] != "26.4.1" or report["network"] != "isolated" or report["players"] != 2
            or {j["name"]: j["sha256"] for j in report["plugins"]} != PINS):
        raise ValueError("Unexpected inputs")
    for phase in ("first", "restart"):
        result = report[phase]
        log = (folder / (phase + ".log")).read_text()
        # Both controls log the core's unsupported-version banner. Keep it in the
        # raw ledger and reject all other lifecycle errors from these plugins.
        filtered = log.replace("[Essentials] You are running an unsupported server version!", "")
        if (not result["ready"] or not result["stopped"] or result["exit"] or result["unsafe_diagnostics"]
                or (not paper and result["workers"] != 4)
                or any(boot.assess(filtered, j)["status"] != "started" for j in report["plugins"])
                or re.search(r"Could not pass event|Thread failed main thread check|VerifyError|Command exception", log)):
            raise ValueError(f"{phase} lifecycle or callback failure")
        observed = json.loads((folder / "world-copy" / (phase + "-spawn.json")).read_text())
        if (observed["connected"] != [True, True] or observed["before"] != [[12296.5, -60, 8.5], [4104.5, -60, 8.5]]
                or not observed["arrival"] or observed["arrival"][-1] != [4104.5, -60, 8.5]
                or (phase == "first" and "Spawn location set" not in str(observed["set"]))):
            raise ValueError(f"{phase} missing cross-region spawn or incorrect final destination")
        if ("[PlayerPoints] FieldTest has 12 Points." not in log or "[PlayerPoints] RidgeTest has 5 Points." not in log
                or log.count("FieldTest issued server command: /points pay RidgeTest 5") != int(phase == "first")):
            raise ValueError(f"{phase} incorrect payment or persisted balances")


if __name__ == "__main__":
    from functools import partial
    os.umask(0o077)
    parser = argparse.ArgumentParser(description=__doc__)
    for arg in ("server", "mojang", "eula", "out", "libraries"):
        parser.add_argument(arg, type=Path)
    parser.add_argument("jars", type=Path, nargs=3)
    parser.add_argument("--paper", action="store_true")
    args = parser.parse_args()
    args.out = args.out.resolve()
    args.region, args.players, args.delay = not args.paper, True, 0
    builds = {boot.describe(p)["name"]: p for p in args.jars}
    if {k: boot.digest(p) for k, p in builds.items()} != PINS or not args.libraries.is_dir():
        parser.error("Provide the pinned EssentialsX, EssentialsXSpawn and PlayerPoints JARs and a local Maven cache")
    args.profiles = None
    if args.region:
        sys.path.insert(0, str(HERE.parent / "legacy"))
        from fingerprint import fingerprint
        args.profiles = args.out.with_suffix(".properties")
        with args.profiles.open("x") as profile:
            profile.write("admission.default=strict\n")
            for name in ("Essentials", "EssentialsSpawn"):
                profile.write(name + "=owner-and-async:" + fingerprint(builds[name]) + "\n")
    boot.main(args, runner=partial(run, libraries=args.libraries))
    check(args.out, args.paper)
    print("PASS", boot.digest(args.server))
