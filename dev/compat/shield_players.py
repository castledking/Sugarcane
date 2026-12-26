"""Three players watch the same crowd. The connections of two of them are much too slow for it for a while."""
import asyncio
import json
import math
from pathlib import Path
import re
import socket
import struct
import sys
import time

import stock_players
from client import string, take, var
from stock_players import Visitor

# Protocol 779
STREAM = {9: "block", 35: "event", 87: "blocks", 102: "data", 110: "passengers", 111: "inventory", 135: "attributes", 21: "slot"}
SWAP_HANDS = 55
RECORDS = 2
VIEW = 8


class Limit:
    """Reads only so many bytes per second, and leaves the rest where it is."""

    def __init__(self, reader):
        self.reader, self.rate, self.free = reader, None, 0

    async def readexactly(self, size):
        if self.rate:
            now = time.monotonic()
            self.free = max(self.free, now - .02) + size / self.rate
            if self.free > now:
                await asyncio.sleep(self.free - now)
        return await self.reader.readexactly(size)


class Watcher(Visitor):
    """Keeps what a game client would know about each entity."""

    def __init__(self, name, proxy=False):
        super().__init__(name)
        self.proxy = proxy  # Something in between takes everything from the server at once
        self.entities, self.targets, self.stream, self.seen, self.waits, self.chunks = {}, set(), [], {}, [], set()
        self.bytes, self.introduced, self.places, self.looks = 0, False, {}, {}

    async def connect(self):
        # Without this, the system would take several seconds of data ahead for a slow player
        sock = socket.socket()
        if not self.proxy:
            sock.setsockopt(socket.SOL_SOCKET, socket.SO_RCVBUF, 4096)
        sock.connect(("127.0.0.1", self.port))
        opened = asyncio.open_connection

        async def limited(*_):
            reader, writer = await opened(sock=sock, limit=2 ** 28 if self.proxy else 1024)
            self.limit = Limit(reader)
            return self.limit, writer

        asyncio.open_connection = limited
        try:
            await super().connect()
        finally:
            asyncio.open_connection = opened

    def dressed(self, number, entity):
        self.looks.setdefault(number, {(0, 0, 0)}).add(tuple(entity["wears"].get(slot, 0) for slot in (0, 1, 5)))

    def count(self, what):
        self.seen[what] = self.seen.get(what, 0) + 1

    def observe_config(self, pid, data):
        if not self.introduced:
            self.introduced = True
            self.send(0, string("en_us") + bytes([VIEW]) + var(0) + b"\x01\x7f" + var(1) + b"\x00\x01" + var(0))

    def observe_play(self, pid, data):
        self.bytes += len(data) + 2
        if pid == 125 and b"SHIELD clock" in data:
            self.waits.append(time.time() * 1000 - int(re.search(rb"SHIELD clock (\d+) end", data)[1]))
        elif pid == 47:
            self.chunks.add(struct.unpack_from(">ii", data))
        elif pid == 39:
            z, x = struct.unpack_from(">ii", data)
            self.chunks.discard((x, z))
        elif pid == 120:
            number, rest = take(data)
            self.count("record" if take(rest)[0] == RECORDS else "sound")
        elif pid == 49:
            self.count("particle")
        elif pid == 1:
            entity, rest = take(data)
            _, rest = take(rest[16:])
            x, y, z = struct.unpack_from(">ddd", rest)
            # A few bytes of motion, then the rotation and a number that is only used by some entities
            self.entities[entity] = dict(at=[x, y, z], turn=None, head=None, wears={}, motion=None)
        elif pid == 79:
            count, rest = take(data)
            for _ in range(count):
                number, rest = take(rest)
                self.entities.pop(number, None)
        elif pid in (36, 55, 56, 58, 86, 104, 105, 124):
            number, rest = take(data)
            entity = self.entities.get(number)
            if entity and number in self.targets:
                self.move(pid, entity, rest)
                if pid in (36, 55, 56):
                    self.places.setdefault(number, set()).add(tuple(math.floor(v * 4096 + .5) for v in entity["at"]))
                elif pid == 105:
                    self.dressed(number, entity)
        elif pid in STREAM:
            if pid == 35:
                number, what = struct.unpack(">ib", data)
                if number not in self.targets:
                    return
                if what == SWAP_HANDS:
                    self.count("swap")
                    wears = self.entities[number]["wears"]
                    wears[0], wears[1] = wears.get(1, 0), wears.get(0, 0)
                    self.dressed(number, self.entities[number])
                    return
            elif pid in (102, 110, 135) and take(data)[0] not in self.targets:
                return
            self.stream.append((STREAM[pid], data.hex()))

    def move(self, pid, entity, rest):
        at = entity["at"]
        if pid == 36:
            self.count("position")
            kind, rest = take(rest)
            if kind:
                steps, rest = take(rest)
                for _ in range(steps):
                    entity["at"] = list(struct.unpack_from(">ddd", rest))
                    _, rest = take(rest[24:])
                rest = rest[1:]
            else:
                entity["at"], rest = list(struct.unpack_from(">ddd", rest)), rest[24:]
            turns = struct.unpack_from(">fff", rest)
            yaw, pitch, head = (math.floor(turn * 256 / 360) & 255 for turn in turns)
            entity["turn"], entity["head"] = [yaw, pitch], head
        elif pid in (55, 56):
            self.count("move")
            properties, rest = take(rest)
            steps = properties >> 1
            if steps:
                rest = rest[1:]
            for _ in range(max(1, steps)):
                if steps:
                    _, rest = take(rest)
                for i, delta in enumerate(struct.unpack_from(">hhh", rest)):
                    if delta:
                        at[i] = (math.floor(at[i] * 4096 + .5) + delta) / 4096
                rest = rest[6:]
            if pid == 56:
                entity["turn"] = list(rest[:2])
        elif pid == 58:
            self.count("move")
            entity["turn"] = list(rest[1:3])
        elif pid == 86:
            self.count("head")
            entity["head"] = rest[0]
        elif pid == 104:
            self.count("motion")
            entity["motion"] = rest.hex()
        elif pid == 124:
            self.count("swing")
        elif pid == 105:
            self.count("equipment")
            more = 128
            while more:
                more, slot = rest[0] & 128, rest[0] & 127
                amount, rest = take(rest[1:])
                item = 0
                if amount:
                    item, rest = take(rest)
                    if rest[:2] != b"\0\0":
                        raise ValueError(("item with components", rest[:20]))
                    rest = rest[2:]
                entity["wears"][slot] = item

    def snapshot(self):
        return {str(number): dict(e, at=list(e["at"]), wears=[e["wears"].get(slot, 0) for slot in (0, 1, 5)])
                for number, e in self.entities.items() if number in self.targets}


async def exercise(server, phase):
    lines, players, notes = asyncio.Queue(), [], dict(never_there=[], never_worn=[])
    write = sys.stdout.buffer.write

    class Tap:
        """The server's output passes here on its way to the log."""
        def write(self, line):
            write(line)
            if b"SHIELD " in line:
                lines.put_nowait(line[line.index(b"SHIELD ") + 7:].decode().strip())

    sys.stdout = type("Out", (), dict(buffer=Tap(), write=sys.stdout.write, flush=sys.stdout.flush))()

    async def console(command, wait=.5):
        server.stdin.write((command + "\n").encode())
        await server.stdin.drain()
        await asyncio.sleep(wait)

    async def answer(command, start):
        await console("shieldprobe " + command, 0)
        while True:
            line = await asyncio.wait_for(lines.get(), 10)
            if line.startswith(start):
                return line[len(start):]

    async def paces():
        first = await answer("pace", "pace FieldTest ")
        return [int(first)] + [int((await asyncio.wait_for(lines.get(), 10)).split()[-1]) for _ in players[1:]]

    try:
        if phase == "restart":
            await console("sugarcane set server networking.lag-shield false")
        for name in ("FieldTest", "RidgeTest", "Sched1"):
            player = Watcher(name, name == "Sched1")
            players.append(player)
            await player.connect()
            async with asyncio.timeout(20):
                while not player.positions:
                    if player.task.done():
                        player.task.result()
                    await asyncio.sleep(.1)
            await console(f"minecraft:tp {name} 4104.5 -60 8.5", .7)
        slow, normal, behind = players
        targets = set(json.loads(await answer("start", "targets ")))
        for player in players:
            player.targets = targets
            for number in targets & player.entities.keys():
                player.places[number] = {tuple(math.floor(v * 4096 + .5) for v in player.entities[number]["at"])}
        await console("shieldprobe clock", 1)
        async with asyncio.timeout(20):  # The chunks around them must not be part of what follows
            while min(len(player.chunks) for player in players) < 300:
                await asyncio.sleep(.1)

        def reset():
            for player in players:
                player.seen, player.stream, player.waits, player.bytes = {}, [], [], 0

        def results():
            return {p.name: dict(seen=dict(p.seen), stream=list(p.stream), waits=list(p.waits), kbit=round(p.bytes * .008 / (time.monotonic() - start))) for p in players}

        reset()
        start = time.monotonic()
        slow.limit.rate, behind.limit.rate = 25_000, 60_000
        await console("shieldprobe act 340", 9)
        notes["busy"] = await paces()
        notes["slow"] = results()
        slow.limit.rate = behind.limit.rate = None
        await asyncio.sleep(12)  # Everything still moves while the connection recovers
        notes["all"] = results()
        notes["truth"] = json.loads(await answer("truth", "truth "))
        await asyncio.sleep(.3)
        notes["known"] = {p.name: p.snapshot() for p in players}
        # Every place where the slow player saw something has to be one where it was
        cart = normal.places[max(targets)]  # Whoever just left it is still there
        for player in (slow, behind):
            for number, places in player.places.items():
                if strange := places - normal.places.get(number, set()) - cart:
                    notes["never_there"].append([player.name, number, sorted(strange)])
            for number, looks in player.looks.items():
                if strange := looks - normal.looks.get(number, set()):
                    notes["never_worn"].append([player.name, number, sorted(strange)])
        notes["places"] = [sum(map(len, p.places.values())) for p in players]

        reset()
        for player in players:
            player.chunks.clear()
        start = time.monotonic()
        slow.limit.rate = behind.limit.rate = 250_000
        await console("minecraft:tp @a 12296.5 -60 8.5", 0)
        await asyncio.sleep(12)
        notes["chunks"] = {p.name: dict(waits=p.waits, chunks=sorted(p.chunks), bytes=p.bytes) for p in players}
        for _ in range(12):  # A connection that was slow twice has to be good for a little longer
            notes["end"] = await paces()
            if set(notes["end"]) == {1}:
                break
            await asyncio.sleep(1)
        notes["connected"] = not any(p.task.done() for p in players)
        Path(phase + "-shield.json").write_text(json.dumps(notes))
    finally:
        for player in players:
            player.close()
            await asyncio.gather(player.task, return_exceptions=True)
        await asyncio.sleep(1)


if __name__ == "__main__":
    stock_players.exercise = exercise
    sys.exit(asyncio.run(stock_players.main()))
