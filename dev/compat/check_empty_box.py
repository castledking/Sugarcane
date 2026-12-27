"""Check that an empty block box needs no region, and that every other box still does."""
import argparse
import os
from pathlib import Path
import subprocess

import boot

HERE = Path(__file__).resolve().parent


def check(root):
    for phase in ("first", "restart"):
        log = (root / (phase + ".log")).read_text()
        for side in ("away", "origin"):
            if log.count(f"[EmptyBoxProbe] EMPTYBOX {side} ok") != 1:
                raise ValueError(f"{phase}: the {side} check did not pass")
        # The one refusal the probe provokes is caught, but its diagnostic is still logged.
        if log.count("Thread failed main thread check: Cannot getEntities asynchronously") != 1:
            raise ValueError(f"{phase}: expected exactly one refused read")


if __name__ == "__main__":
    os.umask(0o077)
    parser = argparse.ArgumentParser(description=__doc__)
    for name in ("server", "mojang", "eula", "libraries", "out"):
        parser.add_argument(name, type=lambda s: Path(s).resolve())
    args = parser.parse_args()
    args.out.mkdir(mode=0o700)
    classes = args.out / "classes"
    cp = os.pathsep.join(map(str, sorted(args.libraries.rglob("*.jar"))))
    subprocess.run(["javac", "-proc:none", "--release", "25", "-cp", cp, "-d", classes,
                    HERE / "EmptyBoxProbe.java"], check=True)
    (classes / "plugin.yml").write_text("name: EmptyBoxProbe\nversion: '1'\nmain: lab.EmptyBoxProbe\n"
                                        "api-version: '26.4'\nfolia-supported: true\n")
    jar = args.out / "EmptyBoxProbe.jar"
    subprocess.run(["jar", "--create", "--file", jar, "--date=2026-01-01T00:00:00Z", "-C", classes, "."], check=True)
    args.jars, args.profiles, args.region, args.players, args.delay = [jar], None, True, False, 6
    args.out = args.out / "run"
    boot.main(args)
    check(args.out)
    print("PASS empty boxes answer anywhere, real boxes keep their owner")
