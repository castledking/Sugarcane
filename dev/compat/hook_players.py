"""Resolve Skript placeholders across owners and test protection and combat."""
import asyncio
import json
from pathlib import Path
import sys

import stock_players
from stock_players import Visitor


async def exercise(server, phase):
    a, b = players = [Visitor(name) for name in ("FieldTest", "RidgeTest")]

    async def console(command):
        server.stdin.write((command + "\n").encode())
        await server.stdin.drain()
        await asyncio.sleep(.9)

    results = {}

    async def pair(key, first, second=None):
        replies = await asyncio.gather(a.command(first), b.command(second or first))
        results[key] = [[text for _, text in group] for group in replies]

    try:
        await asyncio.sleep(2)
        for p, x in zip(players, (4104, 12296)):
            await p.connect()
            async with asyncio.timeout(20):
                while not p.positions:
                    if p.task.done():
                        raise RuntimeError("Disconnected before spawn")
                    await asyncio.sleep(.1)
            await console(f"minecraft:tp {p.name} {x}.5 -60 8.5")
        await asyncio.sleep(1)
        await pair("self", "hookidentity")
        await pair("other", "papi parse RidgeTest %sugarprobe_identity%", "papi parse FieldTest %sugarprobe_identity%")
        if phase == "first":
            await console("rg flag -w world __global__ deny-block-break minecraft:stone")
        await pair("stone", "hookprobe stone")
        await pair("dirt", "hookprobe dirt")
        distant = [p.positions[-1] for p in players]
        await console("minecraft:tp RidgeTest 4104.5 -60 10.5")
        await pair("before", "hookprobe before")
        await a.command("hookprobe strike")
        await pair("after", "hookprobe after")
        await asyncio.sleep(9)
        await pair("expired", "hookprobe expired")
        clients = [dict(position=p.positions[-1], connected=not p.task.done()) for p in players]
        Path(phase + "-hooks.json").write_text(json.dumps(dict(distant=distant, clients=clients, replies=results), indent=2))
    finally:
        for p in players:
            if hasattr(p, "task"):
                p.close()
                await asyncio.gather(p.task, return_exceptions=True)
        await asyncio.sleep(1)


if __name__ == "__main__":
    stock_players.exercise = exercise
    sys.exit(asyncio.run(stock_players.main()))
