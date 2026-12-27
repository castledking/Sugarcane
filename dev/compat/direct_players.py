"""Two distant clients, the console, RCON and a command block run commands added straight to the command map."""
import asyncio
import json
from pathlib import Path
import struct
import sys

import stock_players
from stock_players import Visitor


async def remote(command):
    """One authenticated RCON command. The password only exists in this disposable server."""
    reader, writer = await asyncio.open_connection("127.0.0.1", 25575)

    async def ask(ident, kind, text):
        body = struct.pack("<ii", ident, kind) + text.encode() + b"\0\0"
        writer.write(struct.pack("<i", len(body)) + body)
        await writer.drain()
        size, = struct.unpack("<i", await reader.readexactly(4))
        return struct.unpack("<ii", (await reader.readexactly(size))[:8])

    try:
        async with asyncio.timeout(10):
            if (await ask(1, 3, "lab-only"))[0] != 1:
                raise RuntimeError("RCON login failed")
            if (await ask(2, 2, command))[0] != 2:
                raise RuntimeError("RCON command failed")
    finally:
        writer.close()


async def exercise(server, phase):
    async def console(command, wait=.6):
        server.stdin.write((command + "\n").encode())
        await server.stdin.drain()
        await asyncio.sleep(wait)

    async def arrive(player, x):
        await console(f"minecraft:tp {player.name} {x}.5 -60 8.5", 0)
        async with asyncio.timeout(20):
            while not player.positions or abs(player.positions[-1][0] - x) > 1:
                await asyncio.sleep(.1)

    everyone = []

    async def join(name, x):
        player = Visitor(name)
        everyone.append(player)
        await player.connect()
        async with asyncio.timeout(20):
            while not player.positions:
                await asyncio.sleep(.1)
        await arrive(player, x)
        return player

    try:
        field, ridge = await join("FieldTest", 4104), await join("RidgeTest", 12296)
        await asyncio.sleep(1)
        await asyncio.gather(*(p.command("directprobe") for p in (field, ridge)))
        await console("directprobe")
        await console("directprobe forward")
        await remote("directprobe")
        await field.command("nativedirect")
        await field.command("borrowprobe")
        await field.command("directprobe nested")
        await field.command("directprobe other")

        # Canvas never runs a command block. Hand the same sender to the dispatcher on the block's own region.
        await console('minecraft:execute in minecraft:overworld run setblock 4107 -60 8 '
                      'minecraft:repeating_command_block{Command:"directprobe",auto:1b}', 1.5)
        await console("directprobe block 4107 -60 8", 1)

        # The delayed callback has to follow its player out of the region where the command ran.
        field.send(7, bytes([len("directprobe move")]) + b"directprobe move")
        await field.writer.drain()
        await asyncio.sleep(.6)
        await arrive(field, 20488)
        await asyncio.sleep(5)

        # Pending work must end with its player, and rejoining must not bring it back.
        await ridge.command("directprobe leave")
        ridge.close()
        await asyncio.gather(ridge.task, return_exceptions=True)
        await asyncio.sleep(1)
        again = await join("RidgeTest", 12296)
        await asyncio.sleep(3.5)
        await console("directprobe left")
        Path(phase + "-direct.json").write_text(json.dumps([
            dict(position=p.positions[-1], connected=not p.task.done()) for p in (field, again)]))
    finally:
        for player in everyone:
            if hasattr(player, "task"):
                player.close()
                await asyncio.gather(player.task, return_exceptions=True)
        await asyncio.sleep(1)


if __name__ == "__main__":
    stock_players.exercise = exercise
    sys.exit(asyncio.run(stock_players.main()))
