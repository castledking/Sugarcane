"""Two 26.3 clients make independent Minepacks deposits and check persistence."""
import asyncio
import json
from pathlib import Path
import struct
import sys

import stock_players
from client import take, var
from stock_players import Visitor


class Backpacker(Visitor):
    protocol = 777
    # Map only the protocol 777 clientbound packets handled by this probe to 779.
    play_ids = {11: 12, 17: 18, 18: 19, 20: 21, 32: 33, 45: 46, 60: 61, 62: 63, 73: 74}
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
        if not self.menu or self.slots != 45 or self.task.done():
            raise RuntimeError("Missing 9-slot backpack window")
        # No predicted changes. Use the latest state from the authoritative inventory.
        self.send(18, var(self.menu) + var(self.menu_state) + struct.pack(">hb", slot, 0) + var(0) + bytes(2))
        await self.writer.drain()
        await asyncio.sleep(.7)


async def exercise(server, phase):
    a, b = players = [Backpacker(name) for name in ("FieldTest", "RidgeTest")]

    async def console(command):
        server.stdin.write((command + "\n").encode())
        await server.stdin.drain()
        await asyncio.sleep(.9)

    windows = []

    async def pair(command):
        await asyncio.gather(a.command(command), b.command(command))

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
        await asyncio.sleep(1)
        if phase == "first":
            await pair("packprobe seed")
        for cycle in (phase, "reopen"):
            await pair("backpack")
            windows.append([[p.menu, p.slots] for p in players])
            if cycle == "first":
                for slot in (36, 4):
                    await asyncio.gather(*(p.click(slot) for p in players))
            await pair("packprobe " + cycle)
            await asyncio.sleep(1)
        clients = [dict(position=p.positions[-1], connected=not p.task.done()) for p in players]
        Path(phase + "-packs.json").write_text(json.dumps(dict(windows=windows, clients=clients), indent=2))
    finally:
        for p in players:
            if hasattr(p, "task"):
                p.close()
                await asyncio.gather(p.task, return_exceptions=True)
        await asyncio.sleep(1)


if __name__ == "__main__":
    stock_players.exercise = exercise
    sys.exit(asyncio.run(stock_players.main()))
