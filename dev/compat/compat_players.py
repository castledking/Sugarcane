"""Run compat overhead ops from the west player; east player anchors a second region."""
import asyncio
from pathlib import Path
import json
import sys

import stock_players

Y = -60
Z = 8.5
WEST_X = 4300.5
EAST_X = 4864.5

OPS = [
    "blocktype-local",
    "event-fire",
    "global-time",
    "teleport-sync",
    "inventory-open",
    "blocktype-remote-async",
    "chunk-remote-async",
    "scheduler-sync",
    "task-flood",
]


async def wait_near(player, x):
    async with asyncio.timeout(30):
        while abs(player.positions[-1][0] - x) > 2:
            await asyncio.sleep(.1)


async def exercise(server, phase):
    west = stock_players.Visitor("FieldTest")
    east = stock_players.Visitor("RidgeTest")
    results = {}

    async def tp(player, x):
        server.stdin.write(f"minecraft:tp {player.name} {x} {Y} {Z}\n".encode())
        await server.stdin.drain()
        await wait_near(player, x)
        await asyncio.sleep(2)

    async def bring(player, x):
        await player.connect()
        async with asyncio.timeout(20):
            while not player.positions:
                await asyncio.sleep(.1)
        await tp(player, x)

    try:
        await bring(east, EAST_X)
        await bring(west, WEST_X)
        await asyncio.sleep(3)
        results["remote"] = await west.command(f"compatbench remote {int(EAST_X)} 8")
        await asyncio.sleep(1)
        for op in OPS:
            results[op] = await west.command("compatbench run " + op)
            await asyncio.sleep(6)
        results["online"] = {p.name: not p.task.done() for p in (west, east)}
        Path(phase + "-compatbench.json").write_text(json.dumps(results, indent=2) + "\n")
    finally:
        for p in (west, east):
            if hasattr(p, "task"):
                p.close()
                await asyncio.gather(p.task, return_exceptions=True)
        await asyncio.sleep(1)


if __name__ == "__main__":
    stock_players.exercise = exercise
    sys.exit(asyncio.run(stock_players.main()))
