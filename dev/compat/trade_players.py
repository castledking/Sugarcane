"""Two local, unprivileged protocol 778 players trade items in the same region."""
import asyncio
import json
from pathlib import Path
import struct
import sys

import stock_players
from client import take, var
from stock_players import Visitor


class Trader(Visitor):
    menu = menu_state = slots = 0

    def observe_play(self, pid, data):
        super().observe_play(pid, data)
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

    async def click(self, slot):
        if not self.menu or self.slots != 90 or self.task.done():
            raise RuntimeError("Missing 54-slot trade window")
        # No predicted changes. Use the latest state from the authoritative inventory.
        self.send(18, var(self.menu) + var(self.menu_state) + struct.pack(">hb", slot, 0) + var(0) + bytes(2))
        await self.writer.drain()
        await asyncio.sleep(.7)


async def exercise(server, phase):
    async def console(command):
        server.stdin.write((command + "\n").encode())
        await server.stdin.drain()
        await asyncio.sleep(.7)

    left, right = players = [Trader("FieldTest"), Trader("RidgeTest")]
    try:
        for player in players:
            await player.connect()
            async with asyncio.timeout(20):
                while not player.positions:
                    if player.task.done():
                        raise RuntimeError("Disconnected before spawn")
                    await asyncio.sleep(.1)

        async def count():
            for player in players:
                for material in ("diamond", "emerald"):
                    await console(f"minecraft:clear {player.name} minecraft:{material} 0")

        if phase == "restart":
            await count()
        for player, x in zip(players, (4104, 4106)):
            await console(f"minecraft:tp {player.name} {x}.5 -60 8.5")
            await console(f"minecraft:clear {player.name}")
        await console("minecraft:give FieldTest minecraft:diamond 3")
        await console("minecraft:give RidgeTest minecraft:emerald 2")
        await left.command("trade RidgeTest")
        await right.command("trade FieldTest")
        print("TRADE", [(p.name, p.menu, p.slots) for p in players], flush=True)
        if all(p.menu and p.slots == 90 for p in players):
            for player in players:
                await player.click(81)
                await player.click(1)
            await asyncio.sleep(2)
            if phase == "first":
                for player in players:
                    await player.click(0)
                await asyncio.sleep(13)
            else:
                left.send(19, var(left.menu))
                await left.writer.drain()
                await asyncio.sleep(2)
        await count()
        data = {p.name: dict(connected=not p.task.done(), windows=p.windows, messages=p.messages) for p in players}
        Path(phase + "-trade.json").write_text(json.dumps(data))
    finally:
        for player in players:
            if hasattr(player, "task"):
                player.close()
                await asyncio.gather(player.task, return_exceptions=True)


if __name__ == "__main__":
    stock_players.exercise = exercise
    sys.exit(asyncio.run(stock_players.main()))
