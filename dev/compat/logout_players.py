"""Exercise two non-operators with real protocol 779 attacks and deliberate disconnects."""
import asyncio
import json
from pathlib import Path
import struct
import sys

from client import var
import stock_players


class Fighter(stock_players.Visitor):
    def __init__(self, name):
        super().__init__(name)
        self.entity = None
        self.health = []
        self.respawns = 0
        self.chat = []

    def observe_play(self, pid, data):
        super().observe_play(pid, data)
        if pid == 125 and len(data) < 4096:
            self.chat.append(data.hex())
        if pid == 51:
            self.entity, = struct.unpack_from(">i", data)
        elif pid == 107:
            self.health.append(struct.unpack_from(">f", data)[0])
        elif pid == 85:
            self.respawns += 1


async def exercise(server, phase):
    first, second = "FieldTest", "RidgeTest"
    if phase == "restart":
        first, second = second, first
    players = []
    results = dict(phase=phase, attacker=first, defender=second, hits=[])

    async def console(command):
        server.stdin.write((command + "\n").encode())
        await server.stdin.drain()
        await asyncio.sleep(.65)

    async def connect(name):
        player = Fighter(name)
        players.append(player)
        await player.connect()
        async with asyncio.timeout(20):
            while not player.positions or player.entity is None or not player.health:
                if player.task.done():
                    await player.task
                    raise RuntimeError("Disconnected during spawn")
                await asyncio.sleep(.1)
        if player.health[-1] <= 0:
            player.send(12, var(0))  # PERFORM_RESPAWN
            async with asyncio.timeout(14):
                while not player.respawns or player.health[-1] <= 0:
                    await asyncio.sleep(.1)
            player.send(44)
        return player

    async def disconnect(player):
        if player.task.done():
            await player.task
            raise RuntimeError("Premature disconnect")
        player.close()
        await asyncio.gather(player.task, return_exceptions=True)
        await asyncio.sleep(1.5)

    async def state(label):
        await asyncio.gather(a.command("logoutprobe " + label), b.command("logoutprobe " + label))

    async def timer(player):
        start = len(player.chat)
        await player.command("combat-timer")
        return player.chat[start:]

    async def line_up():
        for p, x, yaw in [(a, 4104, -90), (b, 4106, 90)]:
            await console(f"minecraft:tp {p.name} {x}.5 -60 8.5 {yaw} 0")
        await asyncio.sleep(.65)

    async def attack():
        start = len(b.health)
        a.send(1, var(b.entity))
        await a.writer.drain()
        await asyncio.sleep(.95)
        results["hits"].append(dict(health=b.health[start-1:], attacker=a.entity, defender=b.entity,
                                    positions=[a.positions[-1], b.positions[-1]]))

    try:
        a, b = await connect(first), await connect(second)
        await line_up()
        await state("before")
        await attack()
        await state("tagged")
        results["activeTimer"] = await asyncio.gather(timer(a), timer(b))
        await asyncio.sleep(8)
        await state("expired")
        results["expiredTimer"] = await asyncio.gather(timer(a), timer(b))
        await disconnect(b)
        b = await connect(second)
        await line_up()
        await state("safe")
        await attack()
        await state("retagged")
        await disconnect(b)
        b = await connect(second)
        await asyncio.sleep(1)
        await state("returned")
        results["clients"] = [dict(name=p.name, health=p.health, respawns=p.respawns, entity=p.entity,
                                   connected=not p.task.done()) for p in players]
        Path(phase + "-logout.json").write_text(json.dumps(results, indent=2) + "\n")
    finally:
        for p in players:
            if hasattr(p, "task") and not p.closed:
                p.close()
                await asyncio.gather(p.task, return_exceptions=True)
        await asyncio.sleep(1)


if __name__ == "__main__":
    stock_players.exercise = exercise
    sys.exit(asyncio.run(stock_players.main()))
