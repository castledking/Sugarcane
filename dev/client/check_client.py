#!/usr/bin/env python3
"""Check on Canvas 26.4.1 that an unmodified Minecraft client sees the world as the server has it.

One or two real clients join a real server inside of a sandbox without a network and draw on a screen that nobody sees.
Each of them travels, jumps back and forth between two places and three worlds, breaks and places blocks, and comes back
to chunks that did and did not change. After each step the check compares what the client itself has with the server:
which chunks, every block in them and both kinds of light. See README.md.
"""
import argparse
import json
import os
from pathlib import Path
import queue
import random
import shutil
import subprocess
import sys
import threading
import time

HERE = Path(__file__).resolve().parent
PROPERTIES = """server-ip=127.0.0.1
server-port=25566
online-mode=false
enforce-secure-profile=false
white-list=false
level-seed=264115
view-distance=8
simulation-distance=4
network-compression-threshold={threshold}
allow-flight=true
spawn-protection=0
difficulty=peaceful
gamemode=creative
"""
OPTIONS = """version:5141
renderDistance:{view}
simulationDistance:5
maxFps:30
graphicsPreset:"fast"
preferredGraphicsBackend:"opengl"
pauseOnLostFocus:false
onboardAccessibility:false
skipMultiplayerWarning:true
joinedFirstServer:true
tutorialStep:none
narrator:0
soundCategory_master:0.0
chunkSectionFadeInTime:0.0
renderClouds:"false"
"""
NEAR, FAR = (20, 20), (320, -180)  # chunks


# Inside the sandbox ------------------------------------------------------------------------------------------------------

class Child:
    """A process whose output is logged, and whose lines with a prefix are answers."""

    def __init__(self, name, cmd, prefix, env=None, cwd=None):
        self.name, self.prefix, self.lines, self.answers = name, prefix + " ", [], queue.Queue()
        self.proc = subprocess.Popen(cmd, stdin=subprocess.PIPE, stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True, errors="replace",
                                     env={**os.environ, **(env or {})}, cwd=cwd)
        self.log = open(f"/lab/{name}.log", "x")
        threading.Thread(target=self.read, daemon=True).start()

    def read(self):
        for line in self.proc.stdout:
            self.log.write(line)
            self.log.flush()
            self.lines.append(line)
            if self.prefix in line:
                self.answers.put(line[line.index(self.prefix) + len(self.prefix):].strip())

    def say(self, text):
        self.proc.stdin.write(text + "\n")
        self.proc.stdin.flush()

    def answer(self, start, seconds=60):
        """The rest of the next answer that starts like this. Others are dropped."""
        end = time.monotonic() + seconds
        while True:
            try:
                line = self.answers.get(timeout=max(.01, min(1, end - time.monotonic())))
            except queue.Empty:
                if self.proc.poll() is not None or time.monotonic() > end:
                    raise SystemExit(f"{self.name} did not answer {start!r}: " + "".join(self.lines[-25:]))
                continue
            if line.startswith(start):
                return line[len(start):].strip()

    def ask(self, text, start=None, seconds=60):
        self.say(text)
        return self.answer(start or text.split()[0], seconds)


class Lab:
    def __init__(self, plan):
        self.plan, self.results, self.clients = plan, [], {}
        self.server = Child("server", ["java", "-Xmx2G", *plan["java"], "-Dterminal.ansi=false", "-Dterminal.jline=false", "-Djava.awt.headless=true",
                                       "-jar", "server.jar", "nogui"], "PROBE", cwd="/lab/server")
        self.screen = subprocess.Popen(["Xvfb", ":9", "-screen", "0", "1400x800x24", "-nolisten", "tcp"], stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
        end = time.monotonic() + 120
        while not any('For help, type "help"' in line for line in self.server.lines):
            if self.server.proc.poll() is not None or time.monotonic() > end:
                raise SystemExit("The server did not start: " + "".join(self.server.lines[-20:]))
            time.sleep(.2)
        for rule in ("random_tick_speed 0", "spawn_mobs false", "advance_time false", "advance_weather false"):
            self.server.say("gamerule minecraft:" + rule)

    def join(self, name, view):
        folder = Path("/lab") / name
        folder.mkdir()
        (folder / "options.txt").write_text(OPTIONS.format(view=view))
        env = {"DISPLAY": ":9", "LIBGL_ALWAYS_SOFTWARE": "1", "SDL_VIDEODRIVER": "x11", "SDL_VIDEO_FORCE_EGL": "1", "SDL_AUDIODRIVER": "dummy", "ALSOFT_DRIVERS": "null", "LP_NUM_THREADS": "3"}
        client = Child(name, ["java", "-Xmx1500M", "-javaagent:/test/agent.jar", "--enable-native-access=ALL-UNNAMED", "--add-exports", "java.base/jdk.internal.misc=ALL-UNNAMED",
                              "-cp", self.plan["classpath"], "net.minecraft.client.main.Main", "--username", name, "--version", "26.4.1", "--gameDir", str(folder),
                              "--assetsDir", "/assets", "--assetIndex", self.plan["assets"], "--uuid", "0" * 31 + str(len(self.clients) + 1), "--accessToken", "0",
                              "--width", "640", "--height", "400", "--quickPlayMultiplayer", "127.0.0.1:25566"], "CLIENT", env, folder)
        self.clients[name] = client
        end = time.monotonic() + 120
        while "world" not in (state := json.loads(client.ask("status", seconds=100))):
            if time.monotonic() > end or state["screen"].startswith("Disconnected"):
                raise SystemExit(f"{name} did not get into the world: {state}")
            time.sleep(.5)
        return state

    def go(self, name, world, x, y, z, wait=True):
        self.server.say(f"clientprobe go {name} {world} {x} {y} {z}")
        if wait:
            self.server.answer("went " + name)

    def settle(self, name, step, patience=True, own_light=False):
        """Waits until this client has everything, and compares it with the server.

        The game only sends new light to players who have the chunk at the edge of their view. All others work it out on
        their own from the changed blocks, and can be a level off. With own_light such places are counted, and are no mistake.
        """
        import numpy
        client, end, problems = self.clients[name], time.monotonic() + 45, []
        while True:
            state = json.loads(client.ask("status"))
            sent = json.loads(self.server.ask(f"clientprobe sent {name}", f"sent {name}"))
            same = state.get("world") == sent["world"] and set(state["known"]) == set(sent["chunks"])
            if same and not state["light_work"] and state["all_drawn"] and state["loaded"] and not state["lost"]:
                break
            if time.monotonic() > end:
                problems.append(f"never complete: {len(state.get('known', []))} chunks arrived, {len(sent['chunks'])} sent, "
                                + str({k: v for k, v in state.items() if k != "known"}))
                break
            time.sleep(.3)
        time.sleep(1)
        radius = min(4, state.get("view", 4) - 1)
        files = [f"/lab/{part}.bin" for part in ("before", "client", "after")]
        self.server.ask(f"clientprobe truth {files[0]} {name} {radius}", "truth")
        chunks = int(client.ask(f"dump {files[1]} {radius}"))
        self.server.ask(f"clientprobe truth {files[2]} {name} {radius}", "truth")
        before, seen, after = map(read, files)
        blocks = lights = off = 0
        for place in before.keys() | seen.keys():
            if place not in seen or place not in before:
                problems.append(f"chunk {place} is only on the {'server' if place in before else 'client'}")
                continue
            for kind, part in ((0, "blocks"), (1, "light")):
                a, b, c = (numpy.frombuffer(what[place][kind], ">i4" if kind == 0 else "u1") for what in (before, seen, after))
                wrong = numpy.flatnonzero((b != a) & (b != c))
                blocks, lights = blocks + (len(b) if kind == 0 else 0), lights + (len(b) if kind else 0)
                if kind and own_light:
                    off += len(wrong)
                elif len(wrong):
                    i = int(wrong[0])
                    what = "" if kind == 0 else " in block " + str({int(numpy.frombuffer(seen[place][0], ">i4")[j]) for j in wrong[:200]})
                    problems.append(f"{len(wrong)} {part} differ in chunk {place}, first at {i & 15} {i >> 8} {i >> 4 & 15} from the bottom: {int(b[i])} instead of {int(a[i])}{what}")
        if any(" light differ" in problem for problem in problems) and patience:
            time.sleep(3)
            return self.settle(name, step + " later", False)
        if self.plan["keep"]:
            for file in files:
                shutil.copyfile(file, f"{file[:-4]}-{len(self.results):02}.kept")
        shot = f"/lab/{len(self.results):02}-{name}-{step.replace(' ', '-')}.png"
        client.say("shot " + shot)
        client.answer("saved")
        row = dict(step=step, client=name, seconds=round(time.monotonic() - begun), chunks=chunks, blocks=blocks, light=lights, light_off=off, problems=problems[:20], problem_count=len(problems),
                   **{k: state.get(k) for k in ("world", "loaded", "drawn", "packets_chunks", "packets_changes", "packets_lights", "packets_early", "first_early", "fps")})
        if state["packets_early"]:
            row["problems"].append(f"{state['packets_early']} changes arrived before their chunk so far: {state['first_early']}")
            row["problem_count"] += 1
        self.results.append(row)
        print(f"{row['seconds']:4} s {'FAIL' if row['problem_count'] else 'ok  '} {step}, {name}: {chunks} chunks, {state.get('drawn')} sections drawn in {state.get('world')}"
              + (f", the client's own light is off in {off} of {lights} places" if off else "")
              + "".join("\n     " + p[:600] for p in row["problems"][:4]), flush=True)

    def finished(self, what, count=9):
        for _ in range(count):
            self.server.answer(what)

    def close(self):
        for client in self.clients.values():
            if client.proc.poll() is None:
                client.say("quit")
        for child in (*self.clients.values(), self.server):
            if child is self.server and child.proc.poll() is None:
                child.say("stop")
            try:
                child.proc.wait(45)
            except subprocess.TimeoutExpired:
                child.proc.kill()
        self.screen.kill()


def read(file):
    data, at, chunks = Path(file).read_bytes(), 0, {}
    while at < len(data):
        x, z, sections = (int.from_bytes(data[at + 4 * i:at + 4 * i + 4], "big", signed=True) for i in range(3))
        at += 12
        blocks = data[at:at + sections * 4096 * 4]
        at += len(blocks)
        chunks[x, z] = blocks, data[at:at + sections * 4096]
        at += sections * 4096
    return chunks


def prepare(plan):
    """Makes the terrain, so that the check itself starts with chunks from the disk."""
    lab = Lab(plan)
    try:
        for area in ("overworld 0 0 11 11", f"overworld {NEAR[0]} {NEAR[1]} 11 11", f"overworld {FAR[0]} {FAR[1]} 11 11", "overworld -37 49 34 20", "the_nether 0 0 11 11", "the_end 0 0 11 11"):
            print("loaded", area, lab.server.ask("clientprobe load " + area, "loaded", 200), flush=True)
        time.sleep(5)
    finally:
        lab.close()


def inside(plan):
    if plan["prepare"]:
        return prepare(plan)
    lab, dice = Lab(plan), random.Random(plan["seed"])
    spot = lambda place, y=190: (place[0] * 16 + 8.5, y, place[1] * 16 + 8.5)
    try:
        for place in (NEAR, FAR):
            lab.server.say(f"clientprobe fill overworld {place[0]} {place[1]}")
        lab.finished("filled", 18)
        for name, view in zip(("RealA", "RealB"), (8, 6)[:plan["clients"]]):
            print(f"{name} joined after", round(time.monotonic() - begun), "s", {k: v for k, v in lab.join(name, view).items() if k in ("world", "loaded", "view")}, flush=True)
        names = list(lab.clients)

        def everyone(step, own_light=False):
            for name in names:
                lab.settle(name, step, own_light=own_light)

        def trip(world, x, y, z, wait=True):
            for name in names:
                lab.go(name, world, x, y, z, wait)

        everyone("joined")
        for part in plan["parts"]:
            {"travel": travel, "changes": changes, "explore": explore}[part](lab, dice, names, spot, everyone, trip)
    finally:
        lab.close()
        crashed = [c.name for c in lab.clients.values() if any("---- Minecraft Crash Report ----" in line or "Network Protocol Error" in line for line in c.lines)]
        errors = [line.strip()[:300] for c in (lab.server, *lab.clients.values()) for line in c.lines
                  if any(word in line for word in ("Exception", "Error sending packet", "Failed to handle packet", "/ERROR]")) and not known(line)]
        Path("/lab/result.json").write_text(json.dumps(dict(results=lab.results, crashed=crashed, errors=errors[:50])) + "\n")


def travel(lab, dice, names, spot, everyone, trip):
    trip("overworld", *spot(NEAR))
    everyone("teleport")

    # When the workers have other things to do, chunks wait longer, and everything after them has to wait as well
    lab.server.ask("clientprobe busy 60", "busy")
    # Blocks change all the time while everybody jumps back and forth, mostly before all chunks have arrived
    for place in (NEAR, FAR):
        lab.server.say(f"clientprobe churn overworld {place[0]} {place[1]} 240")
    for hop in range(14):
        trip("overworld", *spot((FAR, NEAR)[hop % 2]))
        time.sleep(dice.choice((.05, .1, .2, .4, .8, 1.3)))
    lab.finished("churned", 18)
    everyone("rapid teleports", own_light=True)
    trip("overworld", *spot(FAR))
    everyone("the other place")
    trip("overworld", *spot(NEAR))
    everyone("the same place, sent again")

    # Other worlds, where nothing is the same but the numbers of the chunks
    for world in ("the_nether", "the_end"):
        lab.server.say(f"clientprobe fill {world} 0 0")
        lab.finished("filled")
        lab.server.say(f"clientprobe churn {world} 0 0 120")
    for world, y in (("the_nether", 80), ("overworld", 190), ("the_end", 100), ("the_nether", 80), ("the_end", 100), ("overworld", 190)):
        trip(world, 8.5, y, 8.5)
        time.sleep(dice.choice((.05, .3, .9)))
    lab.finished("churned", 18)
    everyone("quick world changes")
    for world, y in (("the_nether", 80), ("the_end", 100)):
        trip(world, 8.5, y, 8.5)
        everyone(world)


def changes(lab, dice, names, spot, everyone, trip):
    # The game's own prediction, and what the server says about it
    trip("overworld", *spot(NEAR))
    for name in names:
        lab.settle(name, "before own changes")
        x, z = NEAR[0] * 16 + 4, NEAR[1] * 16 + 6 * names.index(name) + 2
        for i in range(6):
            lab.server.ask(f"clientprobe set overworld {x + i} 186 {z} stone", "set")
        lab.go(name, "overworld", x + 2.5, 188, z + 2.5)
        time.sleep(1)
        for i in range(6):
            lab.clients[name].ask(f"{'place' if i % 2 else 'break'} {x + i} 186 {z}")
            did = lab.server.answer(("broke", "placed")[i % 2])
            if did != f"{x + i} {186 + i % 2} {z}":
                raise SystemExit(f"Something else happened: {did}")
    everyone("own changes")

    # A chunk that is sent again must be the current one, also when it was kept compressed
    x, y, z = NEAR[0] * 16 + 9, 150, NEAR[1] * 16 + 9
    for number, block in enumerate(("same", "same", "glowstone", "same", "gold_block", "glowstone", "air", "air")):
        trip("overworld", *spot(FAR))
        time.sleep(.6)
        if block != "same":
            lab.server.ask(f"clientprobe set overworld {x} {y} {z} {block}", "set")
        if number in (5, 6):
            lab.server.say(f"sugarcane set server networking.compress-on-workers {'true' if number == 6 else 'false'}")
        trip("overworld", *spot(NEAR))
        everyone(f"came back {number} {block}")


def explore(lab, dice, names, spot, everyone, trip):
    # Exploring, a bit faster than an elytra with rockets
    start = spot((-60, 40), 140)
    trip("overworld", *start)
    for step in range(60):
        trip("overworld", start[0] + step * 12, start[1], start[2] + step * 5, False)
        time.sleep(.15)
    everyone("explored")
    for step in range(60):
        trip("overworld", start[0] + (59 - step) * 12, start[1], start[2] + (59 - step) * 5, False)
        time.sleep(.05)
    everyone("explored, back at the start")


def known(line):
    """There is no network, no account and no sound."""
    return line.strip().startswith("at ") or any(text in line for text in ("UnknownHost", "authlib", "Failed to retrieve", "OpenAL", "openal", "SoundEngine", "narrator", "Narrator", "Failed to parse packetevents version", "Realms", "realms", "profile", "Profile",
                                         "Could not determine local host", "HttpUtil", "yggdrasil", "Yggdrasil", "ConnectException", "public keys", "user properties", "telemetry"))


# Outside the sandbox -----------------------------------------------------------------------------------------------------

def main():
    if sys.argv[1:2] == ["--inside"]:
        return inside(json.loads(sys.argv[2]))
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("eula", type=Path, help="an accepted eula.txt")
    parser.add_argument("server", type=lambda p: Path(p).resolve(), help="a server folder prepared with -Dpaperclip.patchonly=true")
    parser.add_argument("launcher", type=lambda p: Path(p).expanduser().resolve(), help="a folder with the libraries/ and assets/ of a launcher that has installed 26.4.1")
    parser.add_argument("version", type=lambda p: Path(p).expanduser().resolve(), help="Mojang's 26.4.1.json from that launcher")
    parser.add_argument("out", type=lambda p: Path(p).resolve(), help="new folder for the logs and pictures")
    parser.add_argument("--world", type=lambda p: Path(p).resolve(), required=True, help="where to keep the terrain. It is made on the first run")
    parser.add_argument("--clients", type=int, choices=(1, 2), default=2)
    parser.add_argument("--parts", choices=("travel", "changes", "explore"), nargs="+", default=["travel", "changes", "explore"], help="run them side by side with a folder each to save time")
    parser.add_argument("--keep", action="store_true", help="keep all blocks and light that were compared, for a closer look")
    parser.add_argument("--threshold", type=int, default=256, help="network-compression-threshold of the server")
    parser.add_argument("--seed", type=int, default=1, help="for the pauses between teleports")
    parser.add_argument("--java", action="append", default=[], help="a flag for the server, such as --java=-DPaper.WorkerThreadCount=1")
    parser.add_argument("--packet-plugins", type=lambda p: Path(p).resolve(), nargs="+", default=[])
    args = parser.parse_args()
    os.umask(0o077)
    version = json.loads(args.version.read_text())
    if version["id"] != "26.4.1":
        parser.error("This is " + version["id"])
    libraries = args.launcher / "libraries"
    wanted = [lib["downloads"]["artifact"]["path"] for lib in version["libraries"]
              if not any(r["action"] == "allow" and r.get("os", {}).get("name", "linux") != "linux" for r in lib.get("rules", [])) and "aarch" not in lib["name"]]
    client = next(libraries.glob("net/minecraft/26.4.1/*.jar"))
    if subprocess.run(["sha1sum", client], capture_output=True, text=True, check=True).stdout.split()[0] != version["downloads"]["client"]["sha1"]:
        parser.error(f"{client} is not Mojang's client")
    args.out.mkdir()
    agent, probe = args.out / "agent", args.out / "probe"
    (server_jar,) = args.server.glob("versions/*/*.jar")

    def build(source, folder, classpath, files, jar, manifest=None):
        java = lambda *cmd: subprocess.run(list(map(str, cmd)), check=True, env={k: v for k, v in os.environ.items() if k != "JAVA_TOOL_OPTIONS"})
        java("javac", "-nowarn", "-proc:none", "--release", "25", "-cp", os.pathsep.join(map(str, classpath)), "-d", folder, source)
        for name, text in files.items():
            (folder / name).write_text(text)
        java("jar", "--create", "--file", jar, *(["--manifest", folder / manifest] if manifest else []), "-C", folder, ".")

    build(HERE / "ClientAgent.java", agent, [client, *(libraries / path for path in wanted)], {"m": "Premain-Class: lab.ClientAgent\n"}, args.out / "agent.jar", "m")
    build(HERE / "ClientProbe.java", probe, [server_jar, *(args.server / "libraries").rglob("*.jar")],
          {"plugin.yml": "name: ClientProbe\nversion: '1'\nmain: lab.ClientProbe\napi-version: '26.4'\nfolia-supported: true\ncommands: {clientprobe: {}}\n"}, args.out / "ClientProbe.jar")
    server = args.out / "server"
    (server / "plugins").mkdir(parents=True)
    for part in ("cache", "libraries", "versions"):
        shutil.copytree(args.server / part, server / part, copy_function=os.link)
    shutil.copyfile(args.server / "server.jar", server / "server.jar")
    shutil.copyfile(args.eula, server / "eula.txt")
    for jar in (args.out / "ClientProbe.jar", *args.packet_plugins):
        shutil.copyfile(jar, server / "plugins" / jar.name)
    (server / "server.properties").write_text(PROPERTIES.format(threshold=args.threshold))
    plan = dict(classpath=os.pathsep.join(f"/libraries/{path}" for path in [*wanted, client.relative_to(libraries)]), assets=version["assetIndex"]["id"],
                clients=args.clients, parts=args.parts, keep=args.keep, seed=args.seed, java=args.java, prepare=not args.world.exists())
    box = ["bwrap", "--unshare-all", "--die-with-parent", "--new-session", "--clearenv", "--ro-bind", "/usr", "/usr", "--symlink", "usr/lib", "/lib",
           "--symlink", "usr/lib", "/lib64", "--symlink", "usr/bin", "/bin", "--proc", "/proc", "--dev", "/dev", "--tmpfs", "/tmp",
           "--setenv", "PATH", "/usr/lib/jvm/java-25-openjdk/bin:/usr/bin", "--setenv", "LANG", "C.UTF-8", "--setenv", "HOME", "/lab",
           "--ro-bind", "/etc/java25-openjdk", "/etc/java25-openjdk", "--ro-bind", "/etc/hosts", "/etc/hosts", "--ro-bind", "/etc/fonts", "/etc/fonts", "--hostname", "localhost",
           "--ro-bind", HERE / "check_client.py", "/test/check.py", "--ro-bind", args.out / "agent.jar", "/test/agent.jar",
           # Only the public game files. The accounts of the launcher stay outside
           "--ro-bind", libraries, "/libraries", "--ro-bind", args.launcher / "assets", "/assets", "--bind", args.out, "/lab", "--chdir", "/lab"]
    if plan["prepare"]:
        subprocess.run([*map(str, box), "/usr/bin/python3", "-Bu", "/test/check.py", "--inside", json.dumps(plan)], check=True)
        (args.out / "server.log").rename(args.out / "terrain.log")
        (server / "world").rename(args.world)
        plan["prepare"] = False
    shutil.copytree(args.world, server / "world")
    subprocess.run([*map(str, box), "/usr/bin/python3", "-Bu", "/test/check.py", "--inside", json.dumps(plan)], check=True)
    result = json.loads((args.out / "result.json").read_text())
    for part in ("cache", "libraries", "versions", "world"):
        shutil.rmtree(server / part, ignore_errors=True)
    for file in args.out.glob("*.bin"):
        file.unlink()
    failed = [row for row in result["results"] if row["problem_count"]]
    if failed or result["crashed"] or result["errors"] or len(result["results"]) < 3 * args.clients:
        raise SystemExit(f"FAIL {len(failed)} of {len(result['results'])} steps, crashed: {result['crashed']}, errors: {result['errors'][:8]}")
    print(f"PASS {len(result['results'])} looks at the world, {sum(r['blocks'] for r in result['results']):,} blocks and their light are the same on both sides")


begun = time.monotonic()
if __name__ == "__main__":
    main()
