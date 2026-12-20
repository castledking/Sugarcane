"""Concurrent DeluxeMenus viewers exercising independent and denied menu actions."""
import asyncio
import json
from pathlib import Path
import sys

import stock_players
from trade_players import Trader


class Viewer(Trader):
    def __init__(self, name):
        super().__init__(name)
        self.pages = []
        self.labels = []
        self.closures = []

    def observe_play(self, pid, data):
        if pid == 18:
            self.closures.append(data[0])
        super().observe_play(pid, data)
        if pid == 61:
            self.pages.append([part for part in ("North", "South", "FieldTest", "RidgeTest", "Locked") if part.encode() in data])
        if pid == 19 and self.menu and data[0] == self.menu:
            self.labels.append([part for part in ("Gate", "Return", "FieldTest", "RidgeTest") if part.encode() in data])


async def exercise(server, phase):
    players = [Viewer(name) for name in ("FieldTest", "RidgeTest")]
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
        await asyncio.gather(*(p.command("lablocked") for p in players))
        denied = [len(p.windows) for p in players]
        await asyncio.gather(*(p.command("labnorth") for p in players))
        await asyncio.sleep(1.6)
        for slots in ((6, 4), (4, 6), (4, 4)):
            if any(not p.menu or p.slots != 90 for p in players):
                break
            await asyncio.gather(*(p.click(slot) for p, slot in zip(players, slots)))
            await asyncio.sleep(.9)
        await asyncio.sleep(.6)
        snapshot = {p.name: dict(position=p.positions[-1], connected=not p.task.done(), pages=p.pages.copy(),
                                 windows=p.windows.copy(), denied=d, labels=p.labels.copy(), closed=p.closures.copy(),
                                 current=p.menu, messages=[text for _, text in p.messages])
                    for p, d in zip(players, denied)}
        # Disconnect with placeholder updates active on both viewers.
        await asyncio.gather(*(p.command("labnorth") for p in players))
        await asyncio.sleep(1.1)
        for p in players:
            snapshot[p.name]["reopened"] = p.menu if not p.task.done() and p.slots == 90 else None
        Path(phase + "-deluxe.json").write_text(json.dumps(snapshot, indent=2))
    finally:
        for p in players:
            if hasattr(p, "task"):
                p.close()
                await asyncio.gather(p.task, return_exceptions=True)
        await asyncio.sleep(1)


if __name__ == "__main__":
    stock_players.exercise = exercise
    sys.exit(asyncio.run(stock_players.main()))
