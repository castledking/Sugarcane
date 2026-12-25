"""Two clients use one plugin the way its players would. Regions are 8,000 blocks apart unless a feature needs both players."""
import asyncio
import json
from pathlib import Path
import struct
import sys
import time

import stock_players
from client import string, take, var
from stock_players import Visitor


class Guest(Visitor):
    menu = menu_state = slots = entity = 0

    def __init__(self, name):
        super().__init__(name)
        self.bars = []
        self.spawned = {}
        self.texts = []
        self.health = []
        self.hurt = []

    def observe_play(self, pid, data):
        super().observe_play(pid, data)
        if pid in (34, 67):  # Disguised and player chat. Visitor already keeps system messages.
            self.messages.append([pid, data.decode("utf-8", "ignore")])
        if pid == 51:
            self.entity, = struct.unpack_from(">i", data)
        elif pid == 61:
            self.menu, _ = take(data)
            self.slots = 0
        elif pid == 18:
            self.menu = 0
        elif pid in (19, 21):
            menu, rest = take(data)
            if self.menu and menu == self.menu:
                self.menu_state, rest = take(rest)
                if pid == 19:
                    self.slots, _ = take(rest)
        elif pid == 90:
            self.bars.append(data.decode("utf-8", "ignore")[-120:])
        elif pid == 1:
            entity, rest = take(data)
            self.spawned[entity], _ = take(rest[16:])
        elif pid == 102:
            self.texts.append(data.decode("utf-8", "ignore"))
        elif pid == 26:
            self.hurt.append(take(data)[0])
        elif pid == 107:
            self.health.append(struct.unpack_from(">f", data)[0])

    def heard(self, text, since=0):
        return sum(text in line for _, line in self.messages[since:])


async def exercise(server, phase):
    plugin, phase = phase.split(":")
    first = phase == "first"
    seen = {}

    async def console(command, wait=.6):
        server.stdin.write((command + "\n").encode())
        await server.stdin.drain()
        await asyncio.sleep(wait)

    async def until(test, seconds=15):
        try:
            async with asyncio.timeout(seconds):
                while not test():
                    await asyncio.sleep(.1)
            return True
        except TimeoutError:
            return False

    async def join(name, x):
        player = Guest(name)
        everyone.append(player)
        await player.connect()
        if not await until(lambda: player.positions or player.task.done(), 20) or player.task.done():
            raise RuntimeError("No spawn")
        if x is not None:
            await arrive(player, x)
        return player

    async def arrive(player, x):
        await console(f"minecraft:tp {player.name} {x}.5 -60 8.5 -90 0", 0)
        if not await until(lambda: abs(player.positions[-1][0] - x) <= 1, 20):
            raise RuntimeError("No teleport")

    async def say(player, text):
        player.send(9, string(text) + struct.pack(">qq", int(time.time() * 1000), 0) + bytes(6))
        await player.writer.drain()
        await asyncio.sleep(1.2)

    async def click(player, slot, wait=1.0):
        if not player.menu:
            return False
        player.send(18, var(player.menu) + var(player.menu_state) + struct.pack(">hb", slot, 0) + var(0) + bytes(2))
        await player.writer.drain()
        await asyncio.sleep(wait)
        return True

    everyone = []
    if plugin == "osNewbie":
        # It treats a second join within 45 seconds of the first one as another new player.
        if first:
            seen["started"] = time.time()
        else:
            await asyncio.sleep(max(0, json.loads(Path("first-flame.json").read_text())["started"] + 60 - time.time()))
    try:
        near = plugin in ("CombatLog", "ChatBubbles", "osNewbie")
        field, ridge = await join("FieldTest", 4104), await join("RidgeTest", 4106 if near else 12296)
        await asyncio.sleep(1)

        if plugin == "Anti-Silverfish-Farm":
            for x in (4104, 12296):
                for kind in ("infested", "healthy"):
                    await console(f"flameprobe silverfish {kind} {x}", 1)
            await console("op FieldTest")
            seen["reload"] = "configuration has been reloaded" in json.dumps(await field.command("asfreload"))

        elif plugin == "Badwords":
            await console("op FieldTest")
            if first:
                seen["added"] = await field.command("bd add zebra")
            start = len(field.messages)
            await say(ridge, "a zebra crossed the river")
            await say(ridge, "a horse crossed the river")
            seen["blocked"] = field.heard("zebra crossed", start)
            seen["allowed"] = field.heard("horse crossed", start)
            if not first:
                await field.command("bd remove zebra")
                start = len(field.messages)
                await say(ridge, "one more zebra crossed over")
                seen["after_remove"] = field.heard("zebra crossed", start)

        elif plugin == "PlayerWarps":
            if first:
                await field.command("pw create maple")
                await ridge.command("pw create cedar")
            await arrive(ridge, 20488)
            await ridge.command("pw tp maple")
            seen["command_teleport"] = await until(lambda: abs(ridge.positions[-1][0] - 4104) <= 1, 8)
            await field.command("pw gui")
            seen["menu"] = field.slots
            await click(field, 0)  # Sorted by name: cedar, maple.
            seen["menu_teleport"] = await until(lambda: abs(field.positions[-1][0] - 12296) <= 1, 9)
            await field.command("pw gui")
            await click(field, 50)
            start, windows = len(field.messages), len(field.windows)
            await say(field, "map")
            seen["search_hidden"] = ridge.heard("> map", 0) == 0
            seen["search_menu"] = await until(lambda: len(field.windows) > windows, 5)
            if first:
                await field.command("pw rename cedar other")
                seen["not_owner"] = field.heard("do not own", start)

        elif plugin == "SetModelData":
            await console("op FieldTest")
            for player in (field, ridge):
                await console(f"minecraft:give {player.name} minecraft:stick")
            before = len(ridge.messages)
            await asyncio.gather(field.command("setmodeldata 77"), ridge.command("setmodeldata 88"))
            seen["refused"] = len(ridge.messages) > before
            for player in (field, ridge):
                await console(f"flameprobe items {player.name} model")

        elif plugin == "BattlePass":
            edge = 1 if first else -1
            await asyncio.gather(field.dig(4104 + edge, 1), ridge.dig(12296 + edge, 1))
            for player in (field, ridge):
                await console(f"minecraft:clear {player.name}")
                await player.command("bp")
                await click(player, 19, 1.5)
                await console(f"flameprobe items {player.name} once", .4)
                await click(player, 19, 1.5)
                await console(f"flameprobe items {player.name} twice", .4)
                seen[player.name] = dict(windows=len(player.windows), slots=player.slots,
                                         claimed=player.heard("Claimed reward"), already=player.heard("already claimed"),
                                         quest=player.heard("Quest Completed"))

        elif plugin == "CombatLog":
            for player in (field, ridge):
                await console(f"minecraft:effect give {player.name} minecraft:instant_health 1 3 true", .3)
            field.send(1, var(ridge.entity))
            await field.writer.drain()
            await asyncio.sleep(2.5)
            seen["hurt"] = len(ridge.health)
            seen["timers"] = [len(field.bars), len(ridge.bars)]
            # The victim's timer has to follow them into another region.
            await arrive(ridge, 20488)
            count = len(ridge.bars)
            await asyncio.sleep(3)
            seen["timer_followed"] = len(ridge.bars) > count
            ridge.close()
            await asyncio.gather(ridge.task, return_exceptions=True)
            await asyncio.sleep(2)
            await console("flameprobe broadcast FieldTest maple")
            seen["control"] = field.heard("CONTROL maple")
            seen["broadcast"] = field.heard("RidgeTest has combat logged")
            seen["punished"] = field.heard("LOGOUT RidgeTest")
            await asyncio.sleep(14)
            count = len(field.bars)
            await asyncio.sleep(3)
            seen["timer_ended"] = len(field.bars) == count
            # The first boot runs commands on logout. The second one kills the player instead.
            ridge = await join("RidgeTest", 12296 if first else None)
            seen["dead"] = await until(lambda: 0 in ridge.health, 3)

        elif plugin == "ChatBubbles":
            far = await join("Sched0", 12296)
            # The default config needs permissions. The hologram plugin's own hologram shows whose fault a missing bubble is.
            for player in (field, ridge, far):
                await console("op " + player.name, .3)
            await field.command("dh h create lab" + phase + " control sign")
            await asyncio.sleep(2)
            seen["control"] = [sum("control sign" in t for t in p.texts) for p in (field, ridge, far)]
            await say(field, "maple forest at dusk")
            await asyncio.sleep(2)
            seen["bubble"] = [sum("maple forest" in t for t in p.texts) for p in (field, ridge, far)]
            await say(far, "clouds above the hills")
            await asyncio.sleep(2)
            seen["distant"] = [sum("clouds above" in t for t in p.texts) for p in (field, ridge, far)]
            await asyncio.sleep(6)

        elif plugin == "osNewbie":
            async def attack():
                before = field.hurt.count(ridge.entity)
                field.send(1, var(ridge.entity))
                await field.writer.drain()
                await asyncio.sleep(1.5)
                return field.hurt.count(ridge.entity) - before

            async def fall(player):
                before = player.hurt.count(player.entity)
                await console(f"minecraft:damage {player.name} 1 minecraft:fall", 1.5)
                return player.hurt.count(player.entity) - before

            async def give_up(player):
                await player.command("osnewbie disable")
                await player.command("osnewbie disable")

            await asyncio.sleep(2)
            seen["timers"] = [bool(p.heard("remaining protection time")) for p in (field, ridge)]
            seen["shielded_attack"] = await attack()
            if first:
                seen["shielded_fall"] = await fall(ridge)
                await give_up(ridge)
                seen["shielded_attacker"] = await attack()
                await give_up(field)
                seen["open_attack"] = await attack()
                # The console renews protection for a player in another region. It has to last into the next boot.
                await arrive(ridge, 20488)
                seen["open_fall"] = await fall(ridge)
                await console("osnewbie give RidgeTest 10m", 1)
                seen["renewed_fall"] = await fall(ridge)
                await asyncio.sleep(1)
            else:
                seen["shielded_fall"] = await fall(ridge)
                await console("osnewbie disableplayer RidgeTest", 1)
                seen["open_attack"] = await attack()

        elif plugin == "PlayerAuctions":
            for player in (field, ridge):
                await console(f"minecraft:clear {player.name}")
            await console("minecraft:give FieldTest minecraft:diamond 3")
            await field.command("ah sell 25")
            await asyncio.sleep(1)
            await console("flameprobe items FieldTest listed")
            await ridge.command("ah")
            await until(lambda: ridge.slots, 5)
            seen["market"] = ridge.slots
            await click(ridge, 10, 4)
            await console("flameprobe items RidgeTest bought")
            await console("flameprobe money bought")
            await field.command("ah")
            await until(lambda: field.slots, 5)
            seen["seller_market"] = field.slots
            windows = len(field.windows)
            await click(field, 51, 2)
            seen["mailbox"] = len(field.windows) > windows
            await click(field, 10, 3)
            await console("flameprobe money claimed")

        else:
            raise ValueError(plugin)
        seen["connected"] = [not p.task.done() for p in (field, ridge)]
        seen["chat"] = {p.name: [text for _, text in p.messages][-40:] for p in everyone}
        Path(phase + "-flame.json").write_text(json.dumps(seen, indent=2))
    finally:
        for player in everyone:
            if hasattr(player, "task") and not player.closed:
                player.close()
                await asyncio.gather(player.task, return_exceptions=True)
        await asyncio.sleep(1)


if __name__ == "__main__":
    stock_players.exercise = exercise
    sys.exit(asyncio.run(stock_players.main()))
