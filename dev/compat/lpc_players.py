"""Probe LuckPerms metadata, LPC delivery and EasyCommandBlocker command filtering with two non-operators."""
import asyncio
import json
from pathlib import Path
import struct
import sys
import time

import stock_players
from client import string


class Visitor(stock_players.Visitor):
    def __init__(self, name):
        super().__init__(name)
        self.events = []

    def observe_play(self, pid, data):
        super().observe_play(pid, data)
        if pid in (33, 34, 67, 125):
            self.events.append([pid, data.hex()])


async def exercise(server, phase):
    a, b = clients = [Visitor(name) for name in ("FieldTest", "RidgeTest")]
    evidence = {"phase": phase, "steps": {}}

    async def console(line):
        server.stdin.write((line + "\n").encode())
        await server.stdin.drain()
        await asyncio.sleep(.7)

    def marks():
        return {p.name: len(p.events) for p in clients}

    def save(step, start):
        evidence["steps"][step] = {p.name: p.events[start[p.name]:] for p in clients}

    async def speak(sender, msg):
        start = marks()
        sender.send(9, string(msg) + struct.pack(">qq", int(time.time()*1000), 0) + bytes(6))
        await sender.writer.drain()
        await asyncio.sleep(1.2)
        save(sender.name, start)

    try:
        for p, x in zip(clients, (4104.5, 12296.5)):
            await p.connect()
            async with asyncio.timeout(20):
                while not p.positions:
                    if p.task.done():
                        raise RuntimeError("Disconnected during login")
                    await asyncio.sleep(.1)
            if phase == "first":
                await console(f"minecraft:tp {p.name} {x} -60 8.5")
            async with asyncio.timeout(20):
                while abs(p.positions[-1][0] - x) > .05:
                    if p.task.done():
                        raise RuntimeError("Disconnected before arrival")
                    await asyncio.sleep(.1)
            await console(f"minecraft:data get entity {p.name} Pos")
        if phase == "first":
            await console("lp user FieldTest meta setprefix 25 &a[Meadow]")
            await console("lp user RidgeTest meta setprefix 25 &b[Cliff]")
            for p in clients:
                await console("lp user " + p.name + " permission set bukkit.command.plugins true")
                await console("lp user " + p.name + " permission set minecraft.command.list true")
                await console("lp user " + p.name + " permission set bukkit.command.version true")
            await console("lp user RidgeTest permission set easycommandblocker.bypass.commands true")
        await asyncio.sleep(2)
        await speak(a, "maple forest" if phase == "first" else "open valley")
        await speak(b, "evening walk" if phase == "first" else "new sunrise")
        for command in ("list", "plugins", "bukkit:pl", "ver"):
            start = marks()
            await asyncio.gather(*(p.command(command) for p in clients))
            save(command, start)
        await asyncio.sleep(1)
        evidence["clients"] = {p.name: {"connected": not p.task.done(), "teleports": p.positions,
                                       "packets": p.events} for p in clients}
        Path(phase + "-lpc.json").write_text(json.dumps(evidence, indent=2) + "\n")
    finally:
        for p in clients:
            if hasattr(p, "task"):
                p.close()
                await asyncio.gather(p.task, return_exceptions=True)
        await asyncio.sleep(1)


if __name__ == "__main__":
    stock_players.exercise = exercise
    sys.exit(asyncio.run(stock_players.main()))
