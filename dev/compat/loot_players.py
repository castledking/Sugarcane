"""Two non-operators mine one eligible and one ordinary block, then exchange roles."""
import asyncio
import json
from pathlib import Path
import sys

import stock_players
from stock_players import Visitor


async def exercise(server, phase):
    players = [Visitor("FieldTest"), Visitor("RidgeTest")]
    spots = (4104, 12296)
    step = 1 if phase == "first" else -1

    async def console(line):
        server.stdin.write((line + "\n").encode())
        await server.stdin.drain()
        await asyncio.sleep(.6)

    async def check(key):
        await asyncio.gather(*(player.command("lootprobe " + key) for player in players))

    try:
        for player, x in zip(players, spots):
            await player.connect()
            async with asyncio.timeout(20):
                while not player.positions:
                    if player.task.done():
                        raise RuntimeError("Disconnected at spawn")
                    await asyncio.sleep(.1)
            await console(f"minecraft:tp {player.name} {x}.5 -60 8.5")
        await asyncio.sleep(2)
        await check("before")
        # The negative control drops one dirt item as well, but must award no emeralds.
        normal = 1 if phase == "first" else 0
        await console(f"minecraft:setblock {spots[normal]+step} -61 8 minecraft:dirt")
        mined = await asyncio.gather(*(p.dig(x + step, 1) for p, x in zip(players, spots)))
        for player, x in zip(players, spots):
            await console(f"minecraft:tp {player.name} {x+step}.5 -61 8.5")
        await asyncio.sleep(2)
        await check("after")
        Path(phase + "-loot.json").write_text(json.dumps([
            dict(name=p.name, position=p.positions[-1], connected=not p.task.done(), mined=r) for p, r in zip(players, mined)
        ], indent=2))
    finally:
        for player in players:
            if hasattr(player, "task"):
                player.close()
                await asyncio.gather(player.task, return_exceptions=True)
        await asyncio.sleep(1)


if __name__ == "__main__":
    stock_players.exercise = exercise
    sys.exit(asyncio.run(stock_players.main()))
