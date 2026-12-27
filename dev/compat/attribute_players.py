"""One player watches another and a villager, and keeps the attributes its game would have for them."""
import asyncio
import json
import os
from pathlib import Path
import struct
import sys

import stock_players
from client import take
from stock_players import Visitor


class Watcher(Visitor):
    protocol = int(os.environ["ATTRIBUTE_PROTOCOL"])
    # 26.4 added one packet near the start of the list, so every later number moved up
    play_ids = {n: n + (n > 1) for n in range(144)} if protocol == 777 else None

    def __init__(self, name):
        super().__init__(name)
        self.known, self.packets = {}, {}

    def observe_play(self, pid, data):
        super().observe_play(pid, data)
        if pid == 1:
            self.known[take(data)[0]] = {}
        elif pid == 79:
            count, rest = take(data)
            for _ in range(count):
                number, rest = take(rest)
                self.known.pop(number, None)
        elif pid == 135:
            entity, rest = take(data)
            count, rest = take(rest)
            self.packets[entity] = self.packets.get(entity, 0) + 1
            for _ in range(count):
                number, rest = take(rest)
                base, = struct.unpack_from(">d", rest)
                count, rest = take(rest[8:])
                modifiers = {}
                for _ in range(count):
                    size, rest = take(rest)
                    key, rest = rest[:size].decode(), rest[size:]
                    amount, = struct.unpack_from(">d", rest)
                    operation, rest = take(rest[8:])
                    modifiers[key] = [amount, operation]
                self.known.setdefault(entity, {})[str(number)] = [base, modifiers]


async def exercise(server, phase):
    truths, notes, everyone = asyncio.Queue(), [], []
    write = sys.stdout.buffer.write

    class Tap:
        """The server's output passes here on its way to the log."""
        def write(self, line):
            write(line)
            if b"ATTRIBUTES {" in line:
                truths.put_nowait(json.loads(line[line.index(b"{"):]))

    sys.stdout = type("Out", (), dict(buffer=Tap(), write=sys.stdout.write, flush=sys.stdout.flush))()

    async def console(command, wait):
        server.stdin.write((command + "\n").encode())
        await server.stdin.drain()
        await asyncio.sleep(wait)

    async def join(name, x):
        player = Watcher(name)
        everyone.append(player)
        await player.connect()
        async with asyncio.timeout(20):
            while not player.positions:
                await asyncio.sleep(.1)
        await console(f"minecraft:tp {name} {x} -60 8.5", .7)
        return player

    async def step(action, target, watchers, wait=.6):
        """Do something to the target, then compare what each player was sent with the truth."""
        before = {w.name: dict(w.packets) for w in watchers}
        await console(f"attributeprobe {action} {target}", wait)
        await console(f"attributeprobe truth {target}", 0)
        truth = await asyncio.wait_for(truths.get(), 10)
        await asyncio.sleep(.3)
        number, note = truth["id"], dict(action=action, target=target, wear=truth["wear"], packets={}, wrong={})
        for w in watchers:
            known = w.known.get(number, {})
            note["packets"][w.name] = w.packets.get(number, 0) - before[w.name].get(number, 0)
            note["wrong"][w.name] = {k: [v, truth["attributes"].get(k)] for k, v in known.items() if v != truth["attributes"].get(k)}
            note["known"] = min(note.get("known", 99), len(known))
        notes.append(note)

    try:
        eye, other = await join("FieldTest", 4104.5), await join("RidgeTest", 4107.5)
        await console("attributeprobe villager", 1)
        for action, wait in (("wear", .6), ("hits", 1.6), ("faster", .6), ("undo", .6), ("undo_seen", .6), ("break", 1), ("slower", .6), ("strip", .6)):
            await step(action, "RidgeTest", [eye, other], wait)
        late = await join("Sched1", 4105.5)  # Comes in later and has to end up with the same values
        await step("hits", "RidgeTest", [eye, other, late], 1.6)
        for action in ("wear", "faster", "undo", "undo_seen", "slower", "strip"):
            await step(action, "villager", [eye, late])
        connected = not any(p.task.done() for p in everyone)
        Path(phase + "-attributes.json").write_text(json.dumps(dict(steps=notes, connected=connected)))
    finally:
        for player in everyone:
            player.close()
            await asyncio.gather(player.task, return_exceptions=True)
        await asyncio.sleep(1)


if __name__ == "__main__":
    stock_players.exercise = exercise
    sys.exit(asyncio.run(stock_players.main()))
