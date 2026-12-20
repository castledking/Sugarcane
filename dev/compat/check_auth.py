"""Check default AuthMe dialogs and the WorldGuard server report on isolated Canvas 26.4.1."""
import argparse
from functools import partial
import json
import os
from pathlib import Path
import re
import secrets
import shutil
import subprocess

import yaml

import boot

HERE = Path(__file__).resolve().parent
PINS = json.loads((HERE / "auth.json").read_text())


def run(root, phase, jars, delay, players, *, cache, explicit):
    if phase == "first":
        if explicit:
            config = root / "plugins/AuthMe/config.yml"
            config.parent.mkdir()
            config.write_text("settings:\n    registration:\n        forceLoginAfterRegister: true\n")
        for name, expected in PINS["libraries"].items():
            path = Path(name)
            if path.is_absolute() or ".." in path.parts or path.suffix not in (".pom", ".jar"):
                raise ValueError("Invalid library path")
            dest = root / "libraries" / path
            dest.parent.mkdir(parents=True, exist_ok=True)
            shutil.copyfile(cache / path, dest)
            if boot.digest(dest) != expected:
                raise ValueError("Unexpected offline dependency " + name)
    if not players:
        # No client connects in this mode. Check the two proxy flags independently.
        key = "bungee-cord" if phase == "first" else "velocity"
        config = "_version: 32\nthreaded-regions:\n  threads: 4\nproxies:\n  " + key + ":\n    enabled: true\n"
        if key == "velocity":
            config += "    secret: '" + secrets.token_hex(32) + "'\n"
        (root / "config/paper-global.yml").write_text(config)
        return boot.boot(root, phase, jars, delay)
    cmd = boot.BOX + [root, "/lab", "--chdir", "/lab",
                      "--ro-bind", HERE / "stock_players.py", "/test/stock_players.py",
                      "--ro-bind", HERE.parent / "region-tests/client.py", "/test/client.py",
                      "--ro-bind", HERE / "auth_players.py", "/test/players.py",
                      "python3", "-Bu", "/test/players.py", phase] + (["--explicit"] if explicit else []) + boot.JAVA
    log = root.parent / (phase + ".log")
    with log.open("xb") as stream:
        result = subprocess.run(cmd, stdout=stream, stderr=subprocess.STDOUT, timeout=200)
    return boot.summarize(log, result.returncode, jars)


def verify_actions(sample, log, first, explicit=False):
    if sample.get("unknown") is True:
        raise ValueError("AuthMe reported the member account as unknown")
    action = "register" if first else "login"
    expected = dict(dialogs=["authme:prejoin-" + action + "/submit", "authme:prejoin-register/cancel"],
                    member=[["extra Probe-access-FieldTest-true text"], []], logged_out=[[], []],
                    connected=[True, True], unknown=False)
    if explicit and first:
        expected.pop("logged_out")
        expected["member"] = [[], []]
        if (sample != expected or "[AuthProbe] ACCESS" in log or re.search(r"\[AuthMe\] .* logged in", log)
                or log.count("[AuthMe] FieldTest registered") != 1
                or any(log.count(name + " issued server command: /checkaccess") != 1
                       for name in ("FieldTest", "RidgeTest"))):
            raise ValueError("Unexpected access before the required login")
        return
    if sample != expected:
        raise ValueError("Unexpected form, command response or disconnect")
    access = re.findall(r"\[AuthProbe\] ACCESS (.*)", log)
    if access != ["FieldTest authenticated=true"]:
        raise ValueError("Unexpected command execution")
    before, split, after = log.partition("[AuthMe] FieldTest logged out")
    if (not split or "[AuthProbe] ACCESS" not in before or "[AuthMe] RidgeTest logged in" in log
            or before.count("[AuthMe] FieldTest logged in") != 1 or "[AuthMe] FieldTest logged in" in after
            or "[AuthMe] FieldTest logged out" in after
            or log.count("[AuthMe] FieldTest registered") != int(first)):
        raise ValueError("Unexpected authentication sequence")
    for name in ("FieldTest", "RidgeTest"):
        attempt = name + " issued server command: /checkaccess"
        if before.count(attempt) != 1 or after.count(attempt) != 1:
            raise ValueError("Missing or duplicate command attempt")


def check(folder, flags=False, explicit=False):
    report = json.loads((folder / "result.json").read_text())
    jars = {p["name"]: p["sha256"] for p in report["plugins"]}
    if (not jars.pop("AuthProbe", None) or jars != PINS["plugins"] or report["minecraft"] != "26.4.1"
            or report["network"] != "isolated" or report["players"] != (0 if flags else 2) or report["profiles"]):
        raise ValueError("Unexpected plugin, environment or profile")
    config = yaml.safe_load((folder / "world-copy/plugins/AuthMe/config.yml").read_text())
    if config["settings"]["registration"]["forceLoginAfterRegister"] is not explicit:
        raise ValueError("Unexpected sign-in policy")
    if config["DataSource"]["caching"] is not True or config["settings"]["useAsyncTasks"] is not True:
        raise ValueError("Default asynchronous authentication and caching required")
    for phase in ("first", "restart"):
        state = report[phase]
        log = (folder / (phase + ".log")).read_text()
        if (not state["ready"] or not state["stopped"] or state["exit"] or state["unsafe_diagnostics"]
                or state["workers"] != 4 or "Could not pass event" in log or "NoSuchMethodError" in log
                or "Command exception:" in log or "GOING TO SHUT DOWN" in log
                or "[AuthMe] AuthMe 6.0.1 build n.2770 successfully enabled!" not in log):
            raise ValueError("Startup, event or shutdown error")
        for name in [*jars, "AuthProbe"]:
            row = state["jar_results"][name]
            if (row["status"] != "started" or row["plugin_errors"] or not row["disabled_at_stop"]
                    or row["event_or_task_error"] or row["owner_denied"]):
                raise ValueError("Plugin error in " + name)
        for proxy, enabled in (("BungeeCord", flags and phase == "first"), ("Velocity", flags and phase == "restart")):
            values = re.findall(r"\[AuthProbe\] REPORT " + proxy + r" support\?: (.*)", log)
            if values != [str(enabled).lower()]:
                raise ValueError("Unexpected proxy report for " + proxy)
        if not flags:
            sample = json.loads((folder / "world-copy" / (phase + "-access.json")).read_text())
            verify_actions(sample, log, phase == "first", explicit)


if __name__ == "__main__":
    os.umask(0o077)
    parser = argparse.ArgumentParser(description=__doc__)
    for name in ("server", "mojang", "eula", "libraries", "cache", "out"):
        parser.add_argument(name, type=Path)
    parser.add_argument("jars", nargs=len(PINS["plugins"]), type=Path)
    mode = parser.add_mutually_exclusive_group()
    mode.add_argument("--explicit", action="store_true", help="Require sign-in after registration")
    mode.add_argument("--flags", action="store_true", help="Check each proxy setting without players")
    args = parser.parse_args()
    if {boot.describe(p)["name"]: boot.digest(p) for p in args.jars} != PINS["plugins"]:
        parser.error("Supply the exact four builds listed in auth.json")
    args.out = args.out.resolve()
    args.out.mkdir(mode=0o700)
    classes = args.out / "classes"
    cp = os.pathsep.join(map(str, [*args.jars, *sorted(args.libraries.rglob("*.jar"))]))
    subprocess.run(["javac", "-proc:none", "--release", "25", "-cp", cp, "-d", classes, HERE / "AuthProbe.java"], check=True)
    (classes / "plugin.yml").write_text("name: AuthProbe\nversion: '1'\nmain: lab.AuthProbe\napi-version: '26.4.1'\n"
                                        "folia-supported: true\ndepend: [WorldEdit, WorldGuard, AuthMe]\ncommands:\n  checkaccess: {}\n")
    probe = args.out / "AuthProbe.jar"
    subprocess.run(["jar", "--create", "--file", probe, "--date=2026-01-01T00:00:00Z", "-C", classes, "."], check=True)
    args.jars.append(probe)
    args.region, args.players, args.delay, args.profiles = True, not args.flags, 3, None
    args.out = args.out / "run"
    boot.BOX = boot.BOX[:-1] + ["--hostname", "localhost", boot.BOX[-1]]
    try:
        boot.main(args, runner=partial(run, cache=args.cache, explicit=args.explicit))
    finally:
        (args.out / "world-copy/local-test-input").unlink(missing_ok=True)
    check(args.out, args.flags, args.explicit)
    print("PASS", "proxy flags" if args.flags else "AuthMe dialogs, logout and guest restrictions")
