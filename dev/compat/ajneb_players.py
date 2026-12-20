"""Two independent regions using the stock Codex and PlayerKits2 menus."""
import asyncio
import json
from pathlib import Path
import struct
import sys

import stock_players
from client import var
from trade_players import Trader


async def exercise(server, phase):
    async def console(command):
        server.stdin.write((command + "\n").encode())
        await server.stdin.drain()
        await asyncio.sleep(.55)

    players = [Trader("FieldTest"), Trader("RidgeTest")]
    async def both(command):
        await asyncio.gather(*(p.command(command.format(p.name)) for p in players))

    async def close():
        for p in players:
            if p.menu:
                p.send(19, var(p.menu))
                p.menu = 0
        await asyncio.sleep(.6)

    async def count():
        for p in players:
            for item in ("cooked_beef", "cooked_chicken"):
                await console(f"minecraft:clear {p.name} minecraft:{item} 0")

    observed = {p.name: [] for p in players}
    try:
        for p in players:
            await p.connect()
            async with asyncio.timeout(20):
                while not p.positions:
                    if p.task.done():
                        raise RuntimeError("Disconnected before login")
                    await asyncio.sleep(.1)
        for p, x in zip(players, (4104, 12296)):
            await console(f"minecraft:tp {p.name} {x}.5 -60 8.5")
        await asyncio.sleep(2)
        await count()
        for _ in range(2):
            for cmd, slot in (("playerkits2:kit", 24), ("codex:codex", 21)):
                await both(cmd)
                for p in players:
                    if p.menu and p.slots:
                        p.send(18, var(p.menu) + var(p.menu_state) + struct.pack(">hb", slot, 0) + var(0) + bytes(2))
                    observed[p.name].append([cmd, p.menu, p.slots])
                await asyncio.sleep(1)
                await close()
        await count()
        for p in players:
            await console("op " + p.name)
        await both("codex:codex unlock {} history irium_attack_on_kryngel false")
        for p in players:
            await console("deop " + p.name)
        for p in players:
            await console("minecraft:experience query " + p.name + " levels")
            await console("minecraft:experience query " + p.name + " points")
        data = {p.name: dict(connected=not p.task.done(), positions=p.positions, windows=p.windows,
                             actions=observed[p.name], messages=p.messages) for p in players}
        Path(phase + "-ajneb.json").write_text(json.dumps(data, indent=2))
    finally:
        for p in players:
            if hasattr(p, "task"):
                p.close()
                await asyncio.gather(p.task, return_exceptions=True)
        await asyncio.sleep(2)


if __name__ == "__main__":
    stock_players.exercise = exercise
    sys.exit(asyncio.run(stock_players.main()))
