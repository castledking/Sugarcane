"""Drive two non-operator players in distant regions."""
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
        await asyncio.sleep(1.25)

    async def move(p, x, z):
        target = [x + .5, -60, z + .5]
        await console(f"minecraft:tp {p.name} {x}.5 -60 {z}.5")
        async with asyncio.timeout(20):
            while list(p.positions[-1]) != target:
                if p.task.done():
                    raise RuntimeError("Disconnected during relocation")
                await asyncio.sleep(.1)

    try:
        for p, x in zip(players, (4104, 12296)):
            await p.connect()
            async with asyncio.timeout(20):
                while not p.positions:
                    if p.task.done():
                        raise RuntimeError("Disconnected during spawn")
                    await asyncio.sleep(.1)
            await move(p, x, 8)
        await asyncio.sleep(1)
        for step in range(4):
            if step == 3:
                for p, x in zip(players, (4104, 12296)):
                    await move(p, x, 10)
            if step:
                await console("accrualprobe pulse")
            await asyncio.gather(*(p.command(f"accrualprobe {step}") for p in players))
        sample = [dict(position=p.positions[-1], connected=not p.task.done()) for p in players]
        Path(phase + "-accrual.json").write_text(json.dumps(sample))
    finally:
        for p in players:
            if hasattr(p, "task"):
                p.close()
                await asyncio.gather(p.task, return_exceptions=True)
        await asyncio.sleep(1)


if __name__ == "__main__":
    stock_players.exercise = exercise
    sys.exit(asyncio.run(stock_players.main()))
