"""Two ordinary viewers in distinct regions. Only loopback sockets inside boot.py's network namespace."""
import asyncio
import json
from pathlib import Path
import struct
import sys

from client import take, var
import stock_players

LABELS = ("SugarWest", "SugarEast")
LOCATIONS = (4104.5, 12296.5)


class Viewer(stock_players.Visitor):
    def __init__(self, name):
        super().__init__(name)
        self.entities = {}
        self.markers = {}
        self.events = []
        self.step = "join"

    def observe_play(self, pid, data):
        super().observe_play(pid, data)
        if pid == 1:
            entity, rest = take(data)
            kind, rest = take(rest[16:])
            position = [kind, *struct.unpack_from(">ddd", rest)]
            if kind == 5:  # Both the text and its clickable armor stand.
                if entity in self.entities:
                    raise RuntimeError("Repeated marker spawn")
                self.events.append([self.step, "spawn", entity, position])
            self.entities[entity] = position
        elif pid == 102:
            entity, rest = take(data)
            for label in LABELS:
                if label.encode() in rest:
                    if (label + " " + self.name).encode() not in rest:
                        raise RuntimeError("Viewer received incorrect personalized text")
                    self.markers[entity] = label
                    self.events.append([self.step, "text", label, entity, self.entities.get(entity)])
        elif pid == 79:
            count, rest = take(data)
            for _ in range(count):
                entity, rest = take(rest)
                position = self.entities.pop(entity, None)
                label = self.markers.pop(entity, None)
                if position and position[0] == 5:
                    self.events.append([self.step, "remove", entity, label])


async def exercise(server, phase):
    players = [Viewer("FieldTest"), Viewer("RidgeTest")]
    observations = []
    clicks = []
    ids = []

    async def click(step, targets, kind):
        starts = [len(p.messages) for p in players]
        for p, target in zip(players, targets):
            if kind == "use":
                p.send(26, var(target) + bytes(3))  # main hand, zero hit vector, normal click
            else:
                p.send(1, var(target))  # attack
            await p.writer.drain()
        await asyncio.sleep(.6)
        clicks.append([step, kind, targets, [[s for _, s in p.messages[i:] if "Sugar" in s]
                                             for p, i in zip(players, starts)]])

    async def wait_for(test):
        async with asyncio.timeout(14):
            while not test():
                for p in players:
                    if hasattr(p, "task") and p.task.done():
                        await p.task
                        raise RuntimeError("Viewer disconnected")
                await asyncio.sleep(.1)

    async def move(p, x):
        server.stdin.write(f"minecraft:tp {p.name} {x} -60 8.5\n".encode())
        await server.stdin.drain()
        await wait_for(lambda: p.positions[-1][0] == x)

    try:
        for p in players:
            await p.connect()
            await wait_for(lambda: p.positions)
        for step, coords, expected in [
            ("near", LOCATIONS, LABELS),
            ("away", [x + 96 for x in LOCATIONS], [None, None]),
            ("swap", LOCATIONS[::-1], LABELS[::-1]),
            ("rejoin", LOCATIONS[::-1], LABELS[::-1]),
            ("clear", [x + 96 for x in LOCATIONS[::-1]], [None, None]),
        ]:
            if step == "rejoin":
                # Disconnect while the marker is visible. Reuse the same UUID at the
                # saved location without moving, keeping the other viewer online.
                old = players[0]
                old.close()
                await old.task
                replacement = Viewer(old.name)
                replacement.events = old.events
                replacement.step = players[1].step = step
                players[0] = replacement
                await replacement.connect()
                await wait_for(lambda: replacement.positions)
            else:
                for p, x in zip(players, coords):
                    p.step = step
                    await move(p, x)
            await wait_for(lambda: all(list(p.markers.values()) == ([name] if name else [])
                                       for p, name in zip(players, expected)))
            await asyncio.sleep(1.4)
            observations.append([step, [[p.positions[-1], list(p.markers.values())] for p in players]])
            if expected[0]:
                # Target the separate clickable stand the client can actually hit.
                ids = []
                for p in players:
                    hitbox, = [entity for entity, pos in p.entities.items() if pos[0] == 5 and entity not in p.markers]
                    ids.append(hitbox)
                await click(step, ids[::-1], "foreign")
                await click(step, ids, "attack")
                await click(step, ids, "use")
            else:
                await click(step, ids, "stale")
    finally:
        result = dict(steps=observations, clicks=clicks, events=[p.events for p in players],
                      online=[hasattr(p, "task") and not p.task.done() for p in players])
        Path(phase + "-holograms.json").write_text(json.dumps(result, indent=2))
        for p in players:
            if hasattr(p, "task"):
                p.close()
                await asyncio.gather(p.task, return_exceptions=True)
        await asyncio.sleep(1)


if __name__ == "__main__":
    stock_players.exercise = exercise
    sys.exit(asyncio.run(stock_players.main()))
