"""Finish the same objective on opposite sides of a cold restart."""
import asyncio
import json
from pathlib import Path
import sys

import stock_players
from stock_players import Visitor


async def exercise(server, phase):
    players = [Visitor(name) for name in ("FieldTest", "RidgeTest")]

    async def console(command):
        server.stdin.write((command + "\n").encode())
        await server.stdin.drain()
        await asyncio.sleep(.7)

    async def count():
        for player in players:
            await console(f"minecraft:clear {player.name} minecraft:emerald 0")

    try:
        for p, x in zip(players, (4104, 12296)):
            await p.connect()
            async with asyncio.timeout(20):
                while not p.positions:
                    if p.task.done():
                        raise RuntimeError("Disconnected before spawn")
                    await asyncio.sleep(.1)
            await console(f"minecraft:tp {p.name} {x}.5 -60 8.5")
        await asyncio.sleep(1)
        if phase == "first":
            for p in players:
                await console(f"bq objective {p.name} add lab>visit")
        await count()
        if phase == "first":
            await players[0].command("labvisit")
            await players[0].command("labvisit")
        else:
            await asyncio.gather(*(p.command("labvisit") for p in players))
        await asyncio.sleep(1)
        await count()
        await asyncio.gather(*(p.command("backpack") for p in players))
        snapshot = {p.name: dict(position=p.positions[-1], connected=not p.task.done(), windows=p.windows,
                                 messages=[text for _, text in p.messages]) for p in players}
        Path(phase + "-quest.json").write_text(json.dumps(snapshot, indent=2))
    finally:
        for p in players:
            if hasattr(p, "task"):
                p.close()
                await asyncio.gather(p.task, return_exceptions=True)
        await asyncio.sleep(1)


if __name__ == "__main__":
    stock_players.exercise = exercise
    sys.exit(asyncio.run(stock_players.main()))
