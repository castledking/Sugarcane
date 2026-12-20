"""Protocol 779 potion pickup and throw trial inside the disposable network namespace."""
import asyncio
import json
from pathlib import Path
import struct
import sys
import time

import stock_players
from client import take, var


class Brewer(stock_players.Visitor):
    def __init__(self, name):
        super().__init__(name)
        self.entity = None
        self.events = []
        self.start = time.monotonic()
        self.stage = "login"

    def record(self, key, *info):
        self.events.append([round(1000 * (time.monotonic() - self.start)), self.stage, key, *info])

    def observe_play(self, pid, data):
        super().observe_play(pid, data)
        if pid == 51:
            self.entity, = struct.unpack_from(">i", data)
        if pid == 128:
            item, data = take(data)
            player, data = take(data)
            amount, remain = take(data)
            if remain:
                raise ValueError("Unexpected trailing packet bytes")
            self.record("pickup", item, player, amount)
        if pid == 23:
            size, data = take(data)
            duration, remain = take(data[size:])
            if remain:
                raise ValueError("Unexpected trailing packet bytes")
            self.record("cooldown", data[:size].decode(), duration)
        if pid == 21:
            container, rest = take(data)
            _, rest = take(rest)
            slot, = struct.unpack_from(">h", rest)
            count, _ = take(rest[2:])
            if container == 0 and 36 <= slot <= 45:
                self.record("slot", slot, count)
        if pid == 1:
            entity, rest = take(data)
            kind, _ = take(rest[16:])
            self.record("entity", entity, kind)

    async def use(self, sequence, hand=0):
        self.record("use", sequence, hand)
        self.send(67, var(hand) + var(sequence) + struct.pack(">ff", 0, 0))
        await self.writer.drain()


async def exercise(server, phase):
    clients = [Brewer(name) for name in ("FieldTest", "RidgeTest")]
    pos = (4104.5, 12296.5)

    async def console(*lines, wait=.5):
        for line in lines:
            server.stdin.write((line + "\n").encode())
        await server.stdin.drain()
        await asyncio.sleep(wait)

    async def snapshot(stage, wait=.5):
        for c in clients:
            c.stage = stage
        print("POTION_INVENTORY " + stage, flush=True)
        await console(*(f"minecraft:data get entity {c.name} Inventory" for c in clients), wait=wait)

    try:
        for c, x in zip(clients, pos):
            await c.connect()
            async with asyncio.timeout(20):
                while not c.positions:
                    if c.task.done():
                        raise RuntimeError("Login failed")
                    await asyncio.sleep(.1)
            await console(f"minecraft:tp {c.name} {x} -60 8.5 0 0", wait=.8)
        await snapshot("initial")
        # Drop actual item entities at each player. On restart refill the first splash stack.
        pickups = (("splash_potion", 17), ("potion", 3), ("lingering_potion", 3), ("stone", 2))
        for item, size in (pickups if phase == "first" else (("splash_potion", 2),)):
            for c in clients:
                c.stage = item
            commands = []
            for c, x, potion in zip(clients, pos, ("water", "awkward")):
                components = ',components:{"minecraft:potion_contents":{potion:"minecraft:' + potion + '"}}' if item != "stone" else ""
                nbt = '{PickupDelay:0s,Item:{id:"minecraft:' + item + '",count:1' + components + '}}'
                commands.extend([f"minecraft:summon item {x} -60 8.5 {nbt}"] * size)
            await console(*commands, wait=1.25)
        await snapshot("ready")
        sequence = 0

        async def use(stage, wait, hand=0):
            nonlocal sequence
            sequence += 1
            for c in clients:
                c.stage = stage
            await asyncio.gather(*(c.use(sequence, hand) for c in clients))
            await asyncio.sleep(wait)

        async def select(slot):
            for c in clients:
                c.send(54, struct.pack(">h", slot))
            await asyncio.sleep(.3)

        async def action(stage, key):
            nonlocal sequence
            sequence += 1
            for c in clients:
                c.stage = stage
                c.record("action", key)
                c.send(41, var(key) + bytes(8) + bytes([1]) + var(sequence))
            await asyncio.sleep(.35)

        await use("veto", .22)
        await snapshot("veto", .32)
        await use("first", .18)
        await use("early", .24)
        await snapshot("early", 1.1)
        await use("after", 1.3)
        await snapshot("after")

        await select(2)
        await use("interrupted", .25)
        await action("release", 6)  # RELEASE_USE_ITEM
        await snapshot("release")
        await use("drink", 3.4)
        await snapshot("drink")

        await select(3)
        await action("swap", 8)  # SWAP_ITEM_WITH_OFFHAND
        await snapshot("swap")
        await use("offhand", .18, 1)
        await use("retry", 1.2, 1)
        await action("return", 8)
        await select(0)
        await snapshot("end")
        rows = [dict(name=c.name, entity=c.entity, connected=not c.task.done(), protocol=c.protocol,
                     position=c.positions[-1], events=c.events) for c in clients]
        Path(phase + "-potions.json").write_text(json.dumps(rows, indent=2) + "\n")
    finally:
        for c in clients:
            if hasattr(c, "task"):
                c.close()
                await asyncio.gather(c.task, return_exceptions=True)
        await asyncio.sleep(1)


if __name__ == "__main__":
    stock_players.exercise = exercise
    sys.exit(asyncio.run(stock_players.main()))
