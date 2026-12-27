"""Check which players have which entity and which dot in the locator bar, while a crowd of bots walks, stands or travels.

Every tick, a plugin compares the server with the plain rules for each pair of players, and it keeps hiding players,
changing their ranges, moving them to other regions and so on. See PairsProbe.java.
"""
import argparse
import os
from pathlib import Path
import re
import subprocess
import sys

HERE = Path(__file__).resolve().parent


def main():
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("eula", type=Path)
    parser.add_argument("out", type=lambda p: Path(p).resolve(), help="new folder for the results")
    parser.add_argument("server", type=lambda p: Path(p).resolve(), help="a server folder prepared with -Dpaperclip.patchonly=true")
    parser.add_argument("--bots", type=int, default=100)
    parser.add_argument("--seconds", type=int, default=30, help="for each scene")
    parser.add_argument("--quiet", action="store_true", help="only the bots move, and the plugin changes nothing")
    parser.add_argument("--travel", type=Path, metavar="WORLD", help="fly across this world instead, see crowd.py")
    args = parser.parse_args()
    args.out.mkdir()
    classes, files = args.out / "classes", args.out / "files/plugins"
    files.mkdir(parents=True)
    env = {k: v for k, v in os.environ.items() if k != "JAVA_TOOL_OPTIONS"}
    jars = [*args.server.rglob("libraries/**/*.jar"), *args.server.glob("versions/*/*.jar")]
    subprocess.run(["javac", "--release", "25", "-proc:none", "-nowarn", "-cp", os.pathsep.join(map(str, jars)), "-d", classes, HERE / "PairsProbe.java"], check=True, env=env)
    (classes / "plugin.yml").write_text("name: PairsProbe\nversion: '1'\nmain: lab.PairsProbe\napi-version: '26.4'\nfolia-supported: true\n")
    subprocess.run(["jar", "--create", "--file", files / "PairsProbe.jar", "-C", classes, "."], check=True, env=env)

    server = f"pairs={args.server},files={files.parent},java=-Dpairs.chaos={str(not args.quiet).lower()}"
    scenes = ["--travel", args.travel.resolve()] if args.travel else ["--scenes", "walk,stand"]
    subprocess.run([sys.executable, "-B", HERE / "crowd.py", args.eula, args.out / "crowd", server, "--sizes", str(args.bots), *map(str, scenes),
                    "--warm", "5", "--measure", str(args.seconds), "--rate", "50"], check=True)
    log = (args.out / "crowd/1-pairs/server.log").read_text(errors="replace")
    last = re.findall(r"PAIRS (\d+) errors, .*", log)
    # The sandbox has no network, which the login library reports
    problems = [line for line in log.splitlines() if ("PAIRS wrong" in line or "/ERROR]" in line or "Exception" in line)
                and "MinecraftClientException" not in line and "UnknownHostException" not in line]
    print("\n".join(re.findall(r"PAIRS \d+ errors, .*", log)[-1:] + problems[:25]))
    if not last or int(last[-1]) or problems:
        raise SystemExit("FAIL")
    print("PASS")


if __name__ == "__main__":
    main()
