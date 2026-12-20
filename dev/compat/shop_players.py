"""Loopback-only protocol 779 clients for ShopGUIPlus. Both users remain non-ops."""
import asyncio
import json
from pathlib import Path
import struct
import sys

from client import take, var
import stock_players


class Shopper(stock_players.Visitor):
    def __init__(self, name):
        super().__init__(name)
        self.menu = self.menu_state = self.slots = 0
        self.packets = []

    def observe_play(self, pid, data):
        super().observe_play(pid, data)
        if pid == 61:  # Open Screen
            self.menu, rest = take(data)
            self.slots = self.menu_state = 0
            self.packets.append(["open", self.menu, rest.hex()])
        elif pid == 18:
            self.menu = 0
        elif pid in (19, 21):
            menu, rest = take(data)
            if self.menu and menu == self.menu:
                self.menu_state, rest = take(rest)
                if pid == 19:  # Set Container Content
                    self.slots, _ = take(rest)
                    self.packets.append(["contents", menu, self.menu_state, self.slots])

    async def wait_menu(self, previous, slots):
        async with asyncio.timeout(6):
            while self.menu in (0, previous) or self.slots != slots:
                if self.task.done():
                    raise RuntimeError("Disconnected during checkout")
                await asyncio.sleep(.05)
        await asyncio.sleep(.3)
        return [self.menu, self.menu_state, self.slots]

    async def click(self, slot, button, target_slots):
        old = self.menu
        self.send(18, var(old) + var(self.menu_state) + struct.pack(">hb", slot, button) + var(0) + bytes(2))
        await self.writer.drain()
        return await self.wait_menu(old, target_slots)

    async def trade(self, buy):
        start = len(self.messages)
        await self.command("shop ores")
        windows = [await self.wait_menu(0, 81), await self.click(21, 0 if buy else 1, 90),
                   await self.click(39, 0, 81)]
        self.send(19, var(self.menu))
        await self.writer.drain()
        self.menu = 0
        await asyncio.sleep(.5)
        return dict(windows=windows, chat=self.messages[start:])


async def exercise(server, phase):
    players = [Shopper(name) for name in ("FieldTest", "RidgeTest")]

    async def console(command):
        server.stdin.write((command + "\n").encode())
        await server.stdin.drain()
        await asyncio.sleep(.45)

    async def count(label):
        # A zero limit on clear counts the matching items without removing them.
        print("COUNT", label, flush=True)
        for player in players:
            await console("minecraft:clear " + player.name + " minecraft:diamond 0")
            await console("money balance " + player.name)

    try:
        await asyncio.sleep(2)
        for player, x in zip(players, (4104.5, 12296.5)):
            await player.connect()
            async with asyncio.timeout(22):
                while not player.positions:
                    await asyncio.sleep(.1)
                await console(f"minecraft:tp {player.name} {x} -60 8.5")
                while player.positions[-1] != (x, -60, 8.5):
                    await asyncio.sleep(.1)
        await asyncio.sleep(.65)
        info = dict(origins=[p.positions[-1] for p in players])
        if phase == "first":
            await console("lp group default permission set shopguiplus.shops.ores true")
            await console("money give FieldTest 2000")
            await asyncio.sleep(1.5)
        await count("setup")
        info["buy"] = await asyncio.gather(*(p.trade(True) for p in players))
        await count("bought")
        info["sell"] = await asyncio.gather(*(p.trade(False) for p in players))
        await count("sold")
        await asyncio.sleep(.6)
        for player in players:
            info[player.name] = dict(positions=player.positions, windows=player.windows, chat=player.messages,
                                     connected=not player.task.done())
            Path(f"{phase}-{player.name}-menus.json").write_text(json.dumps(player.packets))
        info["complete"] = True
        Path(phase + "-actions.json").write_text(json.dumps(info, indent=2))
    finally:
        for player in players:
            if hasattr(player, "task"):
                player.close()
                await asyncio.gather(player.task, return_exceptions=True)
        await asyncio.sleep(1)


if __name__ == "__main__":
    stock_players.exercise = exercise
    sys.exit(asyncio.run(stock_players.main()))
