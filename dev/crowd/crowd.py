#!/usr/bin/env python3
"""Two armies of bots in one place, on one or more servers under the same conditions. See README.md."""
import argparse
import json
import os
from pathlib import Path
import queue
import shutil
import statistics
import subprocess
import sys
import threading
import time
import zipfile

HERE = Path(__file__).resolve().parent
PROTOCOL = {"26.3": 777, "26.4": 778, "26.4.1": 779}
PROPERTIES = """server-ip=127.0.0.1
server-port=25566
online-mode=false
white-list=false
enforce-secure-profile=false
level-seed=264115
level-type=minecraft:flat
generate-structures=false
generator-settings={"biome":"minecraft:plains","layers":[{"height":1,"block":"minecraft:bedrock"},{"height":2,"block":"minecraft:dirt"},{"height":1,"block":"minecraft:grass_block"}]}
view-distance=8
simulation-distance=8
max-players=1100
spawn-protection=0
difficulty=normal
pause-when-empty-seconds=-1
"""


# Inside the sandbox ------------------------------------------------------------------------------------------------------

class Child:
    """A process whose output is logged and searched for lines with a prefix."""

    def __init__(self, cmd, log, prefix):
        self.proc = subprocess.Popen(cmd, stdin=subprocess.PIPE, stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True, errors="replace")
        self.rows, self.lines, self.prefix = queue.Queue(), [], prefix
        self.log = open(log, "x")
        threading.Thread(target=self.read, daemon=True).start()

    def read(self):
        for line in self.proc.stdout:
            self.log.write(line)
            self.log.flush()
            self.lines.append(line)
            if self.prefix + " {" in line:
                self.rows.put((time.monotonic(), json.loads(line[line.index(self.prefix) + len(self.prefix) + 1:])))

    def say(self, text):
        self.proc.stdin.write(text + "\n")
        self.proc.stdin.flush()

    def wait_for(self, text, seconds):
        end = time.monotonic() + seconds
        while time.monotonic() < end:
            if any(text in line for line in self.lines):
                return
            if self.proc.poll() is not None:
                break
            time.sleep(.2)
        raise SystemExit(f"No {text!r}: " + "".join(self.lines[-15:]))


def cpu_seconds(pid=None):
    """CPU time used so far by one process, or without a pid by all of them. Interrupts are left out: most are our own traffic."""
    if pid is None:
        ticks = sum(map(int, Path("/proc/stat").read_text().split(None, 4)[1:4]))
    else:
        ticks = sum(map(int, Path(f"/proc/{pid}/stat").read_text().rpartition(")")[2].split()[11:13]))
    return ticks / os.sysconf("SC_CLK_TCK")


def jcmd(server, *words):
    subprocess.run(["jcmd", str(server.proc.pid), *words], stdout=subprocess.DEVNULL)


def inside(plan):
    server = Child(["taskset", "-c", plan["server_cpus"], "java", f"-Xms{plan['heap']}", f"-Xmx{plan['heap']}", *plan["java"],
                    "-Dterminal.ansi=false", "-Dterminal.jline=false", "-Djava.awt.headless=true", "-jar", "server.jar", "nogui"], "server.log", "CROWD")
    # The kernel only runs these when a CPU has nothing else to do
    loops = [subprocess.Popen(["chrt", "-i", "0", "taskset", "-c", str(cpu), "sh", "-c", "while :; do :; done"]) for cpu in plan["awake"]]
    swarm = None
    result = dict(started=False, steps=[])
    try:
        server.wait_for('For help, type "help"', 150)
        result["started"] = True
        server.say("gamerule minecraft:spawn_mobs false")
        if not plan["locator_bar"]:
            server.say("gamerule minecraft:locator_bar false")
        if plan["travel"]:
            server.wait_for("Loaded the strip", 300)
        swarm = Child(["taskset", "-c", plan["bot_cpus"], "java", "-Xmx1500M", *plan["bots"], "-cp", "/bots", "Swarm", str(plan["protocol"]), "25566"], "swarm.log", "SWARM")

        def stats():
            swarm.say("stats")
            return swarm.rows.get(timeout=60)[1]

        def others():
            return cpu_seconds() - sum(cpu_seconds(proc.pid) for proc in (server.proc, swarm.proc, *loops))

        scenes = plan["scenes"]
        for number, (size, scene) in enumerate((size, scene) for size in plan["sizes"] for scene in scenes):
            swarm.say("hold")
            swarm.say(f"join {size} {plan['rate']}")
            stats()
            while not server.rows.empty():
                server.rows.get()
            begun, joined = time.monotonic(), 0
            while time.monotonic() < begun + size / plan["rate"] + 60:
                time.sleep(1)
                now = stats()
                joined = now["playing"]
                if joined >= size or joined + sum(now["left"].values()) >= size:
                    break
            took = time.monotonic() - begun
            time.sleep(3)
            if scene == "fight":
                server.say("crowdequip")
                time.sleep(1)
            swarm.say({"stand": "hold"}.get(scene, scene))
            time.sleep(plan["warm"])
            if plan["profile"]:
                jcmd(server, "JFR.start", f"name=step{number}", "settings=profile", "jdk.CPUTimeSample#enabled=true", "jdk.ExecutionSample#enabled=false")
            initial = stats()
            start, before = time.monotonic(), others()
            joining = []
            while not server.rows.empty():
                joining.append(server.rows.get()[1])
            time.sleep(plan["measure"])
            bots, end = stats(), time.monotonic()
            if scene == "complete":
                bots["pending_start"] = initial["pending"]
            other_cores = round((others() - before) / (end - start), 2) if server.proc.poll() is None else None
            samples = []
            while not server.rows.empty():
                at, row = server.rows.get()
                if at - row["seconds"] >= start - 1:
                    samples.append(row)
            if plan["profile"]:
                jcmd(server, "JFR.stop", f"name=step{number}", f"filename=/lab/{scene}-{size}.jfr")
            result["steps"].append(dict(scene=scene, size=size, joining=joining, joined=joined, join_seconds=round(took, 1), bots=bots, server=samples, other_cores=other_cores))
            print(json.dumps(summary(result["steps"][-1], plan["protocol"])), flush=True)
            if server.proc.poll() is not None or bots["playing"] == 0:
                break
        swarm.say("hold")
        if "storm" in scenes:
            # Nothing of all those players may be left
            swarm.say("leave")
            time.sleep(12)
            while not server.rows.empty():
                last = server.rows.get()[1]
            result["after"] = {k: last[k] for k in ("online", "direct_now_mb", "in_work_kb")}
            result["leaks"] = sum("LEAK:" in line for line in server.lines)
            result["errors"] = [line.strip()[:200] for line in server.lines if "/ERROR]" in line][:10]
            print(json.dumps({k: result[k] for k in ("after", "leaks", "errors")}), flush=True)
    finally:
        for loop in loops:
            loop.kill()
        Path("result.json").write_text(json.dumps(result) + "\n")
        for child, word in ((swarm, "quit"), (server, "stop")):
            if child and child.proc.poll() is None:
                child.say(word)
                try:
                    child.proc.wait(60)
                except subprocess.TimeoutExpired:
                    child.proc.kill()


# Packets that show another player at a new place, by the numbers of 26.3. 26.4 added one packet before them.
MOVEMENT = {777: (35, 54, 55, 128), 778: (36, 55, 56, 129), 779: (36, 55, 56, 129)}
CHUNK = {777: "46", 778: "47", 779: "47"}


def summary(step, protocol):
    """The numbers that matter from one step. Times are in milliseconds."""
    rows, bots = step["server"], step["bots"]
    out = dict(scene=step["scene"], size=step["size"], joined=step["joined"], playing=bots["playing"], join_seconds=step["join_seconds"])
    if step["scene"] == "complete":
        out.update({k: bots[k] for k in ("ready", "requests", "responses", "nonempty", "pending_start", "pending", "expired", "completion_p50", "completion_p95")})
    if rows:
        seconds = sum(r["seconds"] for r in rows)
        times = sorted(t / 1000 for r in rows for t in r["tick_us"])
        out.update(tps=round(sum(r["ticks"] for r in rows) / seconds, 2), here=rows[-1]["here"],
                   moved=min(r["moved"] for r in rows), radius=rows[-1]["radius"], bot_radius=bots["radius"])
        if times:
            out.update(ms_mean=round(statistics.fmean(times), 2), ms_p50=round(times[len(times) // 2], 2), ms_p95=round(times[int(len(times) * .95)], 2),
                       ms_max=round(times[-1], 2))
        out.update(hits_per_second=round(sum(r["hits"] for r in rows) / seconds, 1), server_cores=round(sum(r["cores"] * r["seconds"] for r in rows) / seconds, 2),
                   gc_ms_per_second=round(sum(r["gc_ms"] for r in rows) / seconds, 2), used_mb=max(r["used_mb"] for r in rows),
                   unsent_mb=round(max(r["unsent_kb"] for r in rows) / 1024, 1), most_unsent_mb=round(max(r["most_unsent_kb"] for r in rows) / 1024, 2))
        region = lambda what: sum(sum(v for k, v in r[what].items() if "Region" in k) * r["seconds"] for r in rows)
        done = sum(r["ticks"] for r in rows)
        # What one tick costs, no matter how many there are or how many threads share them
        out.update(region_cpu_ms=round(1000 * region("threads") / done, 2), region_mb=round(region("allocated_mb") / done, 2),
                   all_mb_per_second=round(sum(sum(r["allocated_mb"].values()) * r["seconds"] for r in rows) / seconds),
                   direct_mb=max(r["direct_mb"] for r in rows), join_direct_mb=max((r["direct_mb"] for r in step["joining"]), default=None),
                   # How many players the lag shield held back at worst, and for how long something waited
                   shielded=max(sum(n for pace, n in r["paces"].items() if pace != "1") for r in rows), longest_wait_ms=max(r["longest_wait_ms"] for r in rows),
                   per_second={k: round(sum(r["counts"].get(k, 0) * r["seconds"] for r in rows) / seconds, 1) for k in sorted({k for r in rows for k in r["counts"]})},
                   moves_sent=round(bots["moves"] / bots["seconds"]), rejoins=bots["rejoins"])
    looked = bots["chunks_in_time"] + bots["chunks_late"]
    if looked:
        chunks = bots["kinds"].get(CHUNK[protocol], [0, 0])
        out.update(chunks_per_second=round(chunks[0] / bots["seconds"]), kb_per_chunk=round(chunks[1] / max(1, chunks[0]) / 1000, 1),
                   chunks_late_percent=round(100 * bots["chunks_late"] / looked, 2))
    slow = bots.get("slow", dict(playing=0, kinds={}))
    fast = max(1, bots["playing"] - slow["playing"])

    def updates(kinds, viewers):
        """How often per second a viewer sees another player move."""
        return round(sum(kinds.get(str(kind), [0])[0] for kind in MOVEMENT[protocol]) / bots["seconds"] / max(1, viewers) / max(1, bots["playing"] - 1), 2)

    if slow["kinds"]:
        out.update(slow_playing=slow["playing"], slow_updates_seen=updates(slow["kinds"], slow["playing"]), slow_ping_p50=slow["ping_p50"],
                   slow_ping_p95=slow["ping_p95"], slow_kbit=round(slow["bytes"] * .008 / bots["seconds"] / max(1, slow["playing"])))
    out.update(yardstick_us=round(statistics.fmean(r["yardstick_us"] for r in rows), 1) if rows else None,
               updates_seen=updates(bots["kinds"], fast),
               ping_p50=bots["ping_p50"], ping_p95=bots["ping_p95"], region_p50=bots["answer_p50"], region_p95=bots["answer_p95"],
               network_cores=round(statistics.fmean(sum(v for k, v in r["threads"].items() if k.startswith("Netty")) for r in rows), 2) if rows else None)
    out.update(mbit_per_bot=round(bots["bytes"] * 8e-6 / bots["seconds"] / fast, 3),
               packets_per_bot=round(bots["packets"] / bots["seconds"] / fast),
               bot_tps=round(bots["bot_ticks"] / bots["seconds"], 2), bot_cores=bots["cores"], busiest_reader=bots["busiest_reader"],
               other_cores=step["other_cores"], left=bots["left"])
    return out


# Outside the sandbox -----------------------------------------------------------------------------------------------------

def cpus(text):
    """The numbers in a list like 0-3,8, as taskset takes it."""
    ranges = [list(map(int, part.split("-"))) for part in text.split(",")]
    return [cpu for part in ranges for cpu in range(part[0], part[-1] + 1)]


def build(out, api):
    java = lambda *cmd: subprocess.run(list(map(str, cmd)), check=True, env={k: v for k, v in os.environ.items() if k != "JAVA_TOOL_OPTIONS"})
    (out / "bots").mkdir()
    java("javac", "--release", "25", "-d", out / "bots", HERE / "Swarm.java")
    classes = out / "probe"
    java("javac", "--release", "25", "-proc:none", "-cp", os.pathsep.join(map(str, sorted(api.rglob("*.jar")))), "-d", classes, HERE / "CrowdProbe.java")
    (classes / "plugin.yml").write_text("name: CrowdProbe\nversion: '1'\nmain: lab.CrowdProbe\napi-version: '26.3'\nfolia-supported: true\ncommands:\n  crowdequip: {}\n")
    java("jar", "--create", "--file", out / "CrowdProbe.jar", "-C", classes, ".")
    for name, text in ("listeners", "folia-supported: true\n"), ("legacy-listeners", ""):
        classes = out / name
        java("javac", "--release", "25", "-proc:none", "-cp", os.pathsep.join(map(str, sorted(api.rglob("*.jar")))), "-d", classes, HERE / "MoveListeners.java")
        (classes / "plugin.yml").write_text("name: MoveListeners\nversion: '1'\nmain: lab.MoveListeners\napi-version: '26.3'\n" + text)
        java("jar", "--create", "--file", out / (name + ".jar"), "-C", classes, ".")


def run(args, name, folder, locator_bar, network_threads, files, java, listeners, round_):
    folder = folder.resolve()
    (jar,) = folder.glob("versions/*/*.jar")
    with zipfile.ZipFile(folder / "server.jar") as clip:
        version = clip.read("META-INF/download-context").decode().split()[2].removeprefix("mojang_").removesuffix(".jar")
    if "complete" in args.scenes and version != "26.4.1":
        raise SystemExit("The completion scene requires 26.4.1")
    lab = args.out / f"{round_}-{name}"
    (lab / "plugins").mkdir(parents=True)
    for part in ("cache", "libraries", "versions"):
        shutil.copytree(folder / part, lab / part, copy_function=os.link)
    shutil.copyfile(folder / "server.jar", lab / "server.jar")
    shutil.copyfile(args.eula, lab / "eula.txt")
    shutil.copyfile(args.out / "CrowdProbe.jar", lab / "plugins/CrowdProbe.jar")
    if listeners:
        shutil.copyfile(args.out / (listeners + ".jar"), lab / "plugins/MoveListeners.jar")
    properties = PROPERTIES
    if args.travel:
        properties = "".join(line for line in PROPERTIES.splitlines(True) if not line.startswith(("level-type", "generat"))) + "allow-flight=true\n"
        if args.travel.exists():
            shutil.copytree(args.travel, lab / "world")
    (lab / "server.properties").write_text(properties)
    # The bots all share one address, which the server would otherwise slow down.
    (lab / "bukkit.yml").write_text("settings:\n  connection-throttle: -1\n")
    if network_threads:
        (lab / "config").mkdir()
        (lab / "config/paper-global.yml").write_text(f"_version: 31\nmisc:\n  netty-threads: {network_threads}\n")
    if files:
        shutil.copytree(files, lab, dirs_exist_ok=True)
    plan = dict(protocol=PROTOCOL[version], sizes=args.sizes, rate=args.rate, warm=args.warm, measure=args.measure, heap=args.heap,
                locator_bar=locator_bar, server_cpus=args.server_cpus, bot_cpus=args.bot_cpus, profile=args.profile,
                awake=cpus(args.server_cpus) if args.awake else [], travel=bool(args.travel), scenes=args.scenes, bots=[f"-Dswarm.slow={args.slow[0]}", f"-Dswarm.kbit={args.slow[-1]}"],
                java=java + ["-Dcrowd.travel=true"] * bool(args.travel))
    box = ["bwrap", "--unshare-all", "--die-with-parent", "--new-session", "--clearenv", "--ro-bind", "/usr", "/usr", "--symlink", "usr/lib", "/lib",
           "--symlink", "usr/lib", "/lib64", "--symlink", "usr/bin", "/bin", "--proc", "/proc", "--dev", "/dev", "--tmpfs", "/tmp",
           "--setenv", "PATH", "/usr/lib/jvm/java-25-openjdk/bin:/usr/bin", "--setenv", "LANG", "C.UTF-8", "--setenv", "HOME", "/lab",
           "--ro-bind", "/etc/java25-openjdk", "/etc/java25-openjdk", "--ro-bind", "/etc/hosts", "/etc/hosts", "--hostname", "localhost",
           "--ro-bind", HERE / "crowd.py", "/crowd.py", "--ro-bind", args.out / "bots", "/bots", "--bind", lab, "/lab", "--chdir", "/lab"]
    print(f"== round {round_}: {name}, Minecraft {version}", flush=True)
    subprocess.run([*map(str, box), "python3", "-Bu", "/crowd.py", "--inside", json.dumps(plan)], check=True)
    result = json.loads((lab / "result.json").read_text())
    result.update(server=name, minecraft=version, round=round_, plan=plan)
    (args.out / f"{round_}-{name}.json").write_text(json.dumps(result) + "\n")
    if args.travel and not args.travel.exists():
        shutil.copytree(lab / "world", args.travel)
    for part in ("cache", "libraries", "versions", "world"):
        shutil.rmtree(lab / part, ignore_errors=True)


def main():
    if sys.argv[1:2] == ["--inside"]:
        return inside(json.loads(sys.argv[2]))
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("eula", type=Path, help="an accepted eula.txt")
    parser.add_argument("out", type=lambda p: Path(p).resolve(), help="new folder for the results")
    parser.add_argument("servers", nargs="+", help="name=folder, a server folder prepared with -Dpaperclip.patchonly=true. "
                        "Options after a comma: no-locator-bar turns that game rule off, network-threads=8 changes that from Paper's "
                        "default of 4, files=folder copies more files into the server folder, and java=-Dflag adds a Java flag. "
                        "listeners=30 adds a plugin with so many listeners for moves, legacy-listeners=30 one that does not know Folia. "
                        "Folia has no locator bar at all")
    parser.add_argument("--sizes", type=lambda s: [int(n) for n in s.split(",")], default=[100, 250])
    parser.add_argument("--scenes", type=lambda s: s.split(","), help="what the bots do, one after the other with each size: stand, walk, complete (SugarTab on 26.4.1), fight (default). "
                        "With --travel: travel (default), or storm, where they also lose their connection all the time and join again")
    parser.add_argument("--rounds", type=int, default=1)
    parser.add_argument("--rate", type=int, default=16, help="bots joining per second")
    parser.add_argument("--warm", type=int, default=10, help="seconds of fighting before measuring")
    parser.add_argument("--measure", type=int, default=30, help="seconds to measure")
    parser.add_argument("--slow", type=lambda s: [int(n) for n in s.split(":")], default=[0, 500], metavar="BOTS:KBIT",
                        help="so many bots receive only this many kbit per second. Their results are listed on their own")
    parser.add_argument("--travel", type=lambda p: Path(p).resolve(), metavar="WORLD",
                        help="bots fly across normal terrain. The world is made once and kept in this folder")
    parser.add_argument("--heap", default="8G")
    parser.add_argument("--server-cpus", default="0-11")
    parser.add_argument("--bot-cpus", default="12-19")
    parser.add_argument("--awake", action="store_true", help="keep the server's CPUs busy whenever they have nothing to do. Without it, "
                        "a CPU that saves power can make the server with less work look slower")
    parser.add_argument("--profile", action="store_true", help="make a flight recording of each step, which costs a little speed")
    args = parser.parse_args()
    args.scenes = args.scenes or ["travel" if args.travel else "fight"]
    if set(args.scenes) - ({"travel", "storm"} if args.travel else {"stand", "walk", "fight", "complete"}):
        parser.error("Unknown scene")
    servers = []
    for text in args.servers:
        name, _, rest = text.partition("=")
        folder, *options = rest.split(",")
        locator_bar, network_threads, files, java, listeners = True, None, None, [], None
        for option in options:
            key, _, value = option.partition("=")
            if option == "no-locator-bar":
                locator_bar = False
            elif key == "network-threads" and value.isdigit() and int(value):
                network_threads = int(value)
            elif key == "files" and Path(value).is_dir():
                files = Path(value).resolve()
            elif key == "java" and value.startswith("-"):
                java.append(value)
            elif key in ("listeners", "legacy-listeners") and value.isdigit():
                listeners = key
                java.append("-Dcrowd.listeners=" + value)
            else:
                parser.error("Unknown option " + option)
        servers.append((name, Path(folder), locator_bar, network_threads, files, java, listeners))
    os.umask(0o077)
    args.out.mkdir(parents=True)
    build(args.out, servers[0][1] / "libraries")
    for round_ in range(1, args.rounds + 1):
        # Turn the order around every other round, so that a machine that slowly warms up favours nobody.
        for server in servers if round_ % 2 else servers[::-1]:
            run(args, *server, round_)


if __name__ == "__main__":
    main()
