"""Sell one fixed-price material from two non-operator clients on protocol 779."""
import asyncio
import json
from pathlib import Path
import sqlite3
import struct
import sys

import stock_players
from client import take, var


class Seller(stock_players.Visitor):
    menu = menu_state = slots = 0

    def __init__(self, name):
        super().__init__(name)
        self.chat = []

    def observe_play(self, pid, data):
        super().observe_play(pid, data)
        if pid == 125 and len(data) < 8192:
            self.chat.append(data.hex())
        if pid == 61:
            self.menu, _ = take(data)
            self.slots = 0
        elif pid == 18:
            self.menu = 0
        elif pid in (19, 21):
            menu, rest = take(data)
            if self.menu and menu == self.menu:
                self.menu_state, rest = take(rest)
                if pid == 19:
                    self.slots, _ = take(rest)

    async def sell(self):
        if not self.menu or self.slots != 90 or self.task.done():
            raise RuntimeError("Missing 54-slot PrimeSeller window")
        # Left-click the 'Sell Inventory' chest using the authoritative inventory state.
        self.send(18, var(self.menu) + var(self.menu_state) + struct.pack(">hb", 49, 0) + var(0) + bytes(2))
        await self.writer.drain()
        await asyncio.sleep(.95)


async def exercise(server, phase):
    players = [Seller(name) for name in ("FieldTest", "RidgeTest")]
    snapshots = []

    async def console(command):
        server.stdin.write((command + "\n").encode())
        await server.stdin.drain()
        await asyncio.sleep(.45)

    async def count(label):
        print("INVENTORY", label, flush=True)
        for p in players:
            for material in ("diamond", "stick"):
                await console(f"minecraft:clear {p.name} minecraft:{material} 0")

    async def sale(label):
        before = [len(p.chat) for p in players]
        await asyncio.gather(*(p.command("seller") for p in players))
        menus = [(p.name, p.menu, p.slots, p.menu_state) for p in players]
        print("MENUS", label, menus, flush=True)
        if all(p.menu and p.slots == 90 for p in players):
            await asyncio.gather(*(p.sell() for p in players))
        for p in players:
            if p.menu:
                p.send(19, var(p.menu))
                await p.writer.drain()
                p.menu = 0
        await asyncio.sleep(.45)
        samples = [p.chat[i:] for p, i in zip(players, before)]
        snapshots.append(dict(menus=menus, replies=samples))
        print("REPLY_COUNTS", label, [len(s) for s in samples], flush=True)

    try:
        await asyncio.sleep(2)
        if Path("test-original").is_file():
            await console("primeseller reload")
        for p, x in zip(players, (4104.5, -4087.5) if phase == "first" else (-4087.5, 4104.5)):
            await p.connect()
            async with asyncio.timeout(20):
                while not p.positions:
                    if p.task.done():
                        raise RuntimeError("Disconnected before spawn")
                    await asyncio.sleep(.1)
                await console(f"minecraft:tp {p.name} {x} -60 8.5")
                while p.positions[-1] != (x, -60, 8.5):
                    await asyncio.sleep(.1)
        await asyncio.sleep(1)
        if Path("test-original").is_file():
            await console("primeseller update")
        if phase == "restart":
            await count("persisted")
        for p, amount, sticks in zip(players, (3, 7) if phase == "first" else (2, 1), (2, 4)):
            await console(f"minecraft:give {p.name} minecraft:diamond {amount}")
            if phase == "first":
                await console(f"minecraft:give {p.name} minecraft:stick {sticks}")
        await count("before")
        await sale("sell")
        await count("after")
        await sale("empty")
        await count("after-empty")
        if Path("test-autosell").is_file():
            for p, amount, material in zip(players, (1, 3), ("emerald", "gold_ingot")):
                await console(f"minecraft:give {p.name} minecraft:{material} {amount}")
            await asyncio.sleep(3)
            for p, material in zip(players, ("emerald", "gold_ingot")):
                await console(f"minecraft:clear {p.name} minecraft:{material} 0")
        sample = [dict(name=p.name, connected=not p.task.done(), position=p.positions[-1], windows=p.windows)
                  for p in players]
        Path(phase + "-prime.json").write_text(json.dumps(dict(players=sample, snapshots=snapshots), indent=2))
    finally:
        for p in players:
            if hasattr(p, "task"):
                p.close()
        await asyncio.gather(*(p.task for p in players if hasattr(p, "task")), return_exceptions=True)
        await asyncio.sleep(1)


if __name__ == "__main__":
    stock_players.exercise = exercise
    status = asyncio.run(stock_players.main())
    if status == 0:
        with sqlite3.connect("file:plugins/CoinsEngine/data.db?mode=ro", uri=True) as db:
            rows = db.execute("SELECT name,coins,money FROM coinsengine_users ORDER BY name").fetchall()
        Path(sys.argv[1] + "-balances.json").write_text(json.dumps(rows, indent=2))
    sys.exit(status)
