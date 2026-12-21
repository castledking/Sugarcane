"""Iron golem production: penned villagers + beds + LOS-toggled zombie at
frozen night; inspect golem count once a minute across repeated
sleep/panic cycles (the toggle runs inside the fixture every 15 s)."""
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
        # Cycled time: frozen night never fires the panic/gossip summon
        # triggers (villagers stay in REST and sensors stay quiet), so
        # alternate 40 s night (sleep) with 40 s day (wake + panic).
        server.stdin.write(b"gamerule doDaylightCycle false\ntime set 14000\n")
        await server.stdin.drain()
        await asyncio.sleep(3)
        results["build"] = await player.command("villagerbench build golem 20")
        await asyncio.sleep(5)
        for cycle in range(4):
            await asyncio.sleep(40)
            results[f"inspect-night-{cycle}"] = await player.command(f"villagerbench inspect golem-night-{cycle}")
            server.stdin.write(b"time set 1000\n")
            await server.stdin.drain()
            await asyncio.sleep(40)
            results[f"inspect-day-{cycle}"] = await player.command(f"villagerbench inspect golem-day-{cycle}")
            server.stdin.write(b"time set 14000\n")
            await server.stdin.drain()
        results["clear"] = await player.command("villagerbench clear")
        await asyncio.sleep(2)
        results["online"] = not player.task.done()
        Path(phase + "-golembench.json").write_text(json.dumps(results, indent=2) + "\n")
    finally:
        if hasattr(player, "task"):
            player.close()
            await asyncio.gather(player.task, return_exceptions=True)
        await asyncio.sleep(1)


if __name__ == "__main__":
    stock_players.exercise = exercise
    sys.exit(asyncio.run(stock_players.main()))
