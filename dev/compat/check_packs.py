"""Test Minepacks deposits and restart persistence on Canvas 26.3."""
import argparse
import json
import os
from pathlib import Path
import subprocess

from zipfile import ZipFile

import boot

HERE = Path(__file__).resolve().parent
SHA = "a59075d1a1c2e7740cd0ae8f8cab5606896152568153edf49994bddda28b16c8"


def run(root, phase, jars, delay, players):
    if phase == "first":
        with ZipFile(next(p for p in (root / "plugins").glob("*.jar") if boot.digest(p) == SHA)) as archive:
            cfg = archive.read("config.yml").decode()
        start = cfg.index("  AutoUpdate:")
        path = root / "plugins/Minepacks/config.yml"
        path.parent.mkdir(parents=True)
        path.write_text(cfg[:start] + cfg[start:].replace("Enabled: true", "Enabled: false", 1))
    cmd = boot.BOX[:-1] + ["--hostname", "localhost", boot.BOX[-1], root, "/lab", "--chdir", "/lab",
                           "--ro-bind", HERE / "stock_players.py", "/test/stock_players.py",
                           "--ro-bind", HERE.parent / "region-tests/client.py", "/test/client.py",
                           "--ro-bind", HERE / "pack_players.py", "/test/players.py",
                           "python3", "-Bu", "/test/players.py", phase] + boot.JAVA
    log = root.parent / (phase + ".log")
    with log.open("xb") as stream:
        result = subprocess.run(cmd, stdout=stream, stderr=subprocess.STDOUT, timeout=200)
    return boot.summarize(log, result.returncode, jars)


def check(folder):
    report = json.loads((folder / "result.json").read_text())
    jars = {p["name"]: p["sha256"] for p in report["plugins"]}
    if (not jars.pop("PackProbe", None) or jars != {"Minepacks": SHA} or report["minecraft"] != "26.3"
            or report["network"] != "isolated" or report["players"] != 2 or report["profiles"]):
        raise ValueError("Unexpected plugin or profile")
    for phase in ("first", "restart"):
        state = report[phase]
        log = (folder / (phase + ".log")).read_text()
        if (not state["ready"] or not state["stopped"] or state["exit"] or state["unsafe_diagnostics"]
                or state["workers"] != 4 or "ERROR]:" in log or log.count("[PackProbe] PACK ") != 4):
            raise ValueError("Unexpected error on " + phase)
        for name in ("Minepacks", "PackProbe"):
            row = state["jar_results"][name]
            if row["status"] != "started" or not row["disabled_at_stop"]:
                raise ValueError("Lifecycle failure in " + name)
        sample = json.loads((folder / "world-copy" / (phase + "-packs.json")).read_text())
        if (sample["windows"] != [[[1, 45], [1, 45]], [[2, 45], [2, 45]]]
                or sample["clients"] != [dict(connected=True, position=[x, -60, 8.5]) for x in (4104.5, 12296.5)]):
            raise ValueError("Expected two distinct backpack openings per player")
        for name, material in (("FieldTest", "EMERALD"), ("RidgeTest", "DIAMOND")):
            for cycle in (phase, "reopen"):
                if log.count(f"[PackProbe] PACK {name} {cycle} {material} 3") != 1:
                    raise ValueError("Missing or duplicated pack observation for " + name)


if __name__ == "__main__":
    os.umask(0o077)
    parser = argparse.ArgumentParser(description=__doc__)
    for name in ("server", "mojang", "eula", "libraries", "out", "minepacks"):
        parser.add_argument(name, type=Path)
    args = parser.parse_args()
    if boot.digest(args.minepacks) != SHA:
        parser.error("Expected Minepacks 2.5.9.1 Standalone")
    args.out = args.out.resolve()
    args.out.mkdir(mode=0o700)
    classes = args.out / "classes"
    cp = os.pathsep.join(map(str, sorted(args.libraries.rglob("*.jar"))))
    subprocess.run(["javac", "-proc:none", "--release", "25", "-cp", cp, "-d", classes, HERE / "PackProbe.java"], check=True)
    (classes / "plugin.yml").write_text("name: PackProbe\nversion: '1'\nmain: lab.PackProbe\napi-version: '26.3'\n"
                                         "folia-supported: true\ndepend: [Minepacks]\ncommands:\n  packprobe: {}\n")
    probe = args.out / "PackProbe.jar"
    subprocess.run(["jar", "--create", "--file", probe, "--date=2026-01-01T00:00:00Z", "-C", classes, "."], check=True)
    args.jars = [args.minepacks, probe]
    args.region, args.players, args.delay, args.profiles = True, True, 0, None
    args.out = args.out / "run"
    boot.main(args, runner=run, player_version="26.3")
    check(args.out)
    print("PASS Minepacks private deposits, reopen and restart on 26.3")
