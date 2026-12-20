"""Check two distant void chunks and a persistent marker in each."""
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

    try:
        for p, x in zip(players, (4104, 12296)):
            await p.connect()
            async with asyncio.timeout(20):
                while not p.positions:
                    if p.task.done():
                        raise RuntimeError("Disconnected before spawn")
                    await asyncio.sleep(.1)
            await console(f"minecraft:tp {p.name} {x}.5 100 8.5")
        await asyncio.sleep(1)
        await asyncio.gather(*(p.command("voidprobe " + phase) for p in players))
        clients = {p.name: dict(position=p.positions[-1], connected=not p.task.done()) for p in players}
        Path(phase + "-void.json").write_text(json.dumps(clients, indent=2))
    finally:
        for p in players:
            if hasattr(p, "task"):
                p.close()
                await asyncio.gather(p.task, return_exceptions=True)
        await asyncio.sleep(1)


if __name__ == "__main__":
    stock_players.exercise = exercise
    sys.exit(asyncio.run(stock_players.main()))
