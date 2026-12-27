#!/usr/bin/env python3
"""Boot fresh loopback servers. Requires three original plugin jars, never a live server directory."""
import argparse
import asyncio
import json
import math
import os
from pathlib import Path
import shutil
import socket
import struct
import subprocess
import sys
from zipfile import ZipFile

from fingerprint import fingerprint
ROOT = Path(__file__).resolve().parent
sys.path.insert(0, str(ROOT.parent / "region-tests"))
from run import JAVA, PROPERTIES, Run, check_version, configure_workers, digest, require
from client import Client, java_uuid

MC = "26.4.1"
NAMES = ("tps-hud", "no-enderman-grief", "WorldEditHotKey")
CHANNELS = ("tpshud:handshake", "tpshud:tps")


def prepare(a):
    out = a.out
    require("eula=true" in a.eula.read_text().splitlines(), "supply an accepted EULA file")
    check_version(a.server, a.mojang)
    out.mkdir(parents=True, exist_ok=False)
    configure_workers(out)
    for folder in ("cache", "plugins"):
        (out / folder).mkdir()
    shutil.copyfile(a.mojang, out / f"cache/mojang_{MC}.jar")
    shutil.copyfile(a.eula, out / "eula.txt")
    with socket.socket() as sock:
        sock.bind(("127.0.0.1", 0))
        port = sock.getsockname()[1]
    players = [{"name": n, "uuid": str(java_uuid(("OfflinePlayer:" + n).encode()))}
               for n in ("Retire", "Travel", "Stay")]
    (out / "whitelist.json").write_text(json.dumps(players))
    props = PROPERTIES.replace("server-port=0", f"server-port={port}").replace("online-mode=true", "online-mode=false")
    (out / "server.properties").write_text(props + "network-compression-threshold=-1\nenforce-secure-profile=false\n"
                                          "white-list=true\nrate-limit=0\n")
    subprocess.run(JAVA + ["-Dpaperclip.patchonly=true", "-jar", a.server], cwd=out, check=True, timeout=180)
    cp = os.pathsep.join(str(p) for folder in ("libraries", "versions") for p in sorted((out / folder).rglob("*.jar")))
    for name, extra in (("Observer", "folia-supported: true\ncommands:\n  finishprobe: {}\n"),
                        ("LegacyProbe", "commands:\n  '/redo': {}\n")):
        classes = out / name
        subprocess.run(["javac", "-proc:none", "-cp", cp, "-d", classes, ROOT / (name + ".java")], check=True)
        (classes / "plugin.yml").write_text(f"name: {name}\nversion: '1'\nmain: probe.{name}\napi-version: '{MC}'\n" + extra)
        subprocess.run(["jar", "cf", out / "plugins" / (name + ".jar"), "-C", classes, "."], check=True)
    for name, source in zip(NAMES, (a.hud, a.pack, a.hotkey)):
        shutil.copyfile(source, out / "plugins" / (name + ".jar"))
    if a.case == "strict":
        # Without this line the default is automatic admission.
        config = "admission.default=strict\n"
    else:
        config = "".join(n + "=reviewed\n" for n in NAMES)
        config += "LegacyProbe=owner-timers:" + fingerprint(out / "plugins/LegacyProbe.jar") + "\n"
    (out / "config/sugarcane-legacy.properties").write_text(config)
    if a.case == "drift":
        for name in (*NAMES, "LegacyProbe"):
            with ZipFile(out / "plugins" / (name + ".jar"), "a") as jar:
                jar.writestr("modified.txt", b"changed after review")
    return port


class Check(Run):
    def __init__(self, args):
        self.out, self.server, self.case = args.out, args.server, args.case
        self.port = prepare(args)
        self.clients, self.errors, self.events = [], [], []
        self.queue = asyncio.Queue()
        self.results = {"status": "FAIL", "minecraft": MC, "case": self.case, "server_sha256": digest(self.server),
                        "plugins": {p.stem: digest(p) for p in (self.out / "plugins").glob("*.jar")},
                        "events": self.events, "errors": self.errors}

    async def watch(self):
        with (self.out / "console.log").open("wb") as log:
            async for line in self.proc.stdout:
                log.write(line)
                log.flush()
                s = line.decode(errors="replace").strip()
                self.record_workers(s)
                if self.case != "positive" and "not marked as supporting Folia" in s:
                    if " ERROR]" in s:
                        self.events.append("REJECTED " + s.split("Could not load plugin")[-1])
                    continue
                if any(term in s for term in (" ERROR]", "Could not pass event", "generated an exception",
                                               "failed to execute", "Exception in thread", "AssertionError")):
                    self.errors.append(s)
                    self.queue.put_nowait("FAIL " + s)
                if "Jar fingerprint mismatch" in s:
                    self.events.append("MISMATCH " + s)
                if "[Observer] LAB " in s or "[LegacyProbe] LAB " in s:
                    msg = s.split("] LAB ", 1)[1]
                    print(msg, flush=True)
                    self.events.append(msg)
                    self.queue.put_nowait(msg)
                if "Done (" in s and "For help" in s:
                    self.queue.put_nowait("READY")
            self.queue.put_nowait("EXIT")

    async def seen(self, msg, timeout=20):
        if not any(s.startswith(msg) for s in self.events):
            await self.wait(msg, timeout)

    async def player(self, name):
        c = Client(name, self.port, CHANNELS)
        self.clients.append(c)
        await c.connect()
        await self.seen("JOIN " + name)
        return c

    async def exercise(self):
        await self.wait("READY", 130)
        await self.seen("NATIVE_DENIED")
        if self.case != "positive":
            require(not any(e.startswith("ENABLED ") for e in self.events), "unexpected admission")
            require(any(e.startswith("HOLDABLE ") and e != "HOLDABLE 0" for e in self.events), "missing vanilla tag")
            for name in (*NAMES, "LegacyProbe"):
                require(any(e.startswith("REJECTED ") and name in e for e in self.events), "missing rejection " + name)
                if self.case == "drift":
                    require(any(e.startswith("MISMATCH ") and name in e for e in self.events), "missing mismatch " + name)
            return
        for name in (*NAMES, "LegacyProbe"):
            require("ENABLED " + name in self.events, "missing " + name)
        require("HOLDABLE 0" in self.events, "pack did not replace the vanilla tag")
        await self.seen("ROTATED")
        short = await self.player("Retire")
        short.close()
        await short.task
        stay = await self.player("Stay")
        travel = await self.player("Travel")
        for marker in ("HOTKEY", "COMMAND", "BLOCK", "CHUNK", "ARRIVED 4096", "DENIED foreign callback",
                       "DENIED async task", "DENIED callSyncMethod", "DENIED missing owner"):
            await self.seen(marker)
        inventory = ("INVENTORY open", "INVENTORY click", "INVENTORY drag", "INVENTORY close")
        for marker in inventory:
            await self.seen(marker)
        await asyncio.sleep(3.3)
        require(any(abs(x - 4096.5) < 0.1 and abs(z - 4096.5) < 0.1 for x, y, z in travel.positions),
                "wire destination")
        for client in (stay, travel):
            handshakes = [b for key, b in client.payloads if key == CHANNELS[0]]
            samples = [b for key, b in client.payloads if key == CHANNELS[1]]
            require(handshakes == [b""] and len(samples) >= 2, (client.name, client.payloads))
            for b in samples:
                value, pad = struct.unpack(">dB", b)
                require(math.isfinite(value) and value >= 0 and pad == 0, "invalid HUD sample")
            self.events.append(f"HUD {client.name} handshake=1 samples={len(samples)}")
        self.proc.stdin.write(b"finishprobe\n")
        await self.seen("DISABLED")
        require("UNBOUND_DENIED" in self.events, "unbound scheduler check")
        counts = [len(c.payloads) for c in (stay, travel)]
        await asyncio.sleep(1.4)
        require(counts == [len(c.payloads) for c in (stay, travel)], "HUD continued sending after disable")
        require(self.events.count("ROTATED") == 1, "repeating consumer did not self-cancel")
        for marker in inventory:
            require(self.events.count(marker) == 1, "repeated " + marker)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    for name in ("server", "mojang", "eula", "hud", "pack", "hotkey", "out"):
        parser.add_argument(name, type=lambda s: Path(s).resolve())
    parser.add_argument("--case", choices=("positive", "strict", "drift"), default="positive")
    check = Check(parser.parse_args())
    asyncio.run(check.run())
