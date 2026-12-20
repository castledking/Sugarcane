"""Two protocol 779 players exercise the original EssentialsSpawn and PlayerPoints commands."""
import asyncio
import json
from pathlib import Path
import sys

import stock_players
from stock_players import Visitor


async def exercise(server, phase):
    async def console(command):
        server.stdin.write((command + "\n").encode())
        await server.stdin.drain()
        await asyncio.sleep(1)

    left, right = players = [Visitor("FieldTest"), Visitor("RidgeTest")]
    data = {}
    try:
        for player in players:
            await player.connect()
            async with asyncio.timeout(20):
                while not player.positions:
                    if player.task.done():
                        raise RuntimeError("Disconnected at spawn")
                    await asyncio.sleep(.2)
            await console("op " + player.name)
        await asyncio.sleep(3)
        if phase == "first":
            await console("minecraft:tp FieldTest 4104.5 -60 8.5")
            data["set"] = await left.command("setspawn")
            await console("points give FieldTest 17")
        await console("minecraft:tp FieldTest 12296.5 -60 8.5")
        await console("minecraft:tp RidgeTest 4104.5 -60 8.5")
        data["before"] = [p.positions[-1] for p in players]
        if phase == "first":
            data["pay"] = await left.command("points pay RidgeTest 5")
        for player in players:
            await console("points look " + player.name)
        before = len(left.positions)
        data["spawn"] = await left.command("spawn")
        await asyncio.sleep(4)
        data["arrival"] = left.positions[before:]
        data["connected"] = [not p.task.done() for p in players]
        Path(phase + "-spawn.json").write_text(json.dumps(data))
    finally:
        for player in players:
            if hasattr(player, "task"):
                player.close()
                await asyncio.gather(player.task, return_exceptions=True)


if __name__ == "__main__":
    stock_players.exercise = exercise
    sys.exit(asyncio.run(stock_players.main()))
