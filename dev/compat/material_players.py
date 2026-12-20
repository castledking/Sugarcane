"""Real client item use, boss bar packets and inventory checks in the isolated server."""
import asyncio
import json
from pathlib import Path
import struct
import sys

from client import take, var
import stock_players
from stock_players import Visitor


class Subject(Visitor):
    def __init__(self, name):
        super().__init__(name)
        self.bars = []

    def observe_play(self, pid, data):
        super().observe_play(pid, data)
        if pid == 10:
            action, rest = take(data[16:])
            if action in (0, 1):
                self.bars.append([action, data[:16].hex(), b"TPS" in rest])


async def exercise(server, phase):
    players = [Subject(name) for name in ("FieldTest", "RidgeTest")]

    async def console(command):
        server.stdin.write((command + "\n").encode())
        await server.stdin.drain()
        await asyncio.sleep(.8)

    async def pair(command):
        await asyncio.gather(*(p.command(command) for p in players))

    async def use(sneak, sequence):
        for p in players:
            p.send(43, bytes([32 if sneak else 0]))
        await asyncio.sleep(.4)
        for p in players:
            p.send(67, var(0) + var(sequence) + struct.pack(">ff", 0, 0))
        await asyncio.sleep(.8)
        await pair("materialprobe read")

    try:
        for p, x in zip(players, (4104, 12296)):
            await p.connect()
            async with asyncio.timeout(20):
                while not p.positions:
                    if p.task.done():
                        raise RuntimeError("Disconnected before spawn")
                    await asyncio.sleep(.1)
            await console(f"minecraft:tp {p.name} {x}.5 -60 8.5")
            if phase == "first":
                await console("op " + p.name)
        if phase == "first":
            await pair("materialprobe craft")
        await pair("materialprobe read")
        if phase == "restart":
            await use(False, 1)
        await use(True, 2)
        await use(False, 3)
        if phase == "first":
            await use(True, 4)
        for p in players:
            p.send(43, bytes([0]))
        await pair("materialprobe enchant")
        await pair("barsgui")
        await pair("materialprobe gui")
        await pair("tpsbar")
        await pair("tpsbar")
        clients = [dict(position=p.positions[-1], connected=not p.task.done(), bars=p.bars, windows=p.windows) for p in players]
        Path(phase + "-materials.json").write_text(json.dumps(clients, indent=2))
    finally:
        for p in players:
            if hasattr(p, "task"):
                p.close()
                await asyncio.gather(p.task, return_exceptions=True)
        await asyncio.sleep(1)


if __name__ == "__main__":
    stock_players.exercise = exercise
    sys.exit(asyncio.run(stock_players.main()))
