"""Run stock ResourcePackManager 2.4.6 on Canvas 26.4.1 with two clients in distant regions.

The plugin prepares its pack on async tasks and publishes with runTask. Before the reviewed
handoff its startup failed on the first progress update. No compatibility config is
written here. The exact jar must start, mix a pack, serve it from its own HTTP server, survive
reloads from the console and from a player's region, retry a failed download, and do all of it
again after a restart. The changelog notice must stay refused. Remote hosting, Geyser and
integrations with other plugins are not covered.
"""
import argparse
import json
import os
from pathlib import Path
import subprocess
from zipfile import ZIP_DEFLATED, ZipFile

import boot

HERE = Path(__file__).resolve().parent
SHA = "169134e92a76aa28b0cb3e1875ef1352ee2f7a28132ee2c9347d5ba446dd4be1"
NAME = "ResourcePackManager"
NOTICE = ("[SugarcaneLegacy] ResourcePackManager 2.4.6 changelog notices are turned off on Canvas because they edit data"
          " that player regions also use. Resource packs are not affected. You can ignore this message.")


def write_pack(path):
    path.parent.mkdir(parents=True)
    with ZipFile(path, "w", ZIP_DEFLATED) as pack:
        pack.writestr("pack.mcmeta", json.dumps({"pack": {
            "description": "Synthetic lab pack", "min_format": 104, "max_format": 104, "pack_format": 104}}))
        pack.writestr("assets/lab/lang/en_us.json", '{"lab.synthetic":"Synthetic"}')


def run(root, phase, jars, delay, players):
    if phase == "first":
        write_pack(root / "plugins" / NAME / "mixer/lab.zip")
        (root / "plugins" / NAME / "config.yml").write_text(
            "autoHost: true\nselfHostForce: true\nselfHostExternalHost: 127.0.0.1\nselfHostPort: 25599\n"
            "geyserExtensionAutoInstall: false\nbedrockConversionEnabled: false\nverboseLogging: true\n")
    java = ["-Xmx1500M" if s.startswith("-Xmx") else "-XX:ActiveProcessorCount=4" if "ActiveProcessorCount" in s
            else s for s in boot.JAVA]
    cmd = boot.BOX[:-1] + ["--hostname", "localhost", boot.BOX[-1], root, "/lab", "--chdir", "/lab",
                           "--ro-bind", HERE / "stock_players.py", "/test/stock_players.py",
                           "--ro-bind", HERE.parent / "region-tests/client.py", "/test/client.py",
                           "--ro-bind", HERE / "rspm_players.py", "/test/players.py",
                           "python3", "-Bu", "/test/players.py", phase] + java
    log = root.parent / (phase + ".log")
    with log.open("xb") as stream:
        result = subprocess.run(cmd, stdout=stream, stderr=subprocess.STDOUT, timeout=300)
    return boot.summarize(log, result.returncode, jars)


def check(folder):
    report = json.loads((folder / "result.json").read_text())
    if report["profiles"] or report["players"] != 2 or report["network"] != "isolated":
        raise ValueError("Expected an unconfigured server with two isolated clients")
    for phase in ("first", "restart"):
        state = report[phase]
        log = (folder / (phase + ".log")).read_text(errors="replace")
        if not state["ready"] or not state["stopped"] or state["exit"] or state["workers"] != 4 or state["unsafe_diagnostics"]:
            raise ValueError("Unexpected server state on " + phase)
        # Each reload prints the plugin's own shutdown banner, which is not a Bukkit disable. Its changelog notice
        # is refused by design and explained once per initialization. Anything else must look like a clean run.
        expected = {"banner": f"[{NAME}] Disabling {NAME}", "notice": f"[{NAME}] Could not apply fetched changelogs: {NOTICE}"}
        kept, seen = [], dict.fromkeys(expected, 0)
        for line in log.splitlines():
            kind = "banner" if line.endswith(expected["banner"]) else "notice" if line.endswith(expected["notice"]) else None
            if kind:
                seen[kind] += 1
            else:
                kept.append(line)
        log = "\n".join(kept)
        row = boot.assess(log, report["plugins"][0])
        if row["status"] != "started" or row["owner_denied"] or not row["disabled_at_stop"] or seen != dict(banner=3, notice=3):
            raise ValueError(f"Lifecycle failure on {phase}: {row} {seen}")
        # Startup, then one completed initialization per reload.
        if log.count("ResourcePackManager fully initialized!") != 3:
            raise ValueError("Expected three completed initializations on " + phase)
        if log.count("Uploading latest log...") != 1 or log.count("Failed to upload log!") != 1:
            raise ValueError("The log upload result never reached its sender on " + phase)
        faults = [k for k in ("[SugarcaneLegacy] ResourcePackManager", "Could not apply fetched changelogs", "generated an exception", "Could not pass event",
                              "Unhandled exception", "missing owner", "did not stop within") if k in log]
        if faults:
            raise ValueError(f"Unexpected diagnostics on {phase}: {faults}")
        sample = json.loads((folder / "world-copy" / (phase + "-rspm.json")).read_text())
        steps = sample["steps"]
        if sample["connected"] != [True, True] or steps["rejoin"] != ["rejected", "loaded"] or steps["bystander"]:
            raise ValueError(f"Unexpected retry or disconnect on {phase}: {steps}")
        for step in ("join", "console_reload", "player_reload"):
            if min(steps[step]) < 1:
                raise ValueError(f"A player missed the pack at {step} on {phase}: {steps}")
        sends = [s for player in sample["sends"].values() for s in player]
        if len({s["id"] for s in sends}) != 1 or not all(s["match"] for s in sends if s["result"] == "loaded"):
            raise ValueError("A client received a different pack than announced")
        if abs(sample["positions"][0][0] - sample["positions"][1][0]) < 8000:
            raise ValueError("The clients shared a region")
        print(phase, json.dumps(steps), flush=True)


if __name__ == "__main__":
    os.umask(0o077)
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    for name in ("server", "mojang", "eula", "out", "plugin"):
        parser.add_argument(name, type=lambda value: Path(value).resolve())
    args = parser.parse_args()
    if boot.digest(args.plugin) != SHA:
        parser.error("Expected the stock ResourcePackManager 2.4.6 jar")
    args.jars = [args.plugin]
    args.region, args.players, args.delay, args.profiles, args.auto = True, True, 0, None, True
    boot.main(args, runner=run)
    check(args.out)
    print("PASS pack startup, delivery, reload, retry and restart")
