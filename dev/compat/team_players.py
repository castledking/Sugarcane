"""Run inside boot.py’s isolated network with two protocol 779 clients."""
import asyncio
import json
from pathlib import Path
import struct
import sys
import time

from client import string
import stock_players


class Visitor(stock_players.Visitor):
    def __init__(self, name):
        super().__init__(name)
        self.chat = []

    def observe_play(self, pid, data):
        super().observe_play(pid, data)
        if pid == 67 and b"ColorProbe" in data:
            # Keep the decorated chat payload, including the color attached to the actual message.
            self.chat.append(data.hex())

    async def join(self):
        await self.connect()
        async with asyncio.timeout(20):
            while not self.positions:
                if self.task.done():
                    raise RuntimeError("Disconnected during spawn")
                await asyncio.sleep(.1)

    async def leave(self):
        if hasattr(self, "task"):
            self.close()
            await asyncio.gather(self.task, return_exceptions=True)


async def exercise(server, phase):
    a, b = players = [Visitor(name) for name in ("FieldTest", "RidgeTest")]
    results = {}

    async def console(command):
        server.stdin.write((command + "\n").encode())
        await server.stdin.drain()
        await asyncio.sleep(.9)

    async def pair(key, first, second=None):
        replies = await asyncio.gather(a.command(first), b.command(second or first))
        results[key] = [[text for _, text in group] for group in replies]

    try:
        await asyncio.sleep(2)
        for p, x in zip(players, (4104, 12296)):
            await p.join()
            await console(f"minecraft:tp {p.name} {x}.5 -60 8.5")
        await asyncio.sleep(1)
        if phase == "first":
            await console("op FieldTest")
            await console("op RidgeTest")
            results["create"] = await a.command("team create Cedar")
            results["invite1"] = await a.command("team invite RidgeTest")
            await b.leave()
            await asyncio.sleep(4)
            b = players[1] = Visitor("RidgeTest")
            await b.join()
            await asyncio.sleep(1)
            results["offline"] = await b.command("team join Cedar")
            results["invite2"] = await a.command("team invite RidgeTest")
            await asyncio.sleep(4)
            results["expired"] = await b.command("team join Cedar")
            results["invite3"] = await a.command("team invite RidgeTest")
            results["accepted"] = await b.command("team join Cedar")
        await pair("info", "team info")
        await pair("identity", "papi parse RidgeTest %betterteams_name%/%betterteams_members%",
                   "papi parse FieldTest %betterteams_name%/%betterteams_members%")
        if phase == "restart":
            results["left"] = await b.command("team leave")
            await pair("after", "papi parse RidgeTest result=%betterteams_name%-end",
                       "papi parse FieldTest %betterteams_name%")
        else:
            await pair("color", "chatcolor #D734A3", "chatcolor green")
        await pair("check", "chatcolor")
        await pair("lookup", "papi parse RidgeTest result=%cc_color_name%-end",
                   "papi parse FieldTest result=%cc_color_name%-end")
        for p in players:
            p.send(9, string("ColorProbe" + p.name) + struct.pack(">qq", int(time.time()*1000), 0) + bytes(6))
            await asyncio.sleep(1)
        clients = [dict(position=p.positions[-1], connected=not p.task.done(), chat=p.chat,
                        expired=[msg for _, msg in p.messages if "has expired" in msg]) for p in players]
        Path(phase + "-team.json").write_text(json.dumps(dict(clients=clients, replies=results), indent=2))
    finally:
        for p in players:
            await p.leave()
        await asyncio.sleep(1)


if __name__ == "__main__":
    stock_players.exercise = exercise
    sys.exit(asyncio.run(stock_players.main()))
