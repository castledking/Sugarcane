"""Measure villager populations: trading hall pits vs free-roam, 100..2000."""
import asyncio
from pathlib import Path
import json
import sys

import stock_players

RUNS = [
    ("hall", 100), ("hall", 500), ("hall", 1000), ("hall", 2000),
    ("roam", 100), ("roam", 500), ("roam", 1000), ("roam", 2000),
    ("roam-zombie", 500),
]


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
        # Freeze at villager work time so job-site/pathing behavior runs all window
        server.stdin.write(b"gamerule doDaylightCycle false\ntime set 2000\n")
        await server.stdin.drain()
        await asyncio.sleep(3)
        await player.command("villagerbench measure-start")
        await asyncio.sleep(12)
        await player.command("villagerbench measure-stop baseline")
        await asyncio.sleep(1)
        for scenario, count in RUNS:
            label = f"{scenario}-{count}"
            results["build-" + label] = await player.command(f"villagerbench build {scenario} {count}")
            await asyncio.sleep(5)
            await player.command("villagerbench measure-start")
            await asyncio.sleep(12)
            await player.command("villagerbench measure-stop " + label)
            await asyncio.sleep(1)
            results["inspect-" + label] = await player.command("villagerbench inspect " + label)
            await asyncio.sleep(1)
            results["clear-" + label] = await player.command("villagerbench clear")
            await asyncio.sleep(3)
        results["online"] = not player.task.done()
        Path(phase + "-villagerbench.json").write_text(json.dumps(results, indent=2) + "\n")
    finally:
        if hasattr(player, "task"):
            player.close()
            await asyncio.gather(player.task, return_exceptions=True)
        await asyncio.sleep(1)


if __name__ == "__main__":
    stock_players.exercise = exercise
    sys.exit(asyncio.run(stock_players.main()))
