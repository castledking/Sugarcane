#!/usr/bin/env python3
"""Exercise the unmodified 26.4.1 SF plugins in a new disposable world, with no SF data."""
import argparse
import asyncio
import json
import os
from pathlib import Path
import shutil
import socket
import struct
import subprocess
import sys

HERE = Path(__file__).resolve().parent
sys.path.insert(0, str(HERE.parent / "region-tests"))
from client import string, take, var
from run import JAVA, PROPERTIES, Run, check_version, configure_workers, digest, java_uuid, require

JARS = ("mace-glitch-fix-1.3.1.jar", "TradableClaimBlocks-1.0.jar", "GriefPrevention3D-Universal-19.3.2.jar",
        "ImageMOTD-1.1.0.jar")


class Check(Run):
    def __init__(self, args):
        self.out, self.server = out, server = args.out, args.server
        require("eula=true" in args.eula.read_text().splitlines(), "accepted EULA required")
        check_version(server, args.mojang)
        out.mkdir(parents=True, exist_ok=False, mode=0o700)
        configure_workers(out)
        for folder in ("plugins", "cache"):
            (out / folder).mkdir()
        shutil.copyfile(args.mojang, out / "cache/mojang_26.4.1.jar")
        shutil.copyfile(args.eula, out / "eula.txt")
        for name in JARS:
            shutil.copyfile(args.plugins / name, out / "plugins" / name)
        (out / "config/sugarcane-legacy.properties").write_text("mace-glitch-fix=reviewed\nTradableClaimBlocks=reviewed\nImageMOTD=reviewed\n")
        self.veto = getattr(args, "teleport_veto", False)
        if self.veto:
            JAVA.append("-Dsf.testVeto=true")
            with (out / "config/sugarcane-legacy.properties").open("a") as config:
                config.write("bridge.player-teleport-veto=true\n")
        motd = out / "plugins/ImageMOTD"
        motd.mkdir()
        (motd / "config.yml").write_text("banner:\n  min-protocol: 774\n  max-protocol: 774\n"
                                       "fallback:\n  mode: TEXT\n  text-line-1: SugarcaneFallback\n")
        (motd / "motd.json").write_text(json.dumps({"text": "SugarcaneBanner"}))
        with socket.socket() as sock:
            sock.bind(("127.0.0.1", 0))
            self.port = sock.getsockname()[1]
        props = PROPERTIES.replace("server-port=0", f"server-port={self.port}").replace("online-mode=true", "online-mode=false")
        (out / "server.properties").write_text(props + "network-compression-threshold=-1\nenforce-secure-profile=false\n"
                                              "white-list=true\nrate-limit=0\n")
        (out / "whitelist.json").write_text(json.dumps([dict(name="Probe", uuid=str(java_uuid(b"OfflinePlayer:Probe")))]))
        JAVA.append("-Dsf.disposable=true")
        subprocess.run(JAVA + ["-Dpaperclip.patchonly=true", "-jar", server], check=True, cwd=out, timeout=180)
        cp = os.pathsep.join(str(p) for f in ("libraries", "versions", "plugins") for p in sorted((out / f).rglob("*.jar")))
        classes = out / "classes"
        subprocess.run(["javac", "-proc:none", "-cp", cp + os.pathsep + str(args.annotations), "-d", classes, HERE / "Lab.java"], check=True)
        (classes / "plugin.yml").write_text("name: Lab\nversion: '1'\nmain: sf.Lab\napi-version: '26.4.1'\n"
            "folia-supported: true\ndepend: [mace-glitch-fix, TradableClaimBlocks, GriefPrevention3D, ImageMOTD]\n")
        subprocess.run(["jar", "cf", out / "plugins/Lab.jar", "-C", classes, "."], check=True)
        self.clients, self.events, self.errors = [], [], []
        self.queue = asyncio.Queue()
        self.results = {"status": "FAIL", "minecraft": "26.4.1", "server_sha256": digest(server),
                        "jars": {n: digest(out / "plugins" / n) for n in JARS},
                        "events": self.events, "errors": self.errors}

    async def ping(self, protocol):
        async with asyncio.timeout(5):
            reader, writer = await asyncio.open_connection("127.0.0.1", self.port)
            try:
                packet = var(0) + var(protocol) + string("127.0.0.1") + struct.pack(">H", self.port) + var(1)
                writer.write(var(len(packet)) + packet + var(1) + var(0))
                await writer.drain()
                size = 0
                for i in range(5):
                    value = (await reader.readexactly(1))[0]
                    size |= (value & 127) << (7 * i)
                    if value < 128:
                        break
                require(0 < size < 1 << 20, "bad status packet length")
                code, payload = take(await reader.readexactly(size))
                length, data = take(payload)
                require(code == 0 and length == len(data), "bad status packet")
                response = json.loads(data)
                description = json.dumps(response["description"])
                expected = "SugarcaneBanner" if protocol == 774 else "SugarcaneFallback"
                require(expected in description, f"protocol {protocol} expected {expected}, got {description[:120]}")
                require(response["version"]["protocol"] == 779, "server version changed")
            finally:
                writer.close()
                await writer.wait_closed()

    async def exercise(self):
        await self.wait("READY", 140)
        require("ENABLED" in self.events, "lab did not load")
        await asyncio.gather(*(self.ping(p) for p in (774, 779, 779, 774)))
        self.events.append("MOTD protocol 774 banner, 779 fallback, concurrent requests")
        player = await self.player("Probe")
        await self.wait("FINISHED", 40)
        if self.veto:
            xs = [int(x) for x, _, _ in player.positions]
            require(4096 in xs and not set(xs).intersection({1024, 2048, 3072, 7168}), "unexpected wire positions")
            require(any(s.startswith("TRANSFER ") for s in self.events), "missing transfer counts")
        require(any(s.startswith("MACE ") for s in self.events) and any(s.startswith("CLAIMS ") for s in self.events),
                "missing behavior checks")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    for name in ("server", "mojang", "eula", "plugins", "annotations", "out"):
        parser.add_argument(name, type=lambda s: Path(s).resolve())
    parser.add_argument("--teleport-veto", action="store_true")
    check = Check(parser.parse_args())
    asyncio.run(check.run())
