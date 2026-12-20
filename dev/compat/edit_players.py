"""Simultaneous, disjoint edits on two loaded chunk boundaries."""
import asyncio
import json
import re
from pathlib import Path
import sys

import stock_players
from stock_players import Visitor


class Editor(Visitor):
    def __init__(self, name):
        super().__init__(name)
        self.counts = []

    def observe_play(self, pid, data):
        if pid == 125 and b"Counted: " in data:
            # WorldEdit uses a list of strings, FAWE uses a list of components.
            # Both encode the numeric text as a length-delimited NBT string.
            tail = data.partition(b"Counted: ")[2]
            numbers = re.findall(rb"\x00([\x01-\x09])([0-9]{1,9})(?![0-9])", tail)
            self.counts.extend(int(value) for size, value in numbers if size[0] == len(value))
        super().observe_play(pid, data)


async def exercise(server, phase):
    players = [Editor("FieldTest"), Editor("RidgeTest")]
    targets = (4111, 12303)
    materials = ("gold_block", "diamond_block")
    evidence = {p.name: {} for p in players}

    async def console(command):
        server.stdin.write((command + "\n").encode())
        await server.stdin.drain()
        await asyncio.sleep(.7)

    async def both(key, commands):
        replies = await asyncio.gather(*(p.command(cmd) for p, cmd in zip(players, commands)))
        for p, reply in zip(players, replies):
            evidence[p.name][key] = reply

    async def sample(key):
        await asyncio.sleep(1)
        await both(key, ["editprobe " + key] * 2)

    try:
        for p, x in zip(players, targets):
            await p.connect()
            async with asyncio.timeout(20):
                while not p.positions:
                    if p.task.done():
                        raise RuntimeError("Disconnected before spawn")
                    await asyncio.sleep(.1)
            await console("op " + p.name)
            await console(f"minecraft:tp {p.name} {x - 7}.5 -60 8.5")
        await asyncio.sleep(1)
        await sample("before")
        await both("one", [f"/pos1 {x},-59,8" for x in targets])
        await both("two", [f"/pos2 {x+1},-59,9" for x in targets])
        if phase == "first":
            await both("place", ["/set " + block for block in materials])
            await sample("placed")
        await both("count", ["/count " + block for block in materials])
        await both("replace", ["/replace " + block + " glowstone" for block in materials])
        await sample("replaced")
        await both("undo", ["/undo"] * 2)
        await sample("restored")
        await asyncio.sleep(3)
        await sample("settled")
        for p in players:
            evidence[p.name].update(position=p.positions[-1], connected=not p.task.done(), counts=p.counts)
        Path(phase + "-edit.json").write_text(json.dumps(evidence, indent=2))
    finally:
        for p in players:
            if hasattr(p, "task"):
                p.close()
                await asyncio.gather(p.task, return_exceptions=True)
        await asyncio.sleep(1)


if __name__ == "__main__":
    stock_players.exercise = exercise
    sys.exit(asyncio.run(stock_players.main()))
