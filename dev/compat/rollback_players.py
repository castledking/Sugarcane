"""Drive IRP's stock force-backup list, preview and restore with two real clients."""
import asyncio
import json
from pathlib import Path
import struct
import sys

import stock_players
from client import var
from trade_players import Trader


async def chest(target, deposit):
    # Place a chest on the block to the east, then transfer the stack between
    # the hotbar (54 onwards in this window) and the first chest slot.
    async def use(y, sequence):
        pos = 12297 << 38 | 8 << 12 | (y & 4095)
        target.send(66, var(0) + struct.pack(">Qbfff??", pos, 1, .5, .875, .5, False, False) + var(sequence))
        await target.writer.drain()
        await asyncio.sleep(.7)

    if deposit:
        await use(-61, 1)
    await use(-60, 2 if deposit else 3)
    if not target.menu or target.slots != 63:
        raise RuntimeError(f"Expected Ender Chest, got {target.windows} and {target.slots} slots")
    for slot in ((55, 0) if deposit else (0, 54)):
        await click(target, slot)
        await asyncio.sleep(.6)
    target.send(19, var(target.menu))
    await target.writer.drain()
    target.menu = 0
    await asyncio.sleep(.7)


async def click(p, slot):
    p.send(18, var(p.menu) + var(p.menu_state) + struct.pack(">hb", slot, 0) + var(0) + bytes(2))
    await p.writer.drain()


async def exercise(server, phase):
    disconnect = phase == "restart" and DISCONNECT
    async def console(command):
        server.stdin.write((command + "\n").encode())
        await server.stdin.drain()
        await asyncio.sleep(.8)

    staff, target = players = [Trader("FieldTest"), Trader("RidgeTest")]
    observations = {"clicks": []}
    try:
        for p in players:
            await p.connect()
            async with asyncio.timeout(20):
                while not p.positions:
                    if p.task.done():
                        raise RuntimeError("Disconnected before spawn")
                    await asyncio.sleep(.1)
        await console("op FieldTest")
        for p, x in zip(players, (4104, 12296)):
            await console(f"minecraft:tp {p.name} {x}.5 -60 8.5")
        await asyncio.sleep(1.5)
        observations["positions"] = [p.positions[-1] for p in players]
        if phase == "first":
            await console("minecraft:clear RidgeTest")
            if ENDER:
                await console("minecraft:give RidgeTest minecraft:ender_chest")
                await console("minecraft:give RidgeTest minecraft:diamond 7")
                await chest(target, True)
            else:
                await console("minecraft:give RidgeTest minecraft:iron_helmet")
                # Use the held helmet through the normal client packet on both servers.
                target.send(67, var(0) + var(1) + struct.pack(">ff", 0, 0))
                await target.writer.drain()
                await asyncio.sleep(.8)
                await console("minecraft:give RidgeTest minecraft:diamond 7")
            await staff.command("irp forcebackup player RidgeTest")
            await asyncio.sleep(2)
            if ENDER:
                await chest(target, False)
            await console("minecraft:clear RidgeTest")
        else:
            await console("minecraft:clear RidgeTest minecraft:diamond 0")
            await console("minecraft:clear RidgeTest minecraft:iron_helmet 0")
            await staff.command("irp restore RidgeTest")
            for index, slot in enumerate((6, 0, 50, 31) if ENDER else (6, 0, 48)):
                if not staff.menu or not staff.slots or len(staff.windows) <= index:
                    break
                if disconnect and slot in (48, 31):
                    target.close()
                    await asyncio.wait_for(asyncio.gather(target.task, return_exceptions=True), timeout=5)
                    await asyncio.sleep(1.5)
                observations["clicks"].append([staff.menu, staff.slots, slot])
                await click(staff, slot)
                await asyncio.sleep(1.8)
            await asyncio.sleep(1.5)
        for p in ([staff] if disconnect else players):
            for item in ("diamond", "iron_helmet"):
                await console(f"minecraft:clear {p.name} minecraft:{item} 0")
        observations["connected"] = [not p.task.done() for p in players]
        observations["windows"] = [p.windows for p in players]
        observations["messages"] = [p.messages for p in players]
        Path(phase + "-rollback.json").write_text(json.dumps(observations, indent=2))
    finally:
        for p in players:
            if hasattr(p, "task") and not p.task.done():
                p.close()
                await asyncio.gather(p.task, return_exceptions=True)
        await asyncio.sleep(1.5)


if __name__ == "__main__":
    DISCONNECT = sys.argv[2] == "--disconnect"
    if DISCONNECT:
        sys.argv.pop(2)
    ENDER = sys.argv[2] == "--ender"
    if ENDER:
        sys.argv.pop(2)
    stock_players.exercise = exercise
    sys.exit(asyncio.run(stock_players.main()))
