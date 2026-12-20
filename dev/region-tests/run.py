#!/usr/bin/env python3
"""Check the compiled 26.4.1 fork with an isolated world and a single loopback client."""
import argparse
import asyncio
import hashlib
import json
import os
import re
import shutil
import socket
import subprocess
import zipfile
from pathlib import Path

from client import Client, java_uuid

ROOT = Path(__file__).resolve().parent
PROPERTIES = """server-ip=127.0.0.1
server-port=0
online-mode=true
level-seed=264115
level-type=minecraft:flat
generate-structures=false
view-distance=3
simulation-distance=3
pause-when-empty-seconds=-1
spawn-protection=0
difficulty=peaceful
enable-rcon=false
enable-query=false
generator-settings={"biome":"minecraft:plains","layers":[{"height":1,"block":"minecraft:bedrock"},{"height":2,"block":"minecraft:dirt"},{"height":1,"block":"minecraft:grass_block"}]}
"""


def digest(file):
    with file.open("rb") as stream:
        return hashlib.file_digest(stream, "sha256").hexdigest()


MC_SHA = "ca9ff6a1b27e603d4abb3660eb00884019675471f8cfe99a4f4659d2c79ffa96"


def check_version(server, mojang):
    with zipfile.ZipFile(server) as clip:
        pin = clip.read("META-INF/download-context").decode().split()[0]
    if pin != MC_SHA or digest(mojang) != MC_SHA:
        raise ValueError("Both the Paperclip server and Mojang input must be 26.4.1")


JAVA = ["java", "-XX:ActiveProcessorCount=8", "-Xms512m", "-Xmx2200m",
        "-Dterminal.jline=false", "-Dterminal.ansi=false", "-Djava.awt.headless=true"]


def require(ok, msg):
    if not ok:
        raise AssertionError(msg)


async def initialize(out, server):
    proc = await asyncio.create_subprocess_exec(*JAVA, "-jar", server, "nogui", cwd=out,
            stdin=asyncio.subprocess.PIPE, stdout=asyncio.subprocess.PIPE, stderr=asyncio.subprocess.STDOUT)
    try:
        # Exercise stdin arriving before the respawn dimension is available.
        proc.stdin.write(b"stop\n")
        ready = False
        async with asyncio.timeout(140):
            with (out / "init.log").open("wb") as log:
                async for line in proc.stdout:
                    log.write(line)
                    if b"Done (" in line and b"For help" in line:
                        ready = True
                    require(b" ERROR]" not in line, line)
            require(await proc.wait() == 0 and ready, "world initialization failed")
    finally:
        if proc.returncode is None:
            proc.kill()
            await proc.wait()


REGION_THREADS = 4


def configure_workers(out, *, config_version=32):
    # The automatic CPU heuristic can select a single worker inside a small lab.
    # Create only in the newly allocated disposable world.
    config = out / "config"
    config.mkdir(exist_ok=True)
    with (config / "paper-global.yml").open("x") as file:
        file.write(f"_version: {config_version}\nthreaded-regions:\n  threads: {REGION_THREADS}\n")


def prepare(out, server, eula, mc):
    require("eula=true" in eula.read_text().splitlines(), "supply an accepted EULA file")
    check_version(server, mc)
    out.mkdir(parents=True, exist_ok=False)
    configure_workers(out)
    (out / "cache").mkdir()
    plugins = out / "plugins"
    plugins.mkdir()
    shutil.copyfile(mc, out / "cache/mojang_26.4.1.jar")
    shutil.copyfile(eula, out / "eula.txt")
    with socket.socket() as sock:
        sock.bind(("127.0.0.1", 0))
        port = sock.getsockname()[1]
    player = {"name": "Machine", "uuid": str(java_uuid(b"OfflinePlayer:Machine"))}
    (out / "whitelist.json").write_text(json.dumps([player]))
    props = PROPERTIES.replace("server-port=0", f"server-port={port}").replace("online-mode=true", "online-mode=false")
    (out / "server.properties").write_text(props.replace("view-distance=3", "view-distance=9")
        + "network-compression-threshold=-1\nenforce-secure-profile=false\nwhite-list=true\nrate-limit=0\n")
    subprocess.run(JAVA + ["-Dpaperclip.patchonly=true", "-jar", server], check=True, cwd=out, timeout=180)
    # Let the server create complete world data before overriding its dimension settings.
    asyncio.run(initialize(out, server))
    # Loading a second dimension must not overwrite the overworld ticket timeouts.
    for dimension in ("the_nether", "the_end"):
        config = out / "world/dimensions/minecraft" / dimension / "paper-world.yml"
        require(config.is_file(), "dimension did not generate")
        config.write_text("_version: 33\nchunks:\n  delay-chunk-unloads-by: 30s\n  delay-view-distance-unloads-by: 45s\n")
    cp = os.pathsep.join(str(p) for folder in ("libraries", "versions") for p in sorted((out / folder).rglob("*.jar")))
    build = out / "classes"
    subprocess.run(["javac", "-proc:none", "-cp", cp, "-d", build, ROOT / "Lab.java"], check=True)
    subprocess.run(["java", "-cp", cp, ROOT / "LongArrayCheck.java"], check=True, cwd=out)
    (build / "plugin.yml").write_text("name: Lab\nversion: '1'\nmain: lab.Lab\napi-version: '26.4.1'\nfolia-supported: true\n")
    subprocess.run(["jar", "cf", plugins / "Lab.jar", "-C", build, "."], check=True)
    pulse = out / "pulse"
    subprocess.run(["javac", "-proc:none", "-cp", cp, "-d", pulse, ROOT / "GlobalTimers.java",
                    ROOT / "LegacyPulse.java"], check=True)
    (pulse / "plugin.yml").write_text("name: LegacyPulse\nversion: '1'\nmain: lab.timer.LegacyPulse\n"
                                      "api-version: '26.4.1'\nfolia-supported: true\n")
    subprocess.run(["jar", "cf", plugins / "LegacyPulse.jar", "-C", pulse, "."], check=True)
    return port


class Run:
    def record_workers(self, line):
        workers = re.search(r"\[TickRegionScheduler\] Initialized \S+ scheduler entry with (\d+) target thread", line)
        if workers:
            self.results["region_threads"] = int(workers[1])

    def __init__(self, args):
        self.out, self.server = args.out, args.server
        self.port = prepare(self.out, self.server, args.eula, args.mojang)
        self.clients = []
        self.events = []
        self.errors = []
        self.queue = asyncio.Queue()
        self.results = {"status": "FAIL", "minecraft": "26.4.1", "server_sha256": digest(self.server),
                        "events": self.events, "errors": self.errors}

    async def watch(self):
        with (self.out / "console.log").open("wb") as log:
            async for line in self.proc.stdout:
                log.write(line)
                log.flush()
                text = line.decode(errors="replace").strip()
                self.record_workers(text)
                if " ERROR]" in text or "Could not pass event" in text or "generated an exception" in text:
                    self.errors.append(text)
                    self.queue.put_nowait("FAIL " + text)
                if "[LegacyPulse] PULSE_" in text:
                    self.events.append(text.split("[LegacyPulse] ", 1)[1])
                if "[Lab] LAB " in text:
                    s = text.split("[Lab] LAB ", 1)[1]
                    self.events.append(s)
                    print(s, flush=True)
                    self.queue.put_nowait(s)
                if "Done (" in text and "For help" in text:
                    self.queue.put_nowait("READY")
            self.queue.put_nowait("EXIT")

    async def wait(self, prefix, timeout=24):
        async with asyncio.timeout(timeout):
            while True:
                for c in self.clients:
                    if not c.closed and c.task.done():
                        c.task.result()
                        raise RuntimeError("lost " + c.name)
                try:
                    s = await asyncio.wait_for(self.queue.get(), .2)
                except TimeoutError:
                    continue
                if s.startswith(prefix):
                    return s
                require(not s.startswith(("FAIL", "EXIT")), s)

    async def player(self, name):
        c = Client(name, self.port)
        self.clients.append(c)
        await c.connect()
        await self.wait("JOIN " + name)
        return c

    async def leave(self, c):
        c.close()
        self.events.append("SOCKET_CLOSE " + c.name)
        await self.wait("ABSENT " + c.name + " true")
        await c.task

    async def exercise(self):
        await self.wait("READY", 130)
        require("ENABLED" in self.events, "fixture did not load")
        client = await self.player("Machine")
        await self.wait("ARROW retained")
        await self.wait("VILLAGERS ticked")
        await self.wait("PEARL recovered")
        await self.wait("RESUMED", 45)
        await self.leave(client)
        for prefix in ("PULSE_NATIVE_DENIED", "PULSE_ROTATED period=2", "PULSE_DISABLED ticks="):
            require(sum(e.startswith(prefix) for e in self.events) == 1, "missing lifecycle event " + prefix)
        require(not any(e.startswith("PULSE_STALE") for e in self.events), "stale callback")
        samples = [s for s in self.events if s.startswith("BURN far") and not s.startswith("BURN far1 ")]
        require(len(samples) == 28 and all("loaded=true level=BORDER" in s for s in samples)
                and len({s.split("fuel=")[1] for s in samples}) == 1,
                "machine continued ticking beyond simulation distance")

    async def run(self):
        self.proc = await asyncio.create_subprocess_exec(*JAVA, "-jar", self.server, "nogui", cwd=self.out,
                    stdin=asyncio.subprocess.PIPE, stdout=asyncio.subprocess.PIPE, stderr=asyncio.subprocess.STDOUT)
        watcher = asyncio.create_task(self.watch())
        try:
            await self.exercise()
            require(self.results.get("region_threads") == REGION_THREADS, "unexpected region worker count")
            self.results["status"] = "PASS"
        except Exception as exc:
            self.results["failure"] = repr(exc)
            raise
        finally:
            for c in self.clients:
                c.close()
            if self.proc.returncode is None:
                self.proc.stdin.write(b"stop\n")
                try:
                    await asyncio.wait_for(self.proc.wait(), 65)
                except TimeoutError:
                    self.proc.kill()
                    await self.proc.wait()
            await watcher
            self.results["clients"] = [dict(name=c.name, positions=c.positions) for c in self.clients]
            self.results["exit"] = self.proc.returncode
            if self.proc.returncode or self.errors or any(s.startswith("FAIL") for s in self.events):
                self.results["status"] = "FAIL"
            (self.out / "result.json").write_text(json.dumps(self.results, indent=2) + "\n")
        require(self.results["status"] == "PASS", self.errors)
        print("PASS", self.server)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    for name in ("server", "mojang", "eula", "out"):
        parser.add_argument(name, type=lambda path: Path(path).resolve())
    run = Run(parser.parse_args())
    asyncio.run(run.run())
