"""Region-scheduling bench: four players in far-apart regions, each running
100 observer clocks, measured from the first player's region while the
TechBench instruments sum CPU across all region workers and report the
per-worker split (TECHBENCH_THREAD lines)."""
import asyncio
from pathlib import Path
import json
import sys

import stock_players

SPOTS = [4104.5, 8104.5, 12104.5, 16104.5]


async def exercise(server, phase):
    players = [stock_players.Visitor(f"Sched{i}") for i in range(len(SPOTS))]
    results = {}
    try:
        for player, x in zip(players, SPOTS):
            await player.connect()
            async with asyncio.timeout(20):
                while not player.positions:
                    await asyncio.sleep(.1)
            server.stdin.write(f"minecraft:tp {player.name} {x} -60 8.5\n".encode())
            await server.stdin.drain()
            async with asyncio.timeout(30):
                while abs(player.positions[-1][0] - x) > .05:
                    await asyncio.sleep(.1)
        await asyncio.sleep(3)
        first = players[0]
        await first.command("techbench measure-start")
        await asyncio.sleep(10)
        await first.command("techbench measure-stop baseline")
        await asyncio.sleep(1)
        for i, player in enumerate(players):
            results[f"build-{i}"] = await player.command("techbench build redstone-clocks 100")
        await asyncio.sleep(4)
        await first.command("techbench measure-start")
        await asyncio.sleep(20)
        await first.command("techbench measure-stop clocks-4x100")
        await asyncio.sleep(1)
        for player in players:
            await player.command("techbench clear")
        await asyncio.sleep(2)
        results["online"] = [not p.task.done() for p in players]
        Path(phase + "-schedbench.json").write_text(json.dumps(results, indent=2) + "\n")
    finally:
        for player in players:
            if hasattr(player, "task"):
                player.close()
                await asyncio.gather(player.task, return_exceptions=True)
        await asyncio.sleep(1)


if __name__ == "__main__":
    stock_players.exercise = exercise
    sys.exit(asyncio.run(stock_players.main()))
