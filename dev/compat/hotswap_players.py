"""Replace a test Allium JAR in the isolated lab and check two command trees."""
import asyncio
import json
from pathlib import Path
import sys

import stock_players
from stock_players import Visitor


class Guest(Visitor):
    def __init__(self, name):
        super().__init__(name)
        self.trees = []

    def observe_play(self, pid, data):
        super().observe_play(pid, data)
        if pid == 17:  # ClientboundCommands, protocol 779
            self.trees.append(b"sugarhotprobe" in data)


async def exercise(server, phase):
    players = [Guest(n) for n in ("FieldTest", "RidgeTest")]
    result = {}

    async def console(command):
        server.stdin.write((command + "\n").encode())
        await server.stdin.drain()
        await asyncio.sleep(1.3)

    async def record(key):
        replies = await asyncio.gather(*(p.command("sugarhotprobe") for p in players))
        result[key] = [
            dict(seen=[text for _, text in group if "AlliumRevisionB-" in text], trees=list(p.trees),
                 connected=not p.task.done(), position=p.positions[-1])
            for p, group in zip(players, replies)
        ]
        Path(phase + "-hot.json").write_text(json.dumps(result, indent=2))

    try:
        await asyncio.sleep(2)
        for p, x in zip(players, (4104, 12296)):
            await p.connect()
            async with asyncio.timeout(20):
                while not p.positions:
                    if p.task.done():
                        raise RuntimeError("Disconnected before spawn")
                    await asyncio.sleep(.1)
            await console(f"minecraft:tp {p.name} {x}.5 -60 8.5")
        await console("op FieldTest")
        await record("before")
        for key in ("next", "original"):
            Path(key + ".jar").replace("plugins/Allium.jar")
            if phase == "restart":
                await console("sm pm reload Allium")
            else:
                await players[0].command("sm pm reload Allium")
            await asyncio.sleep(4)
            await record(key)
    finally:
        for p in players:
            if hasattr(p, "task"):
                p.close()
                await asyncio.gather(p.task, return_exceptions=True)
        await asyncio.sleep(1)


if __name__ == "__main__":
    stock_players.exercise = exercise
    sys.exit(asyncio.run(stock_players.main()))
