"""Two players in distant regions ask for background results, then one moves away and the other leaves."""
import asyncio
import json
from pathlib import Path
import sys

import stock_players
from stock_players import Visitor


async def exercise(server, phase):
    async def console(command, wait=.6):
        server.stdin.write((command + "\n").encode())
        await server.stdin.drain()
        await asyncio.sleep(wait)

    async def arrive(player, x):
        await console(f"minecraft:tp {player.name} {x}.5 -60 8.5", 0)
        async with asyncio.timeout(20):
            while not player.positions or abs(player.positions[-1][0] - x) > 1:
                await asyncio.sleep(.1)

    everyone = []

    async def join(name, x):
        player = Visitor(name)
        everyone.append(player)
        await player.connect()
        async with asyncio.timeout(20):
            while not player.positions:
                await asyncio.sleep(.1)
        await arrive(player, x)
        return player

    async def both(command):
        await asyncio.gather(*(p.command(command) for p in (field, ridge)))

    try:
        field, ridge = await join("FieldTest", 4104), await join("RidgeTest", 12296)
        await asyncio.sleep(1)
        await both("routeprobe load")
        await both("routeprobe share")
        await console("routeprobe release")
        await console("routeprobe global")
        await both("routeprobe limits")
        await both("routeprobe dispatch")
        await field.command("nativeroute")
        edge = 1 if phase == "first" else -1
        await asyncio.gather(field.dig(4104 + edge, 1), ridge.dig(12296 + edge, 1))
        field.send(7, bytes([len("routeprobe move")]) + b"routeprobe move")
        await field.writer.drain()
        await asyncio.sleep(.5)
        await arrive(field, 20488)
        await ridge.command("routeprobe leave")
        ridge.close()
        await asyncio.gather(ridge.task, return_exceptions=True)
        await asyncio.sleep(3)
        Path(phase + "-routing.json").write_text(json.dumps(dict(connected=not field.task.done())))
    finally:
        for player in everyone:
            if hasattr(player, "task"):
                player.close()
                await asyncio.gather(player.task, return_exceptions=True)
        await asyncio.sleep(1)


if __name__ == "__main__":
    stock_players.exercise = exercise
    sys.exit(asyncio.run(stock_players.main()))
