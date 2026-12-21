"""Allocation-profiling run: baseline, then 300 observer clocks for a long
window so JFR allocation samples are dominated by the redstone workload.
Also samples piston liveness at several phases (count-live repeated)."""
import asyncio
from pathlib import Path
import json
import sys

import stock_players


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
        await player.command("techbench measure-start")
        await asyncio.sleep(10)
        await player.command("techbench measure-stop baseline")
        await asyncio.sleep(1)
        results["build-clocks"] = await player.command("techbench build redstone-clocks 300")
        await asyncio.sleep(4)
        await player.command("techbench measure-start")
        await asyncio.sleep(40)
        await player.command("techbench measure-stop redstone-clocks-300")
        await asyncio.sleep(1)
        results["clear-clocks"] = await player.command("techbench clear")
        await asyncio.sleep(2)
        results["build-pistons"] = await player.command("techbench build pistons-wall 300")
        await asyncio.sleep(4)
        await player.command("techbench measure-start")
        await asyncio.sleep(15)
        await player.command("techbench measure-stop pistons-wall-300")
        # Phase-safe liveness: sample extension at several clock phases
        for i in range(6):
            results[f"live-pistons-{i}"] = await player.command(f"techbench count-live pistons-wall-300-p{i}")
            await asyncio.sleep(.35)
        await player.command("techbench clear")
        await asyncio.sleep(2)
        results["build-piston-check"] = await player.command("techbench build piston-check 30")
        await asyncio.sleep(3)
        results["live-piston-check"] = await player.command("techbench count-live piston-check")
        await asyncio.sleep(1)
        await player.command("techbench clear")
        await asyncio.sleep(1)
        results["online"] = not player.task.done()
        Path(phase + "-allocbench.json").write_text(json.dumps(results, indent=2) + "\n")
    finally:
        if hasattr(player, "task"):
            player.close()
            await asyncio.gather(player.task, return_exceptions=True)
        await asyncio.sleep(1)


if __name__ == "__main__":
    stock_players.exercise = exercise
    sys.exit(asyncio.run(stock_players.main()))
