"""Party membership, chat, placeholders and a crate editor on separate regions."""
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
            await console(f"minecraft:tp {p.name} {x}.5 -60 8.5")
        await asyncio.sleep(1)
        await console("op FieldTest")
        a, b = players

        replies = {}

        async def act(player, command):
            before = [len(v.messages) for v in players]
            await player.command(command)
            replies[command] = [[t for _, t in v.messages[n:]] for v, n in zip(players, before)]

        if phase == "first":
            await act(a, "party create Vetoed")
            await act(a, "party create Horizon")
            await act(a, "party invite RidgeTest")
            await act(b, "party accept Horizon")
        await act(b, "party info")
        await act(a, "p FirstHello")
        await act(b, "p SecondHello")
        await act(a, "papi parse me %rp_test%")
        await act(a, "papi parse RidgeTest %rp_test%")
        await act(a, "crate editor")
        clients = {p.name: dict(position=p.positions[-1], windows=p.windows, connected=not p.task.done()) for p in players}
        Path(phase + "-services.json").write_text(json.dumps(dict(clients=clients, replies=replies), indent=2))
    finally:
        for p in players:
            if hasattr(p, "task"):
                p.close()
                await asyncio.gather(p.task, return_exceptions=True)
        await asyncio.sleep(1)


if __name__ == "__main__":
    stock_players.exercise = exercise
    sys.exit(asyncio.run(stock_players.main()))
