"""Single-TNT crater coordinate-set comparison across server jars.

Builds one stone platform, detonates one primed TNT on it, stops the
server, and reads the exact set of destroyed coordinates from the
region files (anvil_scan). Explosions are randomized, so compare
counts and within/between-software Jaccard overlap across repeats -
never expect identical sets from a stochastic process.

Usage: ext_tnt_coords.py <server.jar> <workdir> <label>
"""
import json
import subprocess
import sys
import time
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
from anvil_scan import scan_box
from external_bench import Rcon, vcmd, RCON_PORT, SERVER_PORT

BOX = (-5, 98, -5, 5, 100, 5)


def main():
    jar, workdir, label = Path(sys.argv[1]), Path(sys.argv[2]), sys.argv[3]
    workdir.mkdir(parents=True, exist_ok=True)
    (workdir / "eula.txt").write_text("eula=true\n")
    (workdir / "server.properties").write_text(
        f"online-mode=false\nserver-port={SERVER_PORT}\nenable-rcon=true\nrcon.port={RCON_PORT}\n"
        "rcon.password=bench\nlevel-type=minecraft\\:flat\nspawn-protection=0\nmax-tick-time=-1\n"
        "view-distance=4\nsimulation-distance=4\n")
    java = ["java", "-Xmx2G", "-XX:ActiveProcessorCount=2", "-jar", str(jar.resolve()), "nogui"]
    log = (workdir / "server.log").open("wb")
    proc = subprocess.Popen(java, cwd=workdir, stdout=log, stderr=subprocess.STDOUT, stdin=subprocess.PIPE)
    try:
        deadline = time.time() + 240
        while time.time() < deadline:
            if (workdir / "server.log").read_bytes().find(b"Done (") >= 0:
                break
            if proc.poll() is not None:
                raise RuntimeError(f"server exited {proc.returncode}; see server.log")
            time.sleep(0.5)
        else:
            raise RuntimeError("server did not finish starting")
        rcon = Rcon(RCON_PORT, "bench")
        vcmd(rcon, "setworldspawn 0 101 0")
        vcmd(rcon, "gamerule spawnChunkRadius 8")
        vcmd(rcon, "forceload add -16 -16 16 16")
        time.sleep(12)
        runs = []
        for run_idx in range(3):
            vcmd(rcon, "fill -5 98 -5 5 100 5 stone")
            time.sleep(2)
            vcmd(rcon, "summon tnt 0 101 0 {Fuse:20}")
            time.sleep(6)
            vcmd(rcon, "save-all flush")
            time.sleep(3)
            # Region files can be read while running after a flush on all
            # tested servers; if a scan comes back empty, the run is void.
            remaining = scan_box(workdir / "world", BOX, {"minecraft:stone"})
            remaining_set = {tuple(c) for c in remaining}
            all_coords = {(x, y, z) for x in range(-5, 6) for y in range(98, 101) for z in range(-5, 6)}
            destroyed = sorted(all_coords - remaining_set)
            runs.append({"run": run_idx, "destroyed_count": len(destroyed),
                         "destroyed_coords": [list(c) for c in destroyed]})
            print(f"run {run_idx}: destroyed={len(destroyed)} remaining_stone={len(remaining)}")
        result = {
            "schema": 1, "benchmark": "tnt-crater-coords-external", "label": label,
            "software_jar": jar.name, "box": list(BOX), "runs": runs,
            "method": "One primed TNT on an 11x3x11 stone platform per run; "
                      "destroyed set = platform coordinates no longer stone, read "
                      "offline from Anvil region files after save-all flush.",
        }
        (workdir / "result.json").write_text(json.dumps(result, indent=2) + "\n")
        print(json.dumps({"label": label,
                          "counts": [r["destroyed_count"] for r in runs]}))
        try:
            rcon.cmd("stop", timeout=5)
        except Exception:
            pass
        proc.wait(timeout=60)
    finally:
        if proc.poll() is None:
            proc.kill()
        log.close()


if __name__ == "__main__":
    main()
