"""Two protocol 779 players test LifeStealZ in a private loopback network."""
import asyncio
import json
import sqlite3
from contextlib import closing
from pathlib import Path
import struct
import sys

import stock_players
from client import java_uuid, string, var


class Player(stock_players.Visitor):
    def __init__(self, name):
        super().__init__(name)
        self.entity = None
        self.hp = []
        self.respawns = 0
        self.replies = []

    async def connect(self):
        # Different loopback addresses avoid the default anti-alt rule.
        local = "127.0.0.2" if self.name == "FieldTest" else "127.0.0.3"
        self.reader, self.writer = await asyncio.open_connection("127.0.0.1", self.port, local_addr=(local, 0))
        self.send(0, var(self.protocol) + string("127.0.0.1") + struct.pack(">H", self.port) + var(2))
        self.send(0, string(self.name) + java_uuid(("OfflinePlayer:" + self.name).encode()).bytes)
        self.task = asyncio.create_task(self.read())
        async with asyncio.timeout(20):
            while not self.hp or self.entity is None or not self.positions:
                if self.task.done():
                    await self.task
                    raise RuntimeError("Disconnected during login")
                await asyncio.sleep(.1)

    def observe_play(self, pid, data):
        super().observe_play(pid, data)
        if pid == 125 and b"You currently have " in data:
            self.replies.append(data.hex())
        elif pid == 51:
            self.entity, = struct.unpack_from(">i", data)
        elif pid == 107:
            self.hp.append(struct.unpack_from(">f", data)[0])
        elif pid == 85:
            self.respawns += 1


async def exercise(server, phase):
    names = ("FieldTest", "RidgeTest")
    a, b = [Player(name) for name in (names if phase == "first" else names[::-1])]
    data = {"phase": phase, "attacker": a.name, "defender": b.name}

    async def console(command):
        server.stdin.write((command + "\n").encode())
        await server.stdin.drain()
        await asyncio.sleep(.52)

    async def read_state(label):
        for p in (a, b):
            await console("minecraft:attribute " + p.name + " minecraft:max_health base get")
            await console("minecraft:data get entity " + p.name + " Inventory")
        before = [len(p.replies) for p in (a, b)]
        await asyncio.gather(a.command("hearts"), b.command("hearts"))
        replies = [p.replies[n:] for p, n in zip((a, b), before)]
        with closing(sqlite3.connect("file:plugins/LifeStealZ/userData.db?mode=ro", uri=True)) as db:
            rows = db.execute("select uuid, name, maxhp from hearts order by name").fetchall()
        data[label] = dict(replies=replies, sqlite=rows, positions=[p.positions[-1] for p in (a, b)])

    try:
        await a.connect()
        await b.connect()
        await asyncio.sleep(2)
        await console(f"minecraft:tp {a.name} 4104.5 -60 8.5 -90 0")
        await console(f"minecraft:tp {b.name} 12296.5 -60 8.5 90 0")
        await read_state("start")
        await asyncio.gather(a.command("withdrawheart 1"), b.command("withdrawheart 1"))
        await read_state("after_withdraw")
        for p in (a, b):
            p.send(67, var(0) + var(1) + struct.pack(">ff", 0, 0))
        await asyncio.sleep(1.0)
        await read_state("used")
        await console(f"minecraft:tp {b.name} 4106.5 -60 8.5 90 0")
        await console(f"minecraft:effect give {a.name} minecraft:strength 6 9 true")
        await asyncio.sleep(1.0)
        data["pre_attack"] = [dict(respawns=p.respawns, hp=p.hp[-1]) for p in (a, b)]
        data["combat_positions"] = [p.positions[-1] for p in (a, b)]
        a.send(1, var(b.entity))
        await a.writer.drain()
        async with asyncio.timeout(10):
            while b.hp[-1] != 0:
                await asyncio.sleep(.1)
        await asyncio.sleep(.8)
        b.send(12, var(0))  # PERFORM_RESPAWN
        async with asyncio.timeout(12):
            while b.respawns <= data["pre_attack"][1]["respawns"] or b.hp[-1] <= 0:
                await asyncio.sleep(.1)
        b.send(44)
        await asyncio.sleep(1.5)
        await read_state("after_pvp")
    finally:
        data["clients"] = [dict(name=p.name, connected=hasattr(p, "task") and not p.task.done(), entity=p.entity,
                                hp=p.hp, respawns=p.respawns) for p in (a, b)]
        Path(phase + "-hearts.json").write_text(json.dumps(data, indent=2) + "\n")
        for p in (a, b):
            if hasattr(p, "task"):
                p.close()
                await asyncio.gather(p.task, return_exceptions=True)
        await asyncio.sleep(1)


if __name__ == "__main__":
    stock_players.exercise = exercise
    sys.exit(asyncio.run(stock_players.main()))
