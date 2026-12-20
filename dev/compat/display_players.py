"""Measure region tick periods around growing static display grids."""
import asyncio
from pathlib import Path
import json
import sys

import stock_players


async def measure(player, label, seconds=12):
    await player.command("displaybench measure-start")
    await asyncio.sleep(seconds)
    await player.command("displaybench measure-stop " + label)
    await asyncio.sleep(1)


async def exercise(server, phase):
    player = stock_players.Visitor("FieldTest")
    results = {}
    try:
        await player.connect()
        async with asyncio.timeout(20):
            while not player.positions:
                await asyncio.sleep(.1)
        server.stdin.write(b"minecraft:tp FieldTest 4104.5 -60 8.5\n")
        await server.stdin.drain()
        async with asyncio.timeout(20):
            while abs(player.positions[-1][0] - 4104.5) > .05:
                await asyncio.sleep(.1)
        await asyncio.sleep(3)
        await measure(player, "empty")
        results["spawn5000"] = await player.command("displaybench spawn 5000 mix")
        await asyncio.sleep(3)
        await measure(player, "displays5000")
        results["spawn10000"] = await player.command("displaybench spawn 10000 mix")
        await asyncio.sleep(3)
        await measure(player, "displays15000")
        results["clear"] = await player.command("displaybench clear")
        results["online"] = not player.task.done()
        Path(phase + "-displaybench.json").write_text(json.dumps(results, indent=2) + "\n")
    finally:
        if hasattr(player, "task"):
            player.close()
            await asyncio.gather(player.task, return_exceptions=True)
        await asyncio.sleep(1)


if __name__ == "__main__":
    stock_players.exercise = exercise
    sys.exit(asyncio.run(stock_players.main()))
