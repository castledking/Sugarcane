"""Drive simultaneous /skills opens from two unprivileged clients in the isolated lab."""
import asyncio
import json
from pathlib import Path
import sys

from client import string, take, var
import stock_players
from wire_players import WireClient


class Viewer(WireClient):
    def __init__(self, name, protocol):
        # 778 and 779 use the same packet ids for this scenario.
        super().__init__(name, 777 if protocol == 777 else 779)
        self.protocol = protocol
        if protocol == 777:
            self.play_ids.update({18: 19, 60: 61})
        self.screens, self.contents = [], []

    def observe_play(self, pid, data):
        if pid == 61:
            window, rest = take(data)
            kind, title = take(rest)
            self.screens.append([window, kind, title.hex()])
        elif pid == 19:
            window, rest = take(data)
            if window:
                _, contents = take(rest)
                count, items = take(contents)
                self.contents.append([window, count, len(items), b"Farming" in items])


async def exercise(server, stage):
    phase, protocol = stage.split("-")
    players = [Viewer(n, int(protocol)) for n in ("FieldTest", "RidgeTest")]

    async def console(line):
        server.stdin.write((line + "\n").encode())
        await server.stdin.drain()
        await asyncio.sleep(.5)

    async def wait_until(test):
        async with asyncio.timeout(20):
            while not test():
                for p in players:
                    if hasattr(p, "task") and p.task.done():
                        await p.task
                        raise RuntimeError(f"{p.name} disconnected")
                await asyncio.sleep(.05)

    try:
        await asyncio.sleep(2)
        for p, x in zip(players, (4104.5, 12296.5)):
            await p.connect()
            await wait_until(lambda: p.positions)
            await console(f"minecraft:tp {p.name} {x} -60 8.5")
            await wait_until(lambda: p.positions[-1][0] == x)
        await asyncio.sleep(2)
        for p in players:
            await console(f"minecraft:data get entity {p.name} Inventory[{{Slot:0b}}]")
        for index in range(18):
            for p in players:
                p.send(7, string("skills"))
            await asyncio.gather(*(p.writer.drain() for p in players))
            await wait_until(lambda: all(len(p.contents) > index for p in players))
            for p in players:
                p.send(19, var(p.screens[index][0]))
            await asyncio.gather(*(p.writer.drain() for p in players))
            await asyncio.sleep(.45)
        await asyncio.sleep(1)
        for p in players:
            await console(f"minecraft:data get entity {p.name} Inventory[{{Slot:0b}}]")
    finally:
        snapshots = {p.name: dict(connected=hasattr(p, "task") and not p.task.done(),
                                  position=p.positions[-1] if p.positions else None, protocol=p.protocol,
                                  screens=p.screens, contents=p.contents) for p in players}
        Path(phase + "-skills.json").write_text(json.dumps(snapshots, indent=2))
        for p in players:
            if hasattr(p, "task"):
                p.close()
                await asyncio.gather(p.task, return_exceptions=True)
        await asyncio.sleep(1)


if __name__ == "__main__":
    stock_players.exercise = exercise
    sys.exit(asyncio.run(stock_players.main()))
