"""Protocol 779 non-operator reward trial. Run only in boot.py's loopback namespace."""
import asyncio
import json
import os
from pathlib import Path
import re
import socket
import struct
import sys

from client import Client, string, take, var


class Guest(Client):
    def __init__(self, name):
        super().__init__(name, 25566)
        self.menu = self.state_id = 0
        self.title = ""
        self.loaded = False

    def observe_play(self, pid, data):
        if pid == 61:  # open_screen
            self.menu, rest = take(data)
            self.title = " ".join(s.decode() for s in re.findall(rb"[ -~]{3,}", rest))
            self.loaded = False
        elif pid == 18:  # container_close
            self.menu = 0
        elif pid in (19, 21):  # container_set_content, container_set_slot
            menu, rest = take(data)
            if menu and menu == self.menu:
                self.state_id, rest = take(rest)
                if pid == 19:
                    self.loaded = take(rest)[0] > 36

    async def probe(self, command, expected=None):
        if self.menu:
            self.send(19, var(self.menu))
            self.menu = 0
            await asyncio.sleep(.6)
        self.send(7, string(command))
        await self.writer.drain()
        await asyncio.sleep(2)
        if self.task.done():
            raise RuntimeError("Guest disconnected")
        matched = bool(expected and self.menu and self.loaded and expected in self.title)
        clicked = False
        if command == "daily" and matched and "Rewards+" in self.title:
            # Left-click day one in slot zero, with an empty cursor and no predicted changes.
            self.send(18, var(self.menu)+var(self.state_id)+struct.pack(">hb", 0, 0)+var(0)+b"\0\0")
            await self.writer.drain()
            clicked = True
            await asyncio.sleep(1.6)
        return dict(position=list(self.positions[-1]), menu=matched, clicked=clicked)


async def exercise(server, phase):
    async def console(line):
        server.stdin.write((line+"\n").encode())
        await server.stdin.drain()
        await asyncio.sleep(1)

    a, b = Guest("FieldTest"), Guest("RidgeTest")
    data = {}
    try:
        for c in (a, b):
            await c.connect()
            async with asyncio.timeout(25):
                while not c.positions:
                    if c.task.done():
                        raise RuntimeError("No spawn")
                    await asyncio.sleep(.1)
        await asyncio.sleep(2)
        await console("lp user RidgeTest permission set daily.claim true")
        for c, x in ((a, 4104.5), (b, 12296.5)):
            await console(f"minecraft:tp {c.name} {x} -60 8.5 0 0")
        await asyncio.sleep(3)
        kit = "advancedkits:kit Snowman"
        data["kit"], data["skills"] = await asyncio.gather(a.probe(kit), b.probe("skills", "Your Skills"))
        data["kit_again"], data["daily"] = await asyncio.gather(a.probe(kit), b.probe("daily", "Daily"))
        data["daily_again"] = await b.probe("daily", "Daily")
        await console("minecraft:clear RidgeTest minecraft:diamond 0")
        await console("minecraft:clear FieldTest minecraft:snowball 0")
        data["online"] = [not c.task.done() for c in (a, b)]
        Path(phase+"-rewards.json").write_text(json.dumps(data, indent=2))
    finally:
        for c in (a, b):
            if hasattr(c, "task"):
                c.close()
                await asyncio.gather(c.task, return_exceptions=True)
        await asyncio.sleep(2)


async def main():
    if {s[1] for s in socket.if_nameindex()} != {"lo"} or os.getuid() == 0 or Path.cwd() != Path("/lab"):
        raise RuntimeError("Expected the private server namespace")
    server = await asyncio.create_subprocess_exec(*sys.argv[2:], stdin=asyncio.subprocess.PIPE,
        stdout=asyncio.subprocess.PIPE, stderr=asyncio.subprocess.STDOUT)
    ready = asyncio.Event()

    async def relay():
        async for line in server.stdout:
            sys.stdout.buffer.write(line)
            if b')! For help, type "help"' in line:
                ready.set()

    log = asyncio.create_task(relay())
    try:
        await asyncio.wait_for(ready.wait(), 110)
        await exercise(server, sys.argv[1])
    finally:
        if server.returncode is None:
            server.stdin.write(b"stop\n")
            await server.stdin.drain()
        await asyncio.wait_for(server.wait(), 70)
        await log
    return server.returncode


if __name__ == "__main__":
    sys.exit(asyncio.run(main()))
