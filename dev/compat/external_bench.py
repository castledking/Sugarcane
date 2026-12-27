"""External benchmark harness: drives ANY Minecraft 26.x server jar (Mojang vanilla,
Paper forks) through RCON + console only - no Bukkit fixtures required.

Scenario mirrors the internal tnt-open bench: 49 TNT on independent stone
platforms, ignited, tick time sampled with the vanilla `tick query` command,
crater destruction probed afterwards. Results are written as JSON in the
standard Sugarcane benchmark schema (see docs/benchmarks/schema.md).

Usage: external_bench.py <server.jar> <workdir> <label> [extra java args...]
"""
import json
import re
import socket
import struct
import subprocess
import sys
import time
from pathlib import Path

RCON_PORT = 25575
SERVER_PORT = 25599


class Rcon:
    def __init__(self, port, password):
        self.sock = socket.create_connection(("127.0.0.1", port), timeout=10)
        self.seq = 0
        self._send(3, password)
        rid, _, _ = self._recv()
        if rid == -1:
            raise RuntimeError("RCON auth failed")

    def _send(self, kind, body):
        self.seq += 1
        data = struct.pack("<ii", self.seq, kind) + body.encode() + b"\x00\x00"
        self.sock.sendall(struct.pack("<i", len(data)) + data)
        return self.seq

    def _recv(self):
        def read(n):
            buf = b""
            while len(buf) < n:
                chunk = self.sock.recv(n - len(buf))
                if not chunk:
                    raise RuntimeError("RCON closed")
                buf += chunk
            return buf
        (size,) = struct.unpack("<i", read(4))
        data = read(size)
        rid, kind = struct.unpack("<ii", data[:8])
        return rid, kind, data[8:-2].decode(errors="replace")

    def cmd(self, command, timeout=10):
        self.sock.settimeout(timeout)
        rid = self._send(2, command)
        out = ""
        while True:
            got, _, body = self._recv()
            out += body
            if got == rid:
                return out


TICK_RAW = []
BUILD_RAW = []


PREFIX = [""]  # learned command prefix: "" (vanilla) or "minecraft:" (some Bukkit routing)


def vcmd(rcon, command):
    bad = ("Unknown or incomplete", "Unknown command", "Incorrect argument")
    out = rcon.cmd(PREFIX[0] + command)
    if any(marker in out for marker in bad):
        alt = "" if PREFIX[0] else "minecraft:"
        retry = rcon.cmd(alt + command)
        if not any(marker in retry for marker in bad):
            PREFIX[0] = alt
            return retry
    return out


INSTRUMENT = ["tick-query"]


def tick_ms(rcon):
    out = vcmd(rcon, "tick query")
    avg = re.search(r"Average time per tick:\s*([0-9.]+)ms", out)
    if not avg:
        # Folia/Paper replace or disable the vanilla tick command; fall back to
        # Paper's mspt report (last-5s average is the first value listed).
        alt = rcon.cmd("mspt")
        plain = re.sub(r"\u00a7.", "", alt)
        nums = re.findall(r"[0-9]+(?:\.[0-9]+)?", plain.split(":", 1)[-1])
        if nums:
            INSTRUMENT[0] = "paper-mspt-5s-avg"
            if len(TICK_RAW) < 3:
                TICK_RAW.append(("mspt: " + plain.strip())[:160])
            return float(nums[0])
        if len(TICK_RAW) < 3:
            TICK_RAW.append(out.strip()[:160])
        return None
    if len(TICK_RAW) < 3:
        TICK_RAW.append(out.strip()[:160])
    return float(avg.group(1))


def clock_origin(i, count, layout):
    if layout == "distributed":
        per_cluster = max(1, count // 4)
        cluster = min(3, i // per_cluster)
        local = i - cluster * per_cluster
        cx, cz = ((0, 0), (600, 0), (0, 600), (600, 600))[cluster]
        return cx + (local % 10) * 16 - 80, cz + (local // 10) * 6 - 30
    return (i % 20) * 16 - 160, (i // 20) * 6 - 30


def build_clocks(rcon, count=100, layout="concentrated"):
    """Observer-pair clocks with 10-dust lines into lamps (mirrors TechBench).
    Returns lamp positions for activity probing."""
    lamps = []
    for i in range(count):
        ox, oz = clock_origin(i, count, layout)
        vcmd(rcon, f"fill {ox-12} 99 {oz} {ox+2} 99 {oz} stone")
        vcmd(rcon, f"setblock {ox} 100 {oz} observer[facing=east]")
        vcmd(rcon, f"setblock {ox+1} 100 {oz} observer[facing=west]")
        vcmd(rcon, f"fill {ox-10} 100 {oz} {ox-1} 100 {oz} redstone_wire")
        vcmd(rcon, f"setblock {ox-11} 100 {oz} redstone_lamp")
        lamps.append((ox - 11, 100, oz))
    # Kick each pair with a block update in front of the east-facing observer
    for i in range(count):
        ox, oz = clock_origin(i, count, layout)
        vcmd(rcon, f"setblock {ox+1} 100 {oz} air")
        vcmd(rcon, f"setblock {ox+1} 100 {oz} observer[facing=west]")
    return lamps


def probe_activity(rcon, workdir, lamps, sample=24):
    """Count lit lamps among a sample; called twice to see transitions.
    `execute if` feedback reaches neither RCON bodies nor the log on
    Bukkit-family servers (verified interactively), so instead clone each
    sampled lamp to a scratch row and count lit copies with one
    fill-replace. `fill` feedback is observable on every jar (RCON body
    on vanilla, System-chat log line on Paper-family). Non-destructive."""
    picks = lamps[:: max(1, len(lamps) // sample)][:sample]
    log_path = workdir / "server.log"
    sx, sy, sz = 0, 120, -60  # scratch row inside the forceloaded area

    def fill_count(command):
        mark = log_path.stat().st_size if log_path.exists() else 0
        out = vcmd(rcon, command)
        nums = re.findall(r"filled (\d+) block", out)
        if nums:
            return int(nums[0])
        if "No blocks were filled" in out:
            return 0
        time.sleep(1)
        if log_path.exists():
            with log_path.open("rb") as fh:
                fh.seek(mark)
                tail = fh.read().decode(errors="replace")
            nums = re.findall(r"filled (\d+) block", tail)
            if nums:
                return int(nums[0])
        return 0

    counts = []
    for _ in range(2):
        end = sx + len(picks) * 2
        fill_count(f"fill {sx} {sy} {sz} {end} {sy} {sz} air")
        for i, (x, y, z) in enumerate(picks):
            vcmd(rcon, f"clone {x} {y} {z} {x} {y} {z} {sx + i * 2} {sy} {sz}")
        lit = fill_count(f"fill {sx} {sy} {sz} {end} {sy} {sz} air replace redstone_lamp[lit=true]")
        rest = fill_count(f"fill {sx} {sy} {sz} {end} {sy} {sz} air replace redstone_lamp")
        counts.append({"lit": lit, "answered": lit + rest, "sampled": len(picks)})
        time.sleep(2)
    return counts


def proc_cpu_seconds(pid):
    try:
        parts = Path(f"/proc/{pid}/stat").read_text().rsplit(") ", 1)[1].split()
        ticks = int(parts[11]) + int(parts[12])  # utime + stime (fields 14/15 overall)
        return ticks / 100.0
    except Exception:
        return None


def sample_gametime(rcon, seconds=20, pid=None):
    def gametime():
        out = vcmd(rcon, "time query gametime")
        nums = re.findall(r"\d+", out)
        return int(nums[-1]) if nums else None

    cpu0 = proc_cpu_seconds(pid) if pid else None
    start_gt, start_wall = gametime(), time.time()
    samples, series = [], []
    prev_gt, prev_wall = start_gt, start_wall
    end = time.time() + seconds
    while time.time() < end:
        samples.append(tick_ms(rcon))
        now_wall, now_gt = time.time(), gametime()
        if now_gt is not None and prev_gt is not None and now_wall > prev_wall:
            series.append(round((now_gt - prev_gt) / (now_wall - prev_wall), 2))
            prev_gt, prev_wall = now_gt, now_wall
        time.sleep(0.5)
    end_gt = gametime()
    wall = time.time() - start_wall
    cpu1 = proc_cpu_seconds(pid) if pid else None
    cpu_seconds = (cpu1 - cpu0) if (cpu0 is not None and cpu1 is not None) else None
    clean = [s for s in samples if s is not None]
    return {
        "tick_query_ms_samples": clean,
        "tick_query_ms_max": max(clean) if clean else None,
        "gametime_ticks_per_sec_min": min(series) if series else None,
        "gametime_ticks_per_sec_series": series,
        "gametime_ticks_elapsed": (end_gt - start_gt) if (end_gt is not None and start_gt is not None) else None,
        "wall_seconds": round(wall, 2),
        "process_cpu_seconds_window": round(cpu_seconds, 2) if cpu_seconds is not None else None,
        "process_cpu_cores_avg": round(cpu_seconds / wall, 3) if cpu_seconds is not None and wall > 0 else None,
        "allocation_rate": None,
    }


def main():
    jar, workdir, label = Path(sys.argv[1]), Path(sys.argv[2]), sys.argv[3]
    extra = sys.argv[4:]
    workdir.mkdir(parents=True, exist_ok=True)
    (workdir / "eula.txt").write_text("eula=true\n")
    (workdir / "server.properties").write_text(
        f"online-mode=false\nserver-port={SERVER_PORT}\nenable-rcon=true\nrcon.port={RCON_PORT}\n"
        "rcon.password=bench\nlevel-type=minecraft\\:flat\nspawn-protection=0\nmax-tick-time=-1\n"
        "view-distance=4\nsimulation-distance=4\n")
    java = ["java", "-Xmx2G", "-XX:ActiveProcessorCount=2", *extra, "-jar", str(jar.resolve()), "nogui"]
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
        vcmd(rcon, "gamerule doTileDrops true")
        vcmd(rcon, "setworldspawn 0 101 0")
        vcmd(rcon, "gamerule spawnChunkRadius 8")
        # 7x7 grid of TNT on stone platforms at y=100, 12 apart, forceloaded
        BUILD_RAW.append("forceload: " + vcmd(rcon, "forceload add -48 -48 48 48").strip()[:120])
        time.sleep(15)
        import os
        if os.environ.get("EXT_SCENARIO") == "clocks":
            layout = os.environ.get("EXT_LAYOUT", "concentrated")
            count = int(os.environ.get("EXT_CLOCKS", "100"))
            if layout == "distributed":
                for fx, fz in ((0, 0), (600, 0), (0, 600), (600, 600)):
                    vcmd(rcon, f"forceload add {fx-180} {fz-96} {fx+180} {fz+480}")
            # Concentrated rows extend to z=(count//20)*6-30; forceload must
            # cover every clock or high counts silently stop ticking.
            zmax = max(480, (count // 20) * 6 + 32)
            vcmd(rcon, f"forceload add -192 -96 192 {zmax}")
            time.sleep(10)
            baseline = [tick_ms(rcon) for _ in range(5)]
            lamps = build_clocks(rcon, count, layout)
            time.sleep(3)
            sampled = sample_gametime(rcon, 20, pid=proc.pid)
            activity = probe_activity(rcon, workdir, lamps)
            lit_any = any(a["lit"] > 0 for a in activity)
            answered_any = any(a["answered"] > 0 for a in activity)
            result = {
                "schema": 1, "benchmark": "redstone-clocks-external", "label": label,
                "software_jar": jar.name, "clocks": count, "layout": layout,
                "baseline_avg_tick_ms": [s for s in baseline if s is not None],
                **sampled,
                "activity_lamps": activity,
                "validity": {
                    "status": "valid" if (answered_any and lit_any) else "invalid-fixture",
                    "evidence": f"lamp probes answered={answered_any} lit_any={lit_any} samples={activity}",
                },
                "tick_instrument": INSTRUMENT[0], "tick_query_raw_samples": TICK_RAW,
                "build_raw": BUILD_RAW,
                "method": "RCON-built observer-pair clocks with 10-dust lines and lamps; gametime tick-rate series is the shared instrument; process CPU from /proc stat; allocation_rate stays null externally (no identical instrument).",
            }
            (workdir / "result.json").write_text(json.dumps(result, indent=2) + "\n")
            print(json.dumps({k: result.get(k) for k in
                              ("label", "clocks", "tick_query_ms_max", "gametime_ticks_per_sec_min", "gametime_ticks_elapsed")}))
            try:
                rcon.cmd("stop", timeout=5)
            except Exception:
                pass
            proc.wait(timeout=60)
            return
        spots = []
        for gx in range(-36, 37, 12):
            for gz in range(-36, 37, 12):
                vcmd(rcon, f"fill {gx-5} 98 {gz-5} {gx+5} 100 {gz+5} stone")
                spots.append((gx, gz))
        # Verify the build landed: stone->stone replace counts without changes
        pre = 0
        for gx, gz in spots:
            out = vcmd(rcon, f"fill {gx-5} 98 {gz-5} {gx+5} 100 {gz+5} stone replace stone")
            if len(BUILD_RAW) < 3:
                BUILD_RAW.append(out.strip()[:160])
            nums = re.findall(r"filled\s+(\d+)", out)
            pre += int(nums[0]) if nums else 0
        BUILD_RAW.append(f"pre-count(stone->stone, may read 0 where identical states are skipped)={pre}")
        time.sleep(10)
        baseline = [tick_ms(rcon) for _ in range(5)]

        def gametime():
            out = vcmd(rcon, "time query gametime")
            nums = re.findall(r"\d+", out)
            return int(nums[-1]) if nums else None

        start_gt, start_wall = gametime(), time.time()
        for gx, gz in spots:
            vcmd(rcon, f"summon tnt {gx} 101 {gz} {{Fuse:20}}")
        samples = []
        gt_series = []
        end = time.time() + 20
        prev_gt, prev_wall = start_gt, start_wall
        while time.time() < end:
            samples.append(tick_ms(rcon))
            now_wall, now_gt = time.time(), gametime()
            if now_gt is not None and prev_gt is not None and now_wall > prev_wall:
                gt_series.append(round((now_gt - prev_gt) / (now_wall - prev_wall), 2))
                prev_gt, prev_wall = now_gt, now_wall
            time.sleep(0.5)
        end_gt = gametime()
        # Remaining-platform-stone count via ONE fill over the whole grid box:
        # a single RCON response to parse, identically phrased on vanilla and
        # Bukkit. Only platform stone exists in the box, so the count is exact.
        log_mark = (workdir / "server.log").stat().st_size
        out = vcmd(rcon, "fill -41 98 -41 41 100 41 air replace stone")
        BUILD_RAW.append("crater-box: " + out.strip()[:160])
        nums = re.findall(r"filled\s+(\d+)", out)
        if not nums and "No blocks were filled" not in out:
            # Bukkit RCON returns an empty body for some commands while the
            # feedback still lands in the server log; read it from there.
            time.sleep(1)
            with (workdir / "server.log").open("rb") as fh:
                fh.seek(log_mark)
                tail = fh.read().decode(errors="replace")
            nums = re.findall(r"filled\s+(\d+)", tail)
            if nums:
                BUILD_RAW.append("crater-box via server.log (empty RCON body)")
        remaining = int(nums[0]) if nums else (0 if "No blocks were filled" in out else None)
        destroyed = None if remaining is None else 363 * len(spots) - remaining
        probed = 363 * len(spots)
        clean = [s for s in samples if s is not None]
        result = {
            "schema": 1, "benchmark": "tnt-open-external", "label": label,
            "software_jar": jar.name, "tnt": len(spots),
            "baseline_avg_tick_ms": [s for s in baseline if s is not None],
            "tick_query_ms_samples": clean,
            "tick_query_ms_max": max(clean) if clean else None,
            "gametime_ticks_per_sec_min": min(gt_series) if gt_series else None,
            "gametime_ticks_per_sec_series": gt_series,
            "gametime_ticks_elapsed": (end_gt - start_gt) if (end_gt is not None and start_gt is not None) else None,
            "platform_stone_destroyed": destroyed, "platform_stone_total": probed,
            "tick_instrument": INSTRUMENT[0], "tick_query_raw_samples": TICK_RAW, "build_raw": BUILD_RAW,
            "method": "RCON tick query sampling (server-reported average tick time); "
                      "ignitions issued sequentially over RCON, so explosions may "
                      "spread across a few ticks - treat as an equivalent-workload "
                      "comparison, not a single-tick spike measurement.",
        }
        (workdir / "result.json").write_text(json.dumps(result, indent=2) + "\n")
        print(json.dumps({k: result[k] for k in
                          ("label", "tnt", "tick_query_ms_max", "platform_stone_destroyed", "platform_stone_total")}))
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
