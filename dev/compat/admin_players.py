"""An admin uses /sugarcane from the console, from chat and from its menu while a second player watches."""
import asyncio
import json
from pathlib import Path
import re
import struct
import sys

import stock_players
from client import string, var
from flame_players import Guest

MENU = re.compile(rb"sugarcane menu[ -~]*")


class Admin(Guest):
    def __init__(self, name):
        super().__init__(name)
        self.menus = []

    def observe_play(self, pid, data):
        super().observe_play(pid, data)
        found = [line.decode() for line in MENU.findall(data)]
        # The command list also names the command, but never with a settings file behind it.
        if found and any(line.startswith("sugarcane menu ") for line in found):
            self.menus.append([pid, found, data.decode("utf-8", "ignore")])


async def exercise(server, phase):
    async def console(command, wait=.5):
        server.stdin.write((command + "\n").encode())
        await server.stdin.drain()
        await asyncio.sleep(wait)

    everyone = []
    notes = {}

    async def join(name, x):
        player = Admin(name)
        everyone.append(player)
        await player.connect()
        async with asyncio.timeout(20):
            while not player.positions:
                await asyncio.sleep(.1)
        await console(f"minecraft:tp {name} {x}.5 -60 8.5 -90 0", 0)
        async with asyncio.timeout(20):
            while abs(player.positions[-1][0] - x) > 1:
                await asyncio.sleep(.1)
        return player

    async def barrel(player):
        """Slots in the barrel's window, including the 36 that belong to the player."""
        player.slots = 0
        player.send(66, var(0) + struct.pack(">Q", 4106 << 38 | 8 << 12 | -60 & 0xfff) + var(1)
                    + struct.pack(">fff", .5, 1, .5) + bytes(2) + var(1))
        await player.writer.drain()
        await asyncio.sleep(1.2)
        slots = player.slots
        if player.menu:
            player.send(19, var(player.menu))
            await player.writer.drain()
            player.menu = 0
        return slots

    async def menu(player, command):
        before = len(player.menus)
        await player.command(command)
        async with asyncio.timeout(8):
            while len(player.menus) == before:
                await asyncio.sleep(.05)
        return player.menus[-1]

    try:
        field, ridge = await join("FieldTest", 4104), await join("RidgeTest", 12296)
        await console("op FieldTest")
        if phase == "first":
            await console("deop RidgeTest")
            await console("setblock 4106 -60 8 minecraft:barrel")
            await console("minecraft:execute in minecraft:overworld run item replace block 4106 -60 8 container.26 with minecraft:diamond 3")
        notes["barrel"] = [await barrel(field)]
        for part in ("", " status", " regions", " regions minecraft:overworld", " network", " doctor", " doctor export"):
            await console("sugarcane" + part)
        await console("sugarcane get paper proxies.velocity.secret")
        await console("sugarcane get worlds no.such-setting")

        if phase == "first":
            await console("sugarcane menu")
            for line in ("server networking.filter-velocity-packet on", "server networking.filter-velocity-packet maybe",
                         "server region-scheduler.overloaded-log-millis -5", "server region-scheduler.guard-severity NOPE",
                         "server server-mod-name two words", "server server-mod-name Canefield", "paper proxies.velocity.secret hunter2",
                         "paper misc.max-joins-per-tick 7", "paper-worlds entities.behavior.baby-zombie-movement-modifier abc",
                         "paper-worlds sugarcane.villagers.search-radius.acquire-poi 32", "nothing here 1",
                         "server purpur-containers.barrel-rows 6"):
                await console("sugarcane set " + line, .9)
            # The barrel is loaded, so its size must not change under it.
            notes["barrel"].append(await barrel(field))
            await console("sugarcane reload", 2)
            await console("canvas reload", 1.5)
            notes["barrel"].append(await barrel(field))

            # The menu only offers commands. Follow them the way its buttons would.
            pages = [await menu(field, "sugarcane menu"), await menu(field, "sugarcane menu worlds"),
                     await menu(field, "sugarcane menu worlds combat"),
                     await menu(field, "sugarcane menu worlds disable-criterion-trigger"),
                     await menu(field, "sugarcane menu set worlds disable-criterion-trigger true"),
                     await menu(field, "sugarcane menu server region-scheduler.overloaded-log-millis"),
                     await menu(field, "sugarcane menu set server region-scheduler.overloaded-log-millis 0"),
                     await menu(field, "sugarcane menu paper proxies.velocity.secret")]
            notes["menus"] = [[pid, commands, len(text), "hunter2" in text] for pid, commands, text in pages]

            # Someone without permission gets nothing.
            shown = len(ridge.menus)
            for command in ("sugarcane menu", "sugarcane set worlds cactus-check-survival-before-growth true", "sugarcane doctor"):
                await ridge.command(command)
            notes["refused"] = [len(ridge.menus) - shown, ridge.heard("Worth a look")]

            # Two admins in different regions save different settings at the same moment.
            await console("op RidgeTest")
            await asyncio.gather(field.command("sugarcane set worlds disable-snow-light-checks true"),
                                 ridge.command("sugarcane set worlds disable-grass-light-checks true"))
            await asyncio.sleep(1.5)
            await console("sugarcane doctor clear")
            await console("sugarcane find light-checks")
        else:
            for name in ("server networking.filter-velocity-packet", "worlds disable-snow-light-checks", "worlds disable-grass-light-checks",
                         "worlds disable-criterion-trigger", "paper misc.max-joins-per-tick",
                         "paper-worlds sugarcane.villagers.search-radius.acquire-poi"):
                await console("sugarcane get " + name)
        notes["connected"] = [not player.task.done() for player in everyone]
        Path(phase + "-admin.json").write_text(json.dumps(notes))
    finally:
        for player in everyone:
            player.close()
            await asyncio.gather(player.task, return_exceptions=True)


stock_players.exercise = exercise
if __name__ == "__main__":
    sys.exit(asyncio.run(stock_players.main()))
