"""TNT scenarios: build, ignite inside the measurement window, count craters."""
import asyncio
from pathlib import Path
import json
import sys

import stock_players

RUNS = [
    ("tnt-open", 50),
    ("tnt-buried", 25),
    ("tnt-cluster", 125),
    ("tnt-entities", 300),
]

STEADY = [
    ("rails-loops", 60),
    ("rails-loops", 180),
    ("redstone-clocks", 100),
    ("redstone-clocks", 300),
    ("pistons-wall", 100),
    ("pistons-wall", 300),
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
        server.stdin.write(b"gamerule doTileDrops true\ngamerule mobGriefing true\n")
        await server.stdin.drain()
        await asyncio.sleep(3)
        await player.command("techbench measure-start")
        await asyncio.sleep(10)
        await player.command("techbench measure-stop baseline")
        await asyncio.sleep(1)
        for scenario, count in RUNS:
            label = f"{scenario}-{count}"
            results["build-" + label] = await player.command(f"techbench build {scenario} {count}")
            await asyncio.sleep(3)
            await player.command("techbench measure-start")
            results["ignite-" + label] = await player.command("techbench ignite")
            await asyncio.sleep(12)
            await player.command("techbench measure-stop " + label)
            await asyncio.sleep(1)
            results["crater-" + label] = await player.command("techbench count-crater " + label)
            await asyncio.sleep(1)
            results["clear-" + label] = await player.command("techbench clear")
            await asyncio.sleep(3)
        for scenario, count in STEADY:
            label = f"{scenario}-{count}"
            results["build-" + label] = await player.command(f"techbench build {scenario} {count}")
            await asyncio.sleep(4)
            await player.command("techbench measure-start")
            await asyncio.sleep(12)
            await player.command("techbench measure-stop " + label)
            await asyncio.sleep(1)
            results["live-" + label] = await player.command("techbench count-live " + label)
            await asyncio.sleep(1)
            results["clear-" + label] = await player.command("techbench clear")
            await asyncio.sleep(3)
        results["online"] = not player.task.done()
        Path(phase + "-techbench.json").write_text(json.dumps(results, indent=2) + "\n")
    finally:
        if hasattr(player, "task"):
            player.close()
            await asyncio.gather(player.task, return_exceptions=True)
        await asyncio.sleep(1)


if __name__ == "__main__":
    stock_players.exercise = exercise
    sys.exit(asyncio.run(stock_players.main()))
