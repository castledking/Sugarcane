"""Run inside boot.py's isolated network with two protocol 779 clients."""
import asyncio
import json
from pathlib import Path
import sys

import stock_players


async def exercise(server, phase):
    a, b = players = [stock_players.Visitor(name) for name in ("FieldTest", "RidgeTest")]
    results = {}

    async def console(command):
        server.stdin.write((command + "\n").encode())
        await server.stdin.drain()
        await asyncio.sleep(.9)

    try:
        await asyncio.sleep(2)
        for p, x in zip(players, (4104, 12296)):
            await p.connect()
            async with asyncio.timeout(20):
                while not p.positions:
                    if p.task.done():
                        raise RuntimeError("Disconnected during spawn")
                    await asyncio.sleep(.1)
            await console(f"minecraft:tp {p.name} {x}.5 -60 8.5")
        await console("op FieldTest")
        await console("op RidgeTest")
        await asyncio.sleep(1)
        results["self_a"] = await a.command("papi parse me %probe_who%")
        results["other_a"] = await a.command("papi parse RidgeTest %probe_who%")
        results["self_b"] = await b.command("papi parse me %probe_who%")
        results["other_b"] = await b.command("papi parse FieldTest %probe_who%")
        results["ping_a"] = await a.command("papi parse me %probe_ping%")
        clients = [dict(position=p.positions[-1], connected=not p.task.done()) for p in players]
        Path(phase + "-papi.json").write_text(json.dumps(dict(clients=clients, replies=results), indent=2))
    finally:
        for p in players:
            if hasattr(p, "task"):
                p.close()
                await asyncio.gather(p.task, return_exceptions=True)


if __name__ == "__main__":
    stock_players.exercise = exercise
    sys.exit(asyncio.run(stock_players.main()))
