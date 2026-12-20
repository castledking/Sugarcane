"""Verify ViaVersion + matching ViaBackwards or PacketEvents or GrimAC on 26.3 or 26.4.1 with two loopback clients."""
import argparse
from functools import partial
import json
import os
from pathlib import Path
import subprocess

import boot

HERE = Path(__file__).resolve().parent
TOOLS = Path(boot.__file__).resolve().parent
PINS = {
    # ViaVersion 5.12.3-SNAPSHOT, ViaBackwards 5.12.3 and PacketEvents 2.14.0
    ('26.3', 'via'): {
        'ViaVersion': 'ac2c9e9b4bb79b0fc33842bf3d1ff592f21073e682b9d09548cb61a84ef8cb54',
        'ViaBackwards': 'e1352dd090d6895c293b88da0b4903041c2a9267fd4190a54f5dc2b90139158e',
    },
    ('26.3', 'packet'): {'packetevents': '060087c58ec268eae7dd0eb1f17ac3bea1eaadda1693414141ff64e506091bd7'},
    ('26.3', 'grim'): {'GrimAC': '3ac71c0b6ef8ab586c1dd3ab4c0b3254394ef39d048e4985efb2898b9fef628c'},
    # ViaVersion + ViaBackwards 5.13.2 and PacketEvents 2.15.2+4c03c4a6-SNAPSHOT
    ('26.4.1', 'via'): {
        'ViaVersion': '76868b1f77c0dfafe844120ff8048e26f899b21e3e8e1653111e4ffdff7cf67e',
        'ViaBackwards': '160582b694ceb3353bcaec726bab11570c52b5349e5dec457f2ce8263c00dc85',
    },
    ('26.4.1', 'packet'): {'packetevents': '2aa9bb2eeac3b1a00ffc90b46f2c26bf1c08a39f64d84dc0186fe7180b5a3ab7'},
}
PROTOCOLS = {'26.3': (776, 777), '26.4.1': (777, 779)}


def run(root, phase, jars, delay, players, *, mode, version):
    if mode == 'grim' and phase == 'first':
        cfg = root / "plugins/GrimAC/config.yml"
        cfg.parent.mkdir(parents=True, exist_ok=True)
        cfg.write_text("config-version: 11\ncheck-for-updates: false\n")
    cmd = boot.BOX[:-1] + ["--hostname", "localhost", boot.BOX[-1], root, "/lab", "--chdir", "/lab",
                           "--ro-bind", TOOLS / "stock_players.py", "/test/stock_players.py",
                           "--ro-bind", HERE.parent / "region-tests/client.py", "/test/client.py",
                           "--ro-bind", HERE / "wire_players.py", "/test/players.py",
                           "python3", "-Bu", "/test/players.py", f"{mode}-{phase}-{version}"] + boot.JAVA
    log = root.parent / (phase + ".log")
    with log.open("xb") as stream:
        result = subprocess.run(cmd, stdout=stream, stderr=subprocess.STDOUT, timeout=180)
    return boot.summarize(log, result.returncode, jars)


def check(root, mode):
    report = json.loads((root / "result.json").read_text())
    probe = mode.capitalize() + "Probe"
    jars = {p["name"]: p["sha256"] for p in report["plugins"]}
    version = report["minecraft"]
    if (len(jars) != len(report["plugins"]) or not jars.pop(probe, None) or jars != PINS.get((version, mode))
            or report["network"] != "isolated" or report["players"] != 2 or report["profiles"]):
        raise ValueError("Wrong test inputs")
    if json.loads((root / "world-copy/ops.json").read_text()) != []:
        raise ValueError("Unexpected operator")
    for phase in ("first", "restart"):
        log = (root / (phase + ".log")).read_text()
        state = report[phase]
        if (not state["ready"] or not state["stopped"] or state["exit"] or state["unsafe_diagnostics"]
                or state["workers"] != 4 or any(s in log for s in (" ERROR]:", "Could not pass event",
                                                                 "generated an exception", "denied ("))):
            raise ValueError("Lifecycle or ownership error during " + phase)
        if mode == "packet" and log.count("[PacketProbe] MATCHED 4") != 1:
            raise ValueError("Packet listener observed wrong count")
        for name in [*jars, probe]:
            row = state["jar_results"][name]
            if row["status"] != "started" or not row["disabled_at_stop"] or row["event_or_task_error"] or row["owner_denied"]:
                raise ValueError("Plugin error in " + name)
        records = json.loads((root / 'world-copy' / (phase + '-wire.json')).read_text())
        verify_replies(records, log, probe, phase, mode, version)


def verify_replies(records, log, probe, phase, mode, version):
    old, native = PROTOCOLS[version]
    if len(records) != 2:
        raise ValueError("Missing a client")
    for i, (name, protocol, x) in enumerate([('FieldTest', old if mode == 'via' else native, 4104.5),
                                             ('RidgeTest', native, 12296.5)]):
        r = records[i]
        if (r['name'] != name or r['protocol'] != protocol or not r['online']
                or r['pos'] != [x, -60, 8.5] or len(r['replies']) != 2):
            raise ValueError("Disconnected client, wrong owner coordinates or reply count")
        for step in (1, 2):
            detail = {'grim': 'registered', 'spawn': 'local-only'}.get(mode, f'{protocol} {native}')
            message = f'SCWIRE {name} {phase}{step} {detail}'
            if (log.count(f'[{probe}] {message}') != 1
                    or bytes.fromhex(r['replies'][step-1]).count(message.encode()) != 1):
                raise ValueError("Missing, duplicate or wrong-protocol reply for " + name)


def main():
    os.umask(0o077)
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("mode", choices=("via", "packet", "grim"))
    for key in ("server", "mojang", "eula", "libraries", "out"):
        parser.add_argument(key, type=Path)
    parser.add_argument("jars", nargs="+", type=Path)
    args = parser.parse_args()
    minecraft = boot.digest(args.mojang)
    version = next((v for v in PROTOCOLS if boot.MC[v] == minecraft), None)
    if version is None:
        parser.error("Only Minecraft 26.3 and 26.4.1 are supported")
    if (version, args.mode) not in PINS:
        parser.error("No pinned fixture for this Minecraft version and plugin")
    pins = PINS[version, args.mode]
    if len(args.jars) != len(pins) or {boot.describe(p)["name"]: boot.digest(p) for p in args.jars} != pins:
        parser.error("Unexpected plugin JARs")
    args.out.mkdir(mode=0o700)
    classes = args.out / 'classes'
    probe = args.mode.capitalize() + 'Probe'
    cp = os.pathsep.join(map(str, [*args.jars, *sorted(args.libraries.rglob("*.jar"))]))
    subprocess.run(["javac", "-proc:none", "--release", "25", "-cp", cp, "-d", classes,
                    HERE / (probe + ".java")], check=True)
    (classes / "plugin.yml").write_text(f"name: {probe}\nversion: '1'\nmain: lab.{probe}\napi-version: '{version}'\n"
                                        f"folia-supported: true\ndepend: [{', '.join(pins)}]\n"
                                        "commands:\n  wireprobe: {}\n")
    jar = args.out / (probe + ".jar")
    subprocess.run(["jar", "--create", "--file", jar, "--date=2026-01-01T00:00:00Z", "-C", classes, "."], check=True)
    args.jars.append(jar)
    args.region, args.players, args.delay, args.profiles = True, True, 0, None
    args.out = args.out / "run"
    boot.main(args, runner=partial(run, mode=args.mode, version=version), player_version=version)
    check(args.out, args.mode)
    print("PASS", args.mode)


if __name__ == "__main__":
    main()
