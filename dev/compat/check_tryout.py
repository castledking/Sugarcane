"""Use plugins from the FlameMC list the way their players would, with two clients in separate regions and a restart.

tryouts.json has the steps for each plugin and what must happen, in order. The expectations match lines from the
clients (what they heard and saw), from a native probe that reads items, blocks, entities and balances on the
region that owns them, and from the console. "errors" and "stopped" name plugins that report a problem on purpose. Name the plugin, then give its jar and its dependencies. The jars come from their authors
and run in drop-in mode with no compatibility profile. The test server has no network, so --cached gives a folder
to put over the new server folder, with the libraries a plugin would download (libraries/ or plugins/NAME/libs/).
"""
import argparse
import functools
import hashlib
import json
import os
from pathlib import Path
import re
import shutil
import subprocess

import boot

HERE = Path(__file__).resolve().parent


def run(root, phase, jars, delay, players, plan=None, cached=()):
    if phase == "first":
        for folder in cached:
            shutil.copytree(folder, root, dirs_exist_ok=True)
        for name, text in plan.get("files", {}).items():
            (root / name).parent.mkdir(parents=True, exist_ok=True)
            (root / name).write_text(text if isinstance(text, str) else "\n".join(text) + "\n")
        (root / "steps.json").write_text(json.dumps(plan))
    java = ["-Xmx1700M" if s.startswith("-Xmx") else "-XX:ActiveProcessorCount=4" if "ActiveProcessorCount" in s
            else s for s in boot.JAVA]
    cmd = boot.BOX[:-1] + ["--hostname", "localhost", boot.BOX[-1], root, "/lab", "--chdir", "/lab"]
    for source, name in ((HERE / "stock_players.py", "stock_players.py"), (HERE.parent / "region-tests/client.py", "client.py"),
                         (HERE / "flame_players.py", "flame_players.py"), (HERE / "tryout_players.py", "players.py")):
        cmd += ["--ro-bind", source, "/test/" + name]
    log = root.parent / (phase + ".log")
    with log.open("xb") as stream:
        result = subprocess.run(cmd + ["python3", "-Bu", "/test/players.py", phase] + java, stdout=stream,
                                stderr=subprocess.STDOUT, timeout=220)
    return boot.summarize(log, result.returncode, jars)


def problems(plan, phase, log, state, names):
    """Every expectation has to match on a line after the one before it. A list may match in any order."""
    bad = []
    lines = [re.sub(r"^TRY |^.*\bFLAME ", "", line) for line in log.splitlines()]
    at = 0
    for wanted in plan["want"][phase]:
        spots = [at]
        for word in [wanted] if isinstance(wanted, str) else wanted:
            found = next((i for i in range(at, len(lines)) if re.search(word, lines[i])), None)
            if found is None:
                bad.append("missing: " + word)
            else:
                spots.append(found + 1)
        at = max(spots)
    bad += ["should not happen: " + line for line in lines for word in plan.get("never", ()) if re.search(word, line)]
    if "connected True" not in lines:
        bad.append("a client was disconnected")
    known = plan.get("known", [])
    for line in log.splitlines():
        if re.search(r"\[SugarcaneLegacy\] .* denied|Thread failed main thread check|is not owned by", line) and not any(re.search(k, line) for k in known):
            bad.append("refused: " + line[:300])
    for name in names:
        row = state["jar_results"][name]
        allowed = {"started-with-errors": "errors", "failed-or-disabled": "stopped"}.get(row["status"])
        if row["status"] != "started" and name not in plan.get(allowed, ()):
            bad.append(f"{name}: {json.dumps(row)[:600]}")
    if not state["ready"] or not state["stopped"] or state["exit"] or state["workers"] != 4 or state["unsafe_diagnostics"] > plan.get("unsafe", 0):
        bad.append("unexpected server state: " + json.dumps({k: v for k, v in state.items() if k != "jar_results"}))
    return bad


if __name__ == "__main__":
    os.umask(0o077)
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    for name in ("server", "mojang", "eula", "libraries", "out", "vault"):
        parser.add_argument(name, type=lambda value: Path(value).resolve())
    parser.add_argument("--cached", action="append", default=[], type=lambda value: Path(value).resolve())
    parser.add_argument("--stock", action="store_true", help="The server is plain Paper")
    parser.add_argument("plugin")
    parser.add_argument("jars", nargs="+", type=lambda value: Path(value).resolve())
    args = parser.parse_args()
    plan = json.loads((HERE / "tryouts.json").read_text())[args.plugin]
    args.out.mkdir(mode=0o700)
    classes, probe = args.out / "classes", args.out / "FlameProbe.jar"
    cp = os.pathsep.join([*map(str, sorted(args.libraries.rglob("*.jar"))), str(args.vault)])
    subprocess.run(["javac", "-proc:none", "-nowarn", "--release", "25", "-cp", cp, "-d", classes, HERE / "FlameProbe.java"], check=True)
    (classes / "plugin.yml").write_text("name: FlameProbe\nversion: '1'\nmain: lab.FlameProbe\napi-version: '26.4'\n"
                                        "folia-supported: true\nsoftdepend: [Vault]\nload: STARTUP\n"
                                        "commands: {flameprobe: {permission: flameprobe.use}}\n"
                                        "permissions: {flameprobe.use: {default: op}}\n")
    subprocess.run(["jar", "--create", "--file", probe, "--date=2026-01-01T00:00:00Z", "-C", classes, "."], check=True)
    main = args.jars[0]
    names = [boot.describe(jar)["name"] for jar in args.jars]
    args.jars.append(probe)
    args.region, args.players, args.delay, args.profiles, args.auto = not args.stock, True, 0, None, True
    args.out = args.out / "run"
    boot.main(args, runner=functools.partial(run, plan=plan, cached=args.cached), player_version=plan.get("minecraft", "26.4.1"))
    report = json.loads((args.out / "result.json").read_text())
    failed = False
    for phase in ("first", "restart"):
        for problem in problems(plan, phase, (args.out / (phase + ".log")).read_text(errors="replace"), report[phase], names):
            failed = True
            print("PROBLEM", phase, problem)
    print("FAIL" if failed else "PASS", args.plugin, boot.describe(main)["version"], hashlib.sha256(main.read_bytes()).hexdigest())
    raise SystemExit(failed)
