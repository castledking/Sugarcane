"""Measure region tick cost across hopper scenario grids."""
import asyncio
from pathlib import Path
import json
import sys

import stock_players

SCENARIOS = [
    ("empty-open", 1000),
    ("empty-blocked", 1000),
    ("locked", 1000),
    ("full-dest", 1000),
    ("item-drop", 1000),
    ("composter", 1000),
    ("chain", 250),
    ("minecart", 300),
]


async def measure(player, label, seconds=12):
    await player.command("hopperbench measure-start")
    await asyncio.sleep(seconds)
    await player.command("hopperbench measure-stop " + label)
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
        await measure(player, "baseline")
        for scenario, count in SCENARIOS:
            results["build-" + scenario] = await player.command(f"hopperbench build {scenario} {count}")
            await asyncio.sleep(3)
            if scenario == "item-drop":
                # Items must arrive inside the measurement window, or the hoppers
                # consume them during warmup and the pickup path goes unmeasured.
                await player.command("hopperbench measure-start")
                results["drop-items"] = await player.command("hopperbench drop-items")
                await asyncio.sleep(12)
                await player.command("hopperbench measure-stop item-drop")
                await asyncio.sleep(1)
            else:
                await measure(player, scenario)
            if scenario == "chain":
                results["count-chain"] = await player.command("hopperbench count chain")
                await asyncio.sleep(1)
            results["clear-" + scenario] = await player.command("hopperbench clear")
            await asyncio.sleep(2)
        results["online"] = not player.task.done()
        Path(phase + "-hopperbench.json").write_text(json.dumps(results, indent=2) + "\n")
    finally:
        if hasattr(player, "task"):
            player.close()
            await asyncio.gather(player.task, return_exceptions=True)
        await asyncio.sleep(1)


if __name__ == "__main__":
    stock_players.exercise = exercise
    sys.exit(asyncio.run(stock_players.main()))
