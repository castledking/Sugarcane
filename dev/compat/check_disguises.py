"""Exercise the LibsDisguises Folia tracker fix on Canvas 26.4.1 with two clients.

The reviewed 26.12.15 builds ship no v26_R4_Folia reflection manager, so
stock Folia startup fails before any disguise values load. This run uses no
compatibility config at all: the exact reviewed builds must enable, apply a
cow disguise through the vendor API, be seen disguised by a second player,
and clear again, on both boots. Packet-level self-view after long teleports
is out of scope here.
"""
import argparse
import os
from pathlib import Path
import subprocess

import boot

HERE = Path(__file__).resolve().parent
LAB = Path(boot.__file__).resolve().parent
NAME = "LibsDisguises"
JAR_SHA256 = {
    "dcaf173a7637e84e86ccec4a3a67f728f588120bde62ce91a51a669eb1f8644b",  # free b1860
    "3efcd58e71189191fa0d7e9aca5dd50e21f012b5597b89d4cd11494be2b45905",  # free b1858, which only names 26.4
    "420cfda05f1f4aee23bd0ecaa956c1523eba96bcc7b05ae5efe69c0b2f7f2f94",  # premium b1858
}
PACKET_SHA256 = {
    "2aa9bb2eeac3b1a00ffc90b46f2c26bf1c08a39f64d84dc0186fe7180b5a3ab7",
    "27624b7416e5ded48dcf3a96a219fea24ba2b9dbbc345bf0477c3aacc517b48c",  # SF's 2.15.2 build
}


def run(root, phase, jars, delay, players):
    flags = ["-Dlab.disguises=true", "-Dlab.restart=" + str(phase == "restart").lower()]
    java = [boot.JAVA[0], *flags, *boot.JAVA[1:]]
    java = ["-Xmx1250M" if s.startswith("-Xmx") else "-XX:ActiveProcessorCount=2" if "ActiveProcessorCount" in s
            else s for s in java]
    cmd = boot.BOX[:-1] + ["--hostname", "localhost", boot.BOX[-1], root, "/lab", "--chdir", "/lab",
                           "--ro-bind", LAB / "stock_players.py", "/test/stock_players.py",
                           "--ro-bind", LAB.parent / "region-tests/client.py", "/test/client.py",
                           "--ro-bind", HERE / "disguise_players.py", "/test/players.py",
                           "python3", "-Bu", "/test/players.py", phase] + java
    log_file = root.parent / (phase + ".log")
    with log_file.open("xb") as stream:
        completed = subprocess.run(cmd, stdout=stream, stderr=subprocess.STDOUT, timeout=200)
    result = boot.summarize(log_file, completed.returncode, jars)
    jars_result = result["jar_results"]
    names = {row["name"] for row in jars}
    log = (root.parent / (phase + ".log")).read_text(errors="replace")
    ordered = [log.find(marker) for marker in (
        "DISGUISELAB applied FieldTest disguised=true",
        "DISGUISELAB sees FieldTest as COW",
        "DISGUISELAB cleared FieldTest disguised=false",
        "DISGUISELAB sees FieldTest as none")]
    if (result["workers"] != 4 or not result["ready"] or not result["stopped"] or result["exit"] != 0
            or result["unsafe_diagnostics"]
            or jars_result[NAME]["status"] not in ("started", "started-with-errors")
            or jars_result["DisguiseLab"]["status"] != "started"
            or "Unable to load reflection manager" in log or "Trouble while making values" in log
            or "Thread failed main thread check" in log or "UnsupportedOperationException" in log
            or not (ordered[0] >= 0 and ordered == sorted(ordered))):
        raise RuntimeError(f"Unexpected {phase} disguise evidence; inspect {root.parent / (phase + '.log')}")
    return result


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    for name in ("server", "mojang", "eula", "libraries", "out", "plugin", "packetevents"):
        parser.add_argument(name, type=lambda value: Path(value).resolve())
    args = parser.parse_args()
    if boot.digest(args.plugin) not in JAR_SHA256 or boot.digest(args.packetevents) not in PACKET_SHA256:
        parser.error("Use the reviewed LibsDisguises 26.12.15 and packetevents archives")
    if boot.digest(args.mojang) != boot.MC["26.4.1"]:
        parser.error("Use Minecraft 26.4.1")
    os.umask(0o077)
    args.out.mkdir(mode=0o700, parents=True)
    classes = args.out / "classes"
    cp = os.pathsep.join([*map(str, sorted(args.libraries.rglob("*.jar"))), str(args.plugin)])
    subprocess.run(["javac", "-J-Xmx384M", "-proc:none", "--release", "25", "-cp", cp,
                    "-d", classes, HERE / "DisguiseLab.java"], check=True)
    (classes / "plugin.yml").write_text("name: DisguiseLab\nversion: '1'\nmain: lab.DisguiseLab\napi-version: '26.4'\n"
                                        "folia-supported: true\ndepend: [LibsDisguises, packetevents]\n"
                                        "commands:\n  disguiselab: {}\n")
    probe = args.out / "DisguiseLab.jar"
    subprocess.run(["jar", "--create", "--file", probe, "--date=2026-01-01T00:00:00Z", "-C", classes, "."], check=True)
    args.out = args.out / "run"
    args.region, args.players, args.delay, args.jars = True, True, 0, [args.packetevents, args.plugin, probe]
    args.profiles, args.auto = None, True
    boot.main(args, runner=run)


if __name__ == "__main__":
    main()
