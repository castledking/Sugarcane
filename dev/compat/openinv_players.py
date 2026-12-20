"""Exercise one permitted inventory transfer and one command denial on protocol 777."""
import asyncio
import json
from pathlib import Path
import struct
import sys

import stock_players
from client import take, var


class Viewer(stock_players.Visitor):
    protocol = 777
    play_ids = {11: 12, 17: 18, 18: 19, 20: 21, 32: 33, 45: 46, 50: 50,
                60: 61, 62: 63, 73: 74, 104: 104, 124: 125}

    def __init__(self, name):
        super().__init__(name)
        self.menu, self.state_id = 0, -1
        self.packets = []
        self.clicks = []

    def observe_play(self, pid, data):
        super().observe_play(pid, data)
        if pid in (18, 19, 21, 61):
            window, rest = take(data)
            if pid == 61:
                self.menu, self.state_id = window, -1
            elif window == self.menu and pid in (19, 21):
                self.state_id, _ = take(rest)
            elif window == self.menu and pid == 18:
                self.menu = 0
            self.packets.append([pid, window, data.hex()])

    async def close_menu(self):
        if self.menu:
            self.send(19, var(self.menu))
            await self.writer.drain()
            self.menu = 0
            await asyncio.sleep(.75)

    async def click(self, slot):
        if not self.menu or self.state_id < 0:
            raise RuntimeError("Missing OpenInv inventory state")
        self.clicks.append([self.menu, self.state_id, slot])
        self.send(18, var(self.menu) + var(self.state_id) + struct.pack(">hb", slot, 0)
                  + var(0) + bytes(2))
        await self.writer.drain()
        await asyncio.sleep(.8)

    def sample(self):
        return dict(connected=not self.task.done(), windows=self.windows, protocol=self.protocol,
                    positions=self.positions, messages=self.messages, clicks=self.clicks, packets=self.packets)


async def exercise(server, phase):
    viewer, target = clients = [Viewer(n) for n in ("FieldTest", "RidgeTest")]

    async def console(command):
        server.stdin.write((command + "\n").encode())
        await server.stdin.drain()
        await asyncio.sleep(.8)

    async def inventories():
        for c in clients:
            await console(f"minecraft:data get entity {c.name} Inventory")

    try:
        for c, x in zip(clients, (4104.5, 4106.5)):
            await c.connect()
            async with asyncio.timeout(25):
                while not c.positions:
                    if c.task.done():
                        raise RuntimeError("No spawn")
                    await asyncio.sleep(.1)
            await console(f"minecraft:tp {c.name} {x} -60 8.5")
            async with asyncio.timeout(25):
                while abs(c.positions[-1][0] - x) > .1:
                    if c.task.done():
                        raise RuntimeError("No teleport")
                    await asyncio.sleep(.1)
        await asyncio.sleep(1.6)
        if phase == "first":
            await console("minecraft:give RidgeTest minecraft:emerald 3")
        await inventories()
        await target.command("openinv FieldTest")
        await viewer.command("openinv RidgeTest")
        await asyncio.sleep(1.2)
        # Slot 27 is the subject's first hotbar slot. Slot 81 is the viewer's.
        for slot in ((27, 81) if phase == "first" else (81, 27)):
            await viewer.click(slot)
        await viewer.close_menu()
        await inventories()
        data = {c.name: c.sample() for c in clients}
        Path(phase + "-open.json").write_text(json.dumps(data, indent=2) + "\n")
    finally:
        for c in clients:
            if hasattr(c, "task"):
                c.close()
                await asyncio.gather(c.task, return_exceptions=True)
        await asyncio.sleep(1)


stock_players.exercise = exercise
sys.exit(asyncio.run(stock_players.main()))
