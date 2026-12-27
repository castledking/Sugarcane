"""Verify PlaceholderAPI 2.12.3 cleanly on Canvas 26.4.1 with its own
supported offline configuration (cloud features off) and a test expansion
resolved by two players 8192 blocks apart, on both boots.

Prior evidence classified PAPI as Errors solely because its anti-malware
hash-list download cannot run in network isolation. That fetch is the
plugin's own optional cloud feature; disabling it by config here must not
be read as modifying the pinned JAR, which is digest-checked unchanged.
"""
import argparse
import json
import os
from pathlib import Path
import subprocess
from zipfile import ZipFile

import boot

HERE = Path(__file__).resolve().parent
PAPI_SHA = "fde03259f5af6938f3c33eeb4d814000a1adabf1d2304ce14970be81f609a437"
DESCRIPTOR = """name: PapiProbe
version: '1.0'
main: lab.PapiProbe
api-version: '1.21'
folia-supported: true
depend: [PlaceholderAPI]
"""


def run(root, phase, jars, delay, players):
    if phase == "first":
        target = root / "plugins/PlaceholderAPI/config.yml"
        target.parent.mkdir()
        papi = next(p for p in (root / "plugins").glob("*.jar") if boot.digest(p) == PAPI_SHA)
        with ZipFile(papi) as jar:
            config = jar.read("config.yml")
        for key, value in [(b"check_updates: true", b"check_updates: false"),
                           (b"cloud_enabled: true", b"cloud_enabled: false"),
                           (b"detect_malicious_expansions: true", b"detect_malicious_expansions: false")]:
            if config.count(key) != 1:
                raise ValueError("Unexpected PlaceholderAPI defaults")
            config = config.replace(key, value)
        target.write_bytes(config)
    cmd = boot.BOX[:-1] + ["--hostname", "localhost", boot.BOX[-1], root, "/lab", "--chdir", "/lab",
                           "--ro-bind", HERE / "stock_players.py", "/test/stock_players.py",
                           "--ro-bind", HERE.parent / "region-tests/client.py", "/test/client.py",
                           "--ro-bind", HERE / "papi_players.py", "/test/players.py",
                           "python3", "-Bu", "/test/players.py", phase] + boot.JAVA
    log = root.parent / (phase + ".log")
    with log.open("xb") as stream:
        result = subprocess.run(cmd, stdout=stream, stderr=subprocess.STDOUT, timeout=220)
    return boot.summarize(log, result.returncode, jars)


def verify_actions(sample):
    replies = sample["replies"]

    def texts(key):
        return [text for _, text in replies[key]]

    expect = {"self_a": "FieldTest", "other_a": "RidgeTest", "self_b": "RidgeTest",
              "other_b": "FieldTest", "ping_a": "pong"}
    for key, want in expect.items():
        joined = " | ".join(texts(key))
        if want not in joined or "%probe_" in joined:
            raise ValueError(f"Unresolved or wrong placeholder in {key}: {joined[:200]}")
    for index, client in enumerate(sample["clients"]):
        if not client["connected"] or client["position"] != [4104.5 + 8192 * index, -60, 8.5]:
            raise ValueError("Disconnected or wrong destination")


def check(folder, probe_sha):
    report = json.loads((folder / "result.json").read_text())
    pins = {"PlaceholderAPI": PAPI_SHA, "PapiProbe": probe_sha}
    if (report["minecraft"] != "26.4.1" or report["network"] != "isolated" or report["players"] != 2
            or {j["name"]: j["sha256"] for j in report["plugins"]} != pins):
        raise ValueError("Wrong test inputs")
    for phase in ("first", "restart"):
        state = report[phase]
        log = (folder / (phase + ".log")).read_text()
        if (not state["ready"] or not state["stopped"] or state["exit"] or state["workers"] != 4
                or state["unsafe_diagnostics"] or "Failed to download" in log
                or any(s in log for s in ("denied (", "Could not pass event", "generated an exception"))
                or log.count("PAPIPROBE_READY") != 1):
            raise ValueError("Unexpected log or lifecycle error on " + phase)
        for name in pins:
            row = state["jar_results"][name]
            if (row["status"] != "started" or row["plugin_errors"] != 0
                    or not row["disabled_at_stop"] or row["event_or_task_error"] or row["owner_denied"]):
                raise ValueError("Plugin error in " + name)
        verify_actions(json.loads((folder / "world-copy" / (phase + "-papi.json")).read_text()))


if __name__ == "__main__":
    os.umask(0o077)
    parser = argparse.ArgumentParser(description=__doc__)
    for name in ("server", "mojang", "eula", "libraries", "out", "papi"):
        parser.add_argument(name, type=Path)
    args = parser.parse_args()
    if boot.digest(args.papi) != PAPI_SHA or boot.digest(args.mojang) != boot.MC["26.4.1"]:
        parser.error("Expected pinned PlaceholderAPI 2.12.3 and Minecraft 26.4.1")
    args.out.mkdir(mode=0o700)
    classes = args.out / "classes"
    classpath = os.pathsep.join([str(args.papi.resolve())] + list(map(str, sorted(args.libraries.rglob("*.jar")))))
    subprocess.run(["javac", "-proc:none", "--release", "25", "-cp", classpath, "-d", classes,
                    HERE / "PapiProbe.java"], check=True)
    (classes / "plugin.yml").write_text(DESCRIPTOR)
    probe = args.out / "PapiProbe.jar"
    subprocess.run(["jar", "--create", "--file", probe, "--date=2026-01-01T00:00:00Z",
                    "-C", classes, "."], check=True)
    probe_sha = boot.digest(probe)
    args.jars, args.profiles = [args.papi.resolve(), probe], None
    args.out = args.out / "run"
    args.region, args.players, args.delay = True, True, 0
    boot.main(args, runner=run)
    check(args.out, probe_sha)
    print("PASS papi")
