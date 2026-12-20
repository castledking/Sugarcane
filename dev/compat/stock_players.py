"""Run inside boot.py's empty network namespace. Only synthetic player names and data."""
import asyncio
import json
from pathlib import Path
import re
import struct
import sys
import time

from client import Client, string, take, var


class Visitor(Client):
    def __init__(self, name):
        super().__init__(name, 25566)
        self.messages = []
        self.blocks = []
        self.windows = []

    def observe_play(self, pid, data):
        if pid == 61:
            window, rest = take(data)
            self.windows.append((window, take(rest)[0]))
        if pid == 9:
            self.blocks.append((data[:8], take(data[8:])[0]))
        if pid == 125 and len(data) < 8192:
            text = " ".join(s.decode() for s in re.findall(rb"[ -~]{3,}", data))
            if text:
                self.messages.append([pid, text[:600]])

    async def command(self, command):
        before = len(self.messages)
        self.send(7, string(command))
        await asyncio.sleep(1.3)
        return self.messages[before:]

    async def dig(self, x, sequence):
        # Grass at y=-61, one block to the east or west of the visitor.
        pos = struct.pack(">Q", x << 38 | 8 << 12 | (-61 & 0xfff))
        before = len(self.messages)
        start = len(self.blocks)
        for i, action in enumerate((0, 3)):  # Start, finish
            self.send(41, var(action) + pos + b"\x01" + var(sequence+i))
            await asyncio.sleep(1.4)
        return {"updates": [block for key, block in self.blocks[start:] if key == pos],
                "feedback": self.messages[before:]}


async def exercise(server, phase):
    visitors = [Visitor("FieldTest"), Visitor("RidgeTest")]
    info = {"phase": phase, "players": {}, "commands": {}}
    async def console(command):
        server.stdin.write((command + "\n").encode())
        await server.stdin.drain()
        await asyncio.sleep(1.2)

    a, b = visitors
    try:
        for c in visitors:
            await c.connect()
            async with asyncio.timeout(20):
                while not c.positions:
                    if c.task.done():
                        await c.task
                        raise RuntimeError("Disconnected before spawn")
                    await asyncio.sleep(.1)
            await asyncio.sleep(2)
        await console("op FieldTest")
        await console("minecraft:tp FieldTest 4104.5 -60 8.5")
        await console("minecraft:tp RidgeTest 12296.5 -60 8.5")
        if phase == "first":
            await console("adjustbonusclaimblocks FieldTest 500")
            await console("minecraft:clear FieldTest")
            await console("minecraft:give FieldTest minecraft:golden_shovel")
            for command in ("essentials:eco give FieldTest 37", "essentials:sethome test", "griefprevention:claim 5"):
                info["commands"][command] = await a.command(command)
        for command in ("essentials:balance", "griefprevention:claimslist"):
            info["commands"][command] = await a.command(command)
        info["commands"]["remote"] = await b.command("essentials:balance")
        await console("minecraft:tp FieldTest 12296.5 -60 8.5")
        await asyncio.sleep(2)
        n = len(a.positions)
        info["commands"]["home"] = await a.command("essentials:home test")
        await asyncio.sleep(5)
        info["moved_to_remote"] = (12296.5, -60., 8.5) in a.positions[:n]
        info["home_arrival"] = (4104.5, -60., 8.5) in a.positions[n:]
        n = len(a.positions)
        info["commands"]["tpr"] = await a.command("essentials:tpr")
        await asyncio.sleep(10)
        info["tpr_arrival"] = any(abs(x-4104.5) > 64 or abs(z-8.5) > 64 for x, y, z in a.positions[n:])
        await console("minecraft:tp FieldTest 4104.5 -60 8.5")
        info["commands"]["day"] = await a.command("day")
        await asyncio.sleep(2)
        info["day_set"] = "time was set to" in " ".join(s for pid, s in info["commands"]["day"] if pid == 125)
        edge = 1 if phase == "first" else -1
        await console("minecraft:clear RidgeTest")
        info["outside"] = await b.dig(12296+edge, 1)
        await console("minecraft:tp RidgeTest 4104.5 -60 8.5")
        await asyncio.sleep(1)
        info["inside"] = await b.dig(4104+edge, 3)
        for c in visitors:
            info["players"][c.name] = {"positions": c.positions, "connected": not c.task.done()}
        print("CLIENT " + json.dumps(info))
    finally:
        for c in visitors:
            if hasattr(c, "writer"):
                c.close()
                await asyncio.gather(c.task, return_exceptions=True)
        await asyncio.sleep(1)


async def exercise_pair(server, mode):
    clients = [Visitor("FieldTest"), Visitor("RidgeTest")]
    try:
        for c, x in zip(clients, (4104.5, 12296.5)):
            await c.connect()
            async with asyncio.timeout(20):
                while not c.positions:
                    if c.task.done():
                        raise RuntimeError("No spawn")
                    await asyncio.sleep(.1)
            server.stdin.write(f"minecraft:tp {c.name} {x} -60 8.5\n".encode())
            await server.stdin.drain()
            async with asyncio.timeout(20):
                while abs(c.positions[-1][0]-x) > 1:
                    await asyncio.sleep(.1)
        if mode == "--menus":
            owner, other = clients
            await owner.command("menuprobe")
            async with asyncio.timeout(10):
                while len(owner.windows) < 2:
                    if owner.task.done() or other.task.done():
                        raise RuntimeError("Client left before menu verification")
                    await asyncio.sleep(.1)
            await asyncio.sleep(1)
            # This custom view allocates the next ID on reopen. A rejected attempt
            # must not even consume an ID. Protocol 779 uses type 0 for a 9x1 chest.
            first = owner.windows[0][0]
            if owner.windows != [(first, 0), (first % 100 + 1, 0)] or other.windows:
                raise RuntimeError(f"Unexpected menu packets {owner.windows} / {other.windows}")
            if any(c.task.done() for c in clients):
                raise RuntimeError("Client disconnected")
            print("MENU_WINDOWS 2 0", flush=True)
            return
        for c in clients:
            c.send(9, string("test reply")+struct.pack(">qq", int(time.time()*1000), 0)+bytes(6))
        await asyncio.sleep(3)
    finally:
        for c in clients:
            if hasattr(c, "task"):
                c.close()
                await asyncio.gather(c.task, return_exceptions=True)


async def main():
    paired = sys.argv[2] in ("--chat", "--menus")
    server = await asyncio.create_subprocess_exec(*sys.argv[3 if paired else 2:], stdin=asyncio.subprocess.PIPE,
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
        if paired:
            await exercise_pair(server, sys.argv[2])
        else:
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
