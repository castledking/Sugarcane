"""Players walk, hide, teleport and change worlds. One of them compares every dot on the locator bar with the truth."""
import asyncio
import json
import math
import os
from pathlib import Path
import struct
import sys
import uuid

import stock_players
from client import java_uuid, take, var
from stock_players import Visitor

KINDS = ("empty", "block", "chunk", "angle")


def signed(data):
    value, rest = take(data)
    return value - (1 << 32) if value >> 31 else value, rest


class Walker(Visitor):
    protocol = int(os.environ["LOCATOR_PROTOCOL"])
    # 26.4 added one packet near the start of the list, so every later number moved up
    play_ids = {n: n + (n > 1) for n in range(144)} if protocol == 777 else None

    def __init__(self, name):
        super().__init__(name)
        self.id = java_uuid(("OfflinePlayer:" + name).encode())
        self.dots, self.sent, self.faults = {}, {}, []
        self.seen, self.numbers = set(), {}
        self.at, self.goal, self.speed, self.sneaking = None, None, .2, False
        self.world, self.arriving = None, False

    def observe_play(self, pid, data):
        super().observe_play(pid, data)
        if pid == 142:
            self.waypoint(data)
        elif pid == 1:
            number, rest = take(data)
            self.numbers[number] = uuid.UUID(bytes=rest[:16])
            self.seen.add(self.numbers[number])
        elif pid == 79:
            count, rest = take(data)
            for _ in range(count):
                number, rest = take(rest)
                self.seen.discard(self.numbers.pop(number, None))
        elif pid == 85:  # The client forgets the entities of the old world, but keeps its locator bar.
            self.seen.clear()
            self.numbers.clear()
            self.world, self.arriving = take(data)[0], True
        elif pid == 74:
            self.at = list(struct.unpack_from(">ddd", take(data)[1]))
            self.goal = None

    def waypoint(self, data):
        operation, rest = take(data)
        if rest[0] != 1:
            raise ValueError("Unexpected waypoint name")
        who, rest = uuid.UUID(bytes=rest[1:17]), rest[17:]
        size, rest = take(rest)
        rest = rest[size:]
        rest = rest[4:] if rest[0] else rest[1:]
        kind, rest = take(rest)
        kind, value = KINDS[kind], None
        if kind == "block":
            x, rest = signed(rest)
            y, rest = signed(rest)
            z, rest = signed(rest)
            value = x, y, z
        elif kind == "chunk":
            x, rest = signed(rest)
            z, rest = signed(rest)
            value = x, z
        elif kind == "angle":
            value, = struct.unpack(">f", rest)
        self.sent[who] = self.sent.get(who, 0) + 1
        if operation == 1:
            self.dots.pop(who, None)
        else:
            if operation == 2 and self.dots.get(who, "x")[0] != kind:
                self.faults.append(f"update of a missing dot or another kind: {kind}")
            self.dots[who] = kind, value

    async def live(self):
        """Send what a game client sends: one position per tick while moving, one per second otherwise."""
        for tick in range(1 << 30):
            await asyncio.sleep(.05)
            if self.at is None:
                continue
            if self.arriving:
                self.arriving = False
                self.send(44)
            moving = self.goal is not None
            if moving:
                dx, dz = self.goal[0] - self.at[0], self.goal[1] - self.at[2]
                left = math.hypot(dx, dz)
                step = min(1, self.speed / left) if left else 0
                self.at[0] += dx * step
                self.at[2] += dz * step
                if step in (0, 1):
                    self.goal = None
            if moving or tick % 20 == 0:
                self.send(30, struct.pack(">dddB", *self.at, 1))
            self.send(13)
            await self.writer.drain()

    def sneak(self, yes):
        self.sneaking = yes
        self.send(43, bytes([32 if yes else 0]))

    def error(self, other):
        """How far the dot of another player is from where that player is. None without a dot."""
        dot = self.dots.get(other.id)
        if dot is None:
            return None
        kind, value = dot
        block = [math.floor(v) for v in other.at]
        if kind == "block":
            return sum(abs(a - b) for a, b in zip(block, value))
        if kind == "chunk":
            return max(abs((block[0] >> 4) - value[0]), abs((block[2] >> 4) - value[1]))
        want = math.atan2(self.at[0] - other.at[0], -(self.at[2] - other.at[2]))
        return abs((value - want + math.pi) % (2 * math.pi) - math.pi)

    def kind(self, other):
        return self.dots.get(other.id, ("none",))[0]


async def exercise(server, phase):
    notes, everyone = {}, []

    async def console(command, wait=.3):
        server.stdin.write((command + "\n").encode())
        await server.stdin.drain()
        await asyncio.sleep(wait)

    async def until(test, seconds=5):
        """Seconds until something is true, or None."""
        clock = asyncio.get_running_loop().time
        start = clock()
        while not test():
            if clock() - start > seconds:
                return None
            await asyncio.sleep(.02)
        return round(clock() - start, 2)

    async def join(name, x=None, z=8.5):
        player = Walker(name)
        everyone.append(player)
        await player.connect()
        if await until(lambda: player.at or player.task.done(), 20) is None or player.task.done():
            raise RuntimeError("No spawn")
        player.live_task = asyncio.create_task(player.live())
        if x is not None:
            await go(player, x, z)
        return player

    async def go(player, x, z=8.5, world="NORMAL", y=-60):
        count = len(player.positions)
        await console(f"locatorprobe go {player.name} {world} {x} {y} {z}", 0)
        if await until(lambda: len(player.positions) > count and abs(player.positions[-1][0] - x) < 1, 20) is None:
            raise RuntimeError("No teleport")

    async def walk(eye, player, x, z=8.5):
        """Walk there and report the largest error on the way, the packets this took, and the error a second later."""
        count, worst = eye.sent.get(player.id, 0), 0
        kinds = set()
        player.goal = x, z
        while player.goal:
            await asyncio.sleep(.02)
            worst = max(worst, 999 if eye.error(player) is None else eye.error(player))
            kinds.add(eye.kind(player))
        await asyncio.sleep(1)
        return dict(worst=round(worst, 4), packets=eye.sent.get(player.id, 0) - count, rest=round(eye.error(player), 4),
                    kinds=sorted(kinds), seen=player.id in eye.seen)

    async def leave(player):
        player.live_task.cancel()
        player.close()
        await asyncio.gather(player.task, player.live_task, return_exceptions=True)

    try:
        eye, other = await join("FieldTest", 4104.5), await join("RidgeTest", 4107.5)
        await asyncio.sleep(1)
        if phase == "first":
            notes["near"] = [await walk(eye, other, 4117.5), await walk(eye, other, 4107.5)]
            await go(other, 4124.5)
            await asyncio.sleep(1)
            notes["unseen"] = await walk(eye, other, 4134.5)
            await go(other, 4304.5)
            await asyncio.sleep(1)
            notes["chunks"] = await walk(eye, other, 4324.5)
            await go(other, 4604.5)
            await asyncio.sleep(1)
            notes["angle"] = await walk(eye, other, 4604.5, 38.5)
            eye.goal = 4104.5, 38.5  # Only the watching player moves
            worst = 0
            while eye.goal:
                await asyncio.sleep(.02)
                worst = max(worst, eye.error(other))
            await asyncio.sleep(1)
            notes["angle_eye"] = dict(worst=round(worst, 4), rest=round(eye.error(other), 4), kind=eye.kind(other))
            await go(other, 12296.5)
            await asyncio.sleep(1)
            notes["region"] = await walk(eye, other, 12296.5, 28.5)
            await go(other, 4110.5, 38.5)
            notes["back"] = await until(lambda: eye.kind(other) == "block" and eye.error(other) == 0)

            other.sneak(True)
            notes["sneak"] = await until(lambda: eye.kind(other) == "none")
            other.goal = 4113.5, 38.5
            await asyncio.sleep(1.5)
            notes["sneak_stays"] = eye.kind(other)
            other.sneak(False)
            notes["stand"] = await until(lambda: eye.error(other) == 0)

            await console("locatorprobe hide FieldTest RidgeTest", 0)
            notes["hide"] = await until(lambda: eye.kind(other) == "none")
            await console("locatorprobe show FieldTest RidgeTest", 0)
            notes["show"] = await until(lambda: eye.error(other) == 0)

            await console("minecraft:gamerule minecraft:locator_bar false", 0)
            notes["rule_off"] = await until(lambda: not eye.dots and not other.dots)
            other.goal = 4116.5, 38.5
            await asyncio.sleep(1.5)
            notes["rule_stays"] = len(eye.dots) + len(other.dots)
            await console("minecraft:gamerule minecraft:locator_bar true", 0)
            notes["rule_on"] = await until(lambda: eye.error(other) == 0 and other.error(eye) == 0)

            await console("locatorprobe pig x NORMAL 4100.5 -60 38.5", 1)
            pig = next((who for who in eye.dots if who != other.id), None)
            for _ in range(4):
                await console("locatorprobe step", .3)
            notes["pig"] = eye.dots.get(pig)
            count = eye.sent.get(pig, 0)
            await asyncio.sleep(1)
            notes["pig_idle"] = eye.sent.get(pig, 0) - count

            await leave(other)
            notes["quit"] = await until(lambda: eye.kind(other) == "none")
            again = await join("RidgeTest")
            notes["join"] = await until(lambda: eye.error(again) is not None and again.error(eye) is not None)
            count = eye.sent[again.id]
            await asyncio.sleep(2)
            notes["idle"] = eye.sent[again.id] - count
            notes["faults"] = eye.faults + other.faults + again.faults
        else:
            await go(other, 8, 8, "NETHER", 128)
            notes["other_world"] = await until(lambda: eye.kind(other) == "none")
            await go(other, 4110.5)
            notes["returned"] = await until(lambda: eye.error(other) == 0)
            # Runners in other regions of the Nether keep sending updates to whoever is there
            runners = [await join(f"Sched{i}") for i in range(6)]
            for i, runner in enumerate(runners):
                await go(runner, 8000.5 * (i + 1), 8.5, "NETHER", 128)
                runner.speed = .28
            await asyncio.sleep(2)

            async def run(runner, x):
                for lap in range(1 << 30):
                    runner.goal = x + (12 if lap % 2 == 0 else 0), 8.5
                    while runner.goal:
                        await asyncio.sleep(.05)

            laps = [asyncio.create_task(run(runner, runner.at[0])) for runner in runners]
            stale = rounds = 0
            for _ in range(8):
                x, y, z = eye.positions[-1]
                await console("locatorprobe bounce FieldTest NETHER 8 128 8 5", 0)
                if await until(lambda: eye.positions[-1] == (x, y, z + 1), 30) is None:
                    raise RuntimeError("Did not come back")
                await asyncio.sleep(.6)
                rounds += 1
                left = [runner.name for runner in runners if runner.id in eye.dots]
                stale += bool(left)
                if left:  # The dots stay until the player reconnects
                    notes["left_over"] = left
                    break
            for lap in laps:
                lap.cancel()
            await asyncio.gather(*laps, return_exceptions=True)
            notes["stale"], notes["rounds"] = stale, rounds
            notes["after"] = eye.error(other)
            await go(eye, 8, 8, "NETHER", 128)
            notes["nether"] = await until(lambda: sorted(eye.dots) == sorted(r.id for r in runners))
            notes["nether_error"] = max((eye.error(r) or 0 for r in runners), default=None)
            notes["faults"] = eye.faults + other.faults
        notes["connected"] = not any(p.task.done() for p in everyone if not p.closed)
        Path(phase + "-locator.json").write_text(json.dumps(notes))
        print("LOCATOR " + json.dumps(notes), flush=True)
    finally:
        for player in everyone:
            if hasattr(player, "live_task"):
                await leave(player)
        await asyncio.sleep(1)


if __name__ == "__main__":
    stock_players.exercise = exercise
    sys.exit(asyncio.run(stock_players.main()))
