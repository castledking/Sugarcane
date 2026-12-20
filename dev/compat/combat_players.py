"""Protocol 777 clients for the isolated 26.3 OldCombatMechanics trial."""
import asyncio
import json
from pathlib import Path
import struct
import sys

import stock_players
from client import var


class Fighter(stock_players.Visitor):
    protocol = 777
    play_ids = {11: 12, 32: 33, 45: 46, 50: 50, 62: 63, 73: 74, 106: 106, 124: 125}

    def __init__(self, name):
        super().__init__(name)
        self.entity = None
        self.health = []

    def observe_play(self, pid, data):
        super().observe_play(pid, data)
        if pid == 50:
            self.entity, = struct.unpack_from(">i", data)
        if pid == 106:
            self.health.append(struct.unpack_from(">f", data)[0])


async def exercise(server, phase):
    attacker, defender = clients = [Fighter(name) for name in ("FieldTest", "RidgeTest")]

    async def console(command):
        server.stdin.write((command + "\n").encode())
        await server.stdin.drain()
        await asyncio.sleep(.6)

    async def strike():
        start = len(defender.health)
        before = defender.health[-1]
        attacker.send(1, var(defender.entity))
        await attacker.writer.drain()
        await asyncio.sleep(1)
        return [before, *defender.health[start:]]

    try:
        for player in clients:
            await player.connect()
            async with asyncio.timeout(20):
                while not player.positions:
                    if player.task.done():
                        raise RuntimeError("Login failed")
                    await asyncio.sleep(.1)
        for player, x, yaw in zip(clients, (4104, 4106), (-90, 90)):
            await console(f"minecraft:tp {player.name} {x}.5 -60 8.5 {yaw} 0")
            await console(f"minecraft:clear {player.name}")
            await console(f"minecraft:effect give {player.name} minecraft:instant_health 1 3 true")
            await console(f"minecraft:give {player.name} minecraft:diamond_sword")
            await console(f"minecraft:attribute {player.name} minecraft:attack_speed get")
            await console(f"minecraft:data get entity {player.name} SelectedItem")

        # Use the main hand, then send RELEASE_USE_ITEM (action 6 on 26.3).
        defender.send(67, var(0) + var(1) + struct.pack(">ff", 90, 0))
        await asyncio.sleep(.8)
        await console("minecraft:data get entity RidgeTest Inventory")
        guarded = await strike()
        defender.send(41, var(6) + bytes(8) + bytes([1]) + var(2))
        await asyncio.sleep(2.25)
        await console("minecraft:tp RidgeTest 4106.5 -60 8.5 90 0")
        released = await strike()
        await console("minecraft:data get entity RidgeTest Inventory")
        rows = [dict(name=p.name, entity=p.entity, connected=not p.task.done(),
                     position=p.positions[-1], protocol=p.protocol) for p in clients]
        Path(phase + "-combat.json").write_text(json.dumps(dict(
            players=rows, guarded=guarded, released=released), indent=2) + "\n")
    finally:
        for player in clients:
            if hasattr(player, "task"):
                player.close()
                await asyncio.gather(player.task, return_exceptions=True)
        await asyncio.sleep(1)


if __name__ == "__main__":
    stock_players.exercise = exercise
    sys.exit(asyncio.run(stock_players.main()))
