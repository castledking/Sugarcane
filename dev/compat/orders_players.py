"""Concurrent read-only DonutOrders navigation. Never submits a purchase."""
import asyncio
import json
from pathlib import Path
import sys

import stock_players
from client import var
from trade_players import Trader


class Customer(Trader):
    def __init__(self, name):
        super().__init__(name)
        self.pages = []
        self.choices = []

    def observe_play(self, pid, data):
        super().observe_play(pid, data)
        if pid == 19 and self.menu and data[0] == self.menu and self.slots == 90:
            labels = ("Money per item", "Recently listed", "Most delivered", "All items", "Blocks", "Tools")
            self.choices.append([label for label in labels if ("> " + label).encode() in data])
        if pid == 61:
            title = data.decode("utf-8", "ignore")
            self.pages.append("mine" if "ʏᴏᴜʀ ᴏʀᴅᴇʀs" in title else "board" if "ᴏʀᴅᴇʀs" in title else "unknown")


async def exercise(server, phase):
    players = [Customer(name) for name in ("FieldTest", "RidgeTest")]
    try:
        for p, x in zip(players, (4104, 12296)):
            await p.connect()
            async with asyncio.timeout(20):
                while not p.positions:
                    if p.task.done():
                        raise RuntimeError("Disconnected before spawn")
                    await asyncio.sleep(.1)
            server.stdin.write(f"minecraft:tp {p.name} {x}.5 -60 8.5\n".encode())
            await server.stdin.drain()
            await asyncio.sleep(1)
        await asyncio.sleep(1)
        await asyncio.gather(*(p.command("orders") for p in players))
        for index, slots in enumerate(((47, 48), (47, 48), (49, 49), (45, 45)), start=1):
            if any(len(p.windows) != index or p.slots != 90 for p in players):
                break
            await asyncio.gather(*(p.click(slot) for p, slot in zip(players, slots)))
            await asyncio.sleep(.6)
        for p in players:
            if p.menu:
                p.send(19, var(p.menu))
        await asyncio.sleep(1)
        await asyncio.gather(*(p.command("orders yours") for p in players))
        await asyncio.sleep(1)
        snapshot = {p.name: dict(position=p.positions[-1], connected=not p.task.done(), pages=p.pages,
                                 windows=p.windows, slots=p.slots, choices=p.choices) for p in players}
        Path(phase + "-orders.json").write_text(json.dumps(snapshot, indent=2))
    finally:
        for p in players:
            if hasattr(p, "task"):
                p.close()
                await asyncio.gather(p.task, return_exceptions=True)
        await asyncio.sleep(1)


if __name__ == "__main__":
    stock_players.exercise = exercise
    sys.exit(asyncio.run(stock_players.main()))
