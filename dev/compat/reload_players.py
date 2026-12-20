"""Reload a single named Skript script twice while two clients stay in unrelated regions."""
import asyncio
import json
from pathlib import Path
import sys

import stock_players
from stock_players import Visitor


def script(revision):
    return ("command /reloadidentity:\n"
            "    trigger:\n"
            f'        send "Revision-{revision}-%name of player%" to player\n')


async def exercise(server, phase):
    players = [Visitor(name) for name in ("FieldTest", "RidgeTest")]
    replies = []

    async def console(command):
        server.stdin.write((command + "\n").encode())
        await server.stdin.drain()
        await asyncio.sleep(1.5)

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
        start = 1 if phase == "first" else 3
        path = Path("plugins/Skript/scripts/relay.sk")
        for revision in range(start, start + 3):
            if revision != start:
                path.write_text(script(revision))
                await console("skript reload relay.sk")
            batch = await asyncio.gather(*(p.command("reloadidentity") for p in players))
            replies.append([[text for _, text in group] for group in batch])
        clients = [dict(position=p.positions[-1], connected=not p.task.done()) for p in players]
        Path(phase + "-reload.json").write_text(json.dumps(dict(clients=clients, replies=replies), indent=2))
    finally:
        for p in players:
            if hasattr(p, "task"):
                p.close()
                await asyncio.gather(p.task, return_exceptions=True)
        await asyncio.sleep(1)


if __name__ == "__main__":
    stock_players.exercise = exercise
    sys.exit(asyncio.run(stock_players.main()))
