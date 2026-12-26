"""Three players travel between two places whose blocks change all the time, and write down what they are told."""
import asyncio
import base64
import json
from pathlib import Path
import struct
import sys
import zlib

import stock_players
from client import string, var
from stock_players import Visitor

PLACES = (4104, 12296)
VIEW = 5
CHUNKS = {(place // 16 - 1 + i % 3, i // 3 - 1) for place in PLACES for i in range(9)}


def signed(value, bits):
    """The last bits of a packed position, which can be negative."""
    value &= (1 << bits) - 1
    return value - (value >> bits - 1 << bits)


class Traveller(Visitor):
    def __init__(self, name):
        super().__init__(name)
        self.introduced, self.loaded, self.told = False, set(), []

    def observe_config(self, pid, data):
        if not self.introduced:
            self.introduced = True
            self.send(0, string("en_us") + bytes([VIEW]) + var(0) + b"\x01\x7f" + var(1) + b"\x00\x01" + var(0))

    def tell(self, kind, chunk, data=b""):
        self.told.append((kind, *chunk, base64.b64encode(zlib.compress(data, 1)).decode()))

    def observe_play(self, pid, data):
        if pid == 47:
            chunk = struct.unpack_from(">ii", data)
            self.loaded.add(chunk)
            if chunk in CHUNKS:
                self.tell("chunk", chunk, data[8:])
        elif pid == 39:
            z, x = struct.unpack_from(">ii", data)
            self.loaded.discard((x, z))
            if (x, z) in CHUNKS:
                self.tell("forget", (x, z))
        elif pid == 9:
            place = struct.unpack_from(">q", data)[0]
            chunk = place >> 42, signed(place >> 12, 26) >> 4
            if chunk in CHUNKS:
                self.tell("block", chunk, data)
        elif pid == 87:
            place = struct.unpack_from(">q", data)[0]
            chunk = place >> 42, signed(place >> 20, 22)
            if chunk in CHUNKS:
                self.tell("blocks", chunk, data)


async def exercise(server, phase):
    lines, players = asyncio.Queue(), []
    write = sys.stdout.buffer.write

    class Tap:
        """The server's output passes here on its way to the log."""
        def write(self, line):
            write(line)
            if b"CHUNKS " in line:
                lines.put_nowait(line[line.index(b"CHUNKS ") + 7:].decode().strip())

    sys.stdout = type("Out", (), dict(buffer=Tap(), write=sys.stdout.write, flush=sys.stdout.flush))()

    async def console(command, wait=.5):
        server.stdin.write((command + "\n").encode())
        await server.stdin.drain()
        await asyncio.sleep(wait)

    async def answers(command, start, count):
        await console("chunkprobe " + command, 0)
        found = []
        while len(found) < count:
            line = await asyncio.wait_for(lines.get(), 60)
            if line.startswith(start):
                found.append(line[len(start):].strip())
        return found

    async def finished(what):
        for _ in range(18):
            while not (await asyncio.wait_for(lines.get(), 60)).startswith(what):
                pass

    async def travel(to, wait, arrive=True):
        """Everyone goes there. Without waiting they may leave again before all chunks arrived."""
        await console("\n".join(f"minecraft:tp {player.name} {PLACES[to]}.5 200 8.5" for player in players), wait)
        if arrive:
            there = {chunk for chunk in CHUNKS if abs(chunk[0] - PLACES[to] // 16) < 2}
            async with asyncio.timeout(20):
                while any(not there <= player.loaded for player in players):
                    await asyncio.sleep(.1)
            await asyncio.sleep(wait)

    def mark(name):
        for player in players:
            player.told.append(("mark", 0, 0, name))

    try:
        for name in ("FieldTest", "RidgeTest", "Sched1"):
            player = Traveller(name)
            players.append(player)
            await player.connect()
            async with asyncio.timeout(20):
                while not player.positions:
                    if player.task.done():
                        player.task.result()
                    await asyncio.sleep(.1)
            await console(f"gamemode spectator {name}", .1)
        await console("chunkprobe hook RidgeTest")
        ids = json.loads((await answers("prepare", "ids", 1))[0])
        await finished("filled")
        await travel(0, 1)

        await console("chunkprobe churn 300", 0)
        for hop, wait in enumerate((.8, .3, .5, .4, .8, .3, .6)):
            await travel(hop + 1 & 1, wait, False)
        await travel(0, 1)
        await finished("churned")
        await travel(1, 1)
        await travel(0, 1)
        mark("quiet")  # Nothing changes anymore, so everybody must get the same from here on
        for hop in range(4):
            await travel(hop + 1 & 1, .5)
        repeated = int((await answers("repeated", "repeated", 1))[0])
        await console("sugarcane set server networking.compress-on-workers false")
        mark("without workers")
        for hop in range(2):
            await travel(hop + 1 & 1, .5)
        await answers("truth " + phase, "truth", 18)
        Path(phase + "-chunks.json").write_text(json.dumps(dict(
            ids=ids, repeated=repeated, connected=not any(p.task.done() for p in players), compressed=players[0].compressed,
            told={p.name: p.told for p in players})))
        await console("sugarcane set server networking.compress-on-workers true")
    finally:
        for player in players:
            player.close()
            await asyncio.gather(player.task, return_exceptions=True)
        await asyncio.sleep(1)


if __name__ == "__main__":
    stock_players.exercise = exercise
    sys.exit(asyncio.run(stock_players.main()))
