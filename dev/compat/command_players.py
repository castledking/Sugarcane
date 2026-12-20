"""Two synthetic clients in the network namespace created by check_commands.py."""
import asyncio
import json
from pathlib import Path
import sys

import stock_players
from stock_players import Visitor


async def exercise(server, phase):
    async def console(command):
        server.stdin.write((command + "\n").encode())
        await server.stdin.drain()
        await asyncio.sleep(1.2)

    left, right = players = [Visitor("FieldTest"), Visitor("RidgeTest")]
    commands = {}
    try:
        for player in players:
            await player.connect()
            async with asyncio.timeout(20):
                while not player.positions:
                    if player.task.done():
                        raise RuntimeError("Disconnected before spawn")
                    await asyncio.sleep(.1)
        await console("op FieldTest")
        await console("minecraft:tp FieldTest 4104.5 -60 8.5")
        await console("minecraft:tp RidgeTest 12296.5 -60 8.5")
        if phase == "restart":
            # Check the untouched item and cleared slot before altering the inventory.
            await console("minecraft:clear RidgeTest minecraft:diamond 0")
            await console("minecraft:clear RidgeTest minecraft:emerald 0")
        for player in players:
            await console("minecraft:clear " + player.name)
            commands[player.name] = await player.command("canetest")
            await console(f"minecraft:clear {player.name} minecraft:diamond 0")
            await console("minecraft:clear " + player.name)
        await console("minecraft:give RidgeTest minecraft:emerald 2")
        for cmd in ("invgive RidgeTest diamond 3", "invclear RidgeTest diamond",
                    "endergive RidgeTest gold_ingot 2", "enderclear RidgeTest gold_ingot",
                    "invsee RidgeTest", "endersee RidgeTest"):
            commands[cmd] = await left.command(cmd)
            if cmd.startswith(("invgive", "invclear")):
                await console("minecraft:clear RidgeTest minecraft:diamond 0")
        await asyncio.sleep(1)
        result = dict(messages=commands, windows=[left.windows, right.windows],
                      positions=[left.positions[-1], right.positions[-1]])
        Path(phase + "-commands.json").write_text(json.dumps(result))
    finally:
        for player in players:
            if hasattr(player, "task"):
                player.close()
                await asyncio.gather(player.task, return_exceptions=True)


if __name__ == "__main__":
    stock_players.exercise = exercise
    sys.exit(asyncio.run(stock_players.main()))
