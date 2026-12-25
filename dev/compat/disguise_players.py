"""Disguise one player as a cow and have a second player verify it through the API."""
import asyncio
from pathlib import Path
import json
import sys

import stock_players


async def exercise(server, phase):
    field, ridge = clients = [stock_players.Visitor(n) for n in ("FieldTest", "RidgeTest")]
    results = {}
    try:
        for player in clients:
            await player.connect()
            async with asyncio.timeout(20):
                while not player.positions:
                    await asyncio.sleep(.1)
        await asyncio.sleep(2)
        results["apply"] = await field.command("disguiselab apply")
        await asyncio.sleep(2)
        results["seen"] = await ridge.command("disguiselab check FieldTest")
        await asyncio.sleep(1)
        results["clear"] = await field.command("disguiselab clear")
        await asyncio.sleep(2)
        results["cleared"] = await ridge.command("disguiselab check FieldTest")
        await asyncio.sleep(1)
        results["players"] = {p.name: dict(positions=p.positions, online=not p.task.done(), messages=p.messages)
                              for p in clients}
        Path(phase + "-disguises.json").write_text(json.dumps(results, indent=2) + "\n")
    finally:
        for p in clients:
            if hasattr(p, "task"):
                p.close()
                await asyncio.gather(p.task, return_exceptions=True)
        await asyncio.sleep(1)


if __name__ == "__main__":
    stock_players.exercise = exercise
    sys.exit(asyncio.run(stock_players.main()))
