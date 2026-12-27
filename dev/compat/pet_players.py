"""Keep two players on separate owners while one calls a pet and changes worlds."""
import asyncio
from pathlib import Path
import json
import sys

import stock_players


async def exercise(server, phase):
    field, ridge = clients = [stock_players.Visitor(n) for n in ("FieldTest", "RidgeTest")]
    results = {}

    async def view():
        await asyncio.gather(*(p.command("petlab view") for p in clients))

    try:
        for player, x in zip(clients, (4104.5, 12296.5)):
            await player.connect()
            async with asyncio.timeout(20):
                while not player.positions:
                    await asyncio.sleep(.1)
            if phase == "first":
                server.stdin.write(f"minecraft:tp {player.name} {x} -60 8.5\n".encode())
                await server.stdin.drain()
            async with asyncio.timeout(20):
                while abs(player.positions[-1][0] - x) > .05:
                    await asyncio.sleep(.1)
        await asyncio.sleep(2)
        if phase == "first":
            await ridge.command("petlab setup")
        await view()
        results["call"] = await field.command("callpet")
        await view()
        for action in ("trip", "back"):
            results[action] = await field.command("petlab " + action)
            await asyncio.sleep(2)
            await view()
        results["players"] = {p.name: dict(positions=p.positions, online=not p.task.done(), messages=p.messages)
                              for p in clients}
        Path(phase + "-pets.json").write_text(json.dumps(results, indent=2) + "\n")
    finally:
        for p in clients:
            if hasattr(p, "task"):
                p.close()
                await asyncio.gather(p.task, return_exceptions=True)
        await asyncio.sleep(1)


if __name__ == "__main__":
    stock_players.exercise = exercise
    sys.exit(asyncio.run(stock_players.main()))
