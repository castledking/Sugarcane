"""Test original Vault services on separate players, then revisit their accounts after restart."""
import asyncio
import json
from pathlib import Path
import sys

import stock_players


async def exercise(server, phase):
    clients = [stock_players.Visitor(n) for n in ("FieldTest", "RidgeTest")]
    sample = {}

    async def console(line):
        server.stdin.write((line + "\n").encode())
        await server.stdin.drain()
        await asyncio.sleep(.7)

    try:
        for player, x in zip(clients, (4104.5, 12296.5)):
            await player.connect()
            async with asyncio.timeout(20):
                while not player.positions:
                    await asyncio.sleep(.1)
            if phase == "first":
                await console(f"minecraft:tp {player.name} {x} -60 8.5")
            async with asyncio.timeout(20):
                while abs(player.positions[-1][0] - x) > .05:
                    await asyncio.sleep(.1)
            await console(f"minecraft:data get entity {player.name} Pos")
        if phase == "first":
            await console("lp user FieldTest meta setprefix 25 Meadow")
            await console("lp user RidgeTest meta setprefix 25 Cliff")
            await console("lp user FieldTest permission set vaultprobe.bonus true")
            await console("lp user RidgeTest permission set vaultprobe.bonus false")
        await asyncio.sleep(2)
        for action in ("check", "deposit", "withdraw", "bonus", "check"):
            await asyncio.gather(*(p.command("vaultprobe " + action) for p in clients))
        for p in clients:
            sample[p.name] = dict(connected=not p.task.done(), positions=p.positions, messages=p.messages)
        Path(phase + "-vault.json").write_text(json.dumps(sample, indent=2) + "\n")
    finally:
        for p in clients:
            if hasattr(p, "task"):
                p.close()
                await asyncio.gather(p.task, return_exceptions=True)
        await asyncio.sleep(1)


if __name__ == "__main__":
    stock_players.exercise = exercise
    sys.exit(asyncio.run(stock_players.main()))
