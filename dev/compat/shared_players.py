"""Three players watch the same things. One has a hooked connection, and one speaks another language."""
import asyncio
import json
from pathlib import Path
import struct
import sys

import stock_players
from client import string, take, var
from stock_players import Visitor

# Protocol 779. These start with the number of an entity
ENTITY = {1: "add", 3: "animate", 26: "damage", 36: "position", 44: "hurt", 55: "move", 56: "move and turn", 57: "minecart", 58: "turn",
          86: "head", 102: "data", 104: "motion", 105: "equipment", 110: "passengers", 135: "attributes"}
OTHER = {9: "block", 87: "blocks", 119: "entity sound", 120: "sound", 128: "take item"}


class Watcher(Visitor):
    def __init__(self, name, language):
        super().__init__(name)
        self.language, self.stream, self.targets = language, [], ()

    def observe_config(self, pid, data):
        if self.language:
            self.send(0, string(self.language) + b"\x08" + var(0) + b"\x01\x7f" + var(1) + b"\x00\x01" + var(0))
            self.language = None

    def observe_play(self, pid, data):
        super().observe_play(pid, data)
        if pid in ENTITY:
            if take(data)[0] in self.targets:
                self.stream.append((ENTITY[pid], data.hex()))
        elif pid == 35:
            if struct.unpack_from(">i", data)[0] in self.targets:
                self.stream.append(("event", data.hex()))
        elif pid == 79:
            count, rest = take(data)
            for _ in range(count):
                number, rest = take(rest)
                if number in self.targets:
                    self.stream.append(("remove", str(number)))
        elif pid in OTHER:
            self.stream.append((OTHER[pid], data.hex()))


async def exercise(server, phase):
    targets, everyone = asyncio.get_running_loop().create_future(), []
    write = sys.stdout.buffer.write

    class Tap:
        """The server's output passes here on its way to the log."""
        def write(self, line):
            write(line)
            if b"SHARED targets [" in line and not targets.done():
                targets.set_result(json.loads(line[line.index(b"["):].split(b"targets ")[1]))

    sys.stdout = type("Out", (), dict(buffer=Tap(), write=sys.stdout.write, flush=sys.stdout.flush))()

    async def console(command, wait=.5):
        server.stdin.write((command + "\n").encode())
        await server.stdin.drain()
        await asyncio.sleep(wait)

    try:
        for name, language, x, z in (("FieldTest", "en_us", 4100.5, 8.5), ("RidgeTest", "en_us", 4101.5, 8.5), ("Sched1", "de_de", 4102.5, 8.5),
                                     ("Sched2", None, 4104.5, 4.5)):
            player = Watcher(name, language)
            everyone.append(player)
            await player.connect()
            async with asyncio.timeout(20):
                while not player.positions:
                    if player.task.done():
                        player.task.result()
                    await asyncio.sleep(.1)
            await console(f"minecraft:tp {name} {x} -60 {z}", .7)
        *viewers, actor = everyone
        await console("sharedprobe hook RidgeTest")
        if phase == "restart":
            await console("sugarcane set server networking.encode-shared-packets-once false")
        await console("sharedprobe start")
        numbers = await asyncio.wait_for(targets, 10)
        for viewer in viewers:
            viewer.targets = numbers
        await asyncio.sleep(1)
        await console("sharedprobe act", 0)
        x, y, z = actor.positions[-1]
        for step in range(60):  # Walks and turns like a game client meanwhile
            x += .1 if step % 20 < 10 else -.1
            actor.send(31, struct.pack(">dddffB", x, y, z, step * 11 % 360, step % 50, 1))
            actor.send(13)  # The server accepts one position per client tick
            await asyncio.sleep(.05)
        await asyncio.sleep(1.5)
        await console("sharedprobe state")
        connected = not any(p.task.done() for p in everyone)
        Path(phase + "-shared.json").write_text(json.dumps(dict(connected=connected, compressed=everyone[0].compressed,
                                                                 actor=numbers[0], streams={v.name: v.stream for v in viewers})))
    finally:
        for player in everyone:
            player.close()
            await asyncio.gather(player.task, return_exceptions=True)
        await asyncio.sleep(1)


if __name__ == "__main__":
    stock_players.exercise = exercise
    sys.exit(asyncio.run(stock_players.main()))
