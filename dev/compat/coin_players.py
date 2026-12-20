"""Two non-operator players in distant regions on a private flat world."""
import asyncio
import json
from pathlib import Path
import sys
import sqlite3

import stock_players


class Player(stock_players.Visitor):
    def __init__(self, name):
        super().__init__(name)
        self.chat = []

    def observe_play(self, pid, data):
        super().observe_play(pid, data)
        if pid == 125 and len(data) < 8192:
            self.chat.append(data.hex())


async def exercise(server, phase):
    payer, subject = players = [Player(name) for name in ("FieldTest", "RidgeTest")]
    steps = {}

    async def console(command):
        server.stdin.write((command + "\n").encode())
        await server.stdin.drain()
        await asyncio.sleep(.8)

    async def command(key, player, line):
        before = [(len(p.messages), len(p.chat)) for p in players]
        await player.command(line)
        steps[key] = {p.name: dict(messages=[msg for _, msg in p.messages[m:]], chat=p.chat[c:])
                      for p, (m, c) in zip(players, before)}

    async def balances(key):
        print("BALANCES", key, flush=True)
        for player in players:
            await command(key + "-" + player.name, player, "coins balance")

    try:
        await asyncio.sleep(2)
        for player, x in zip(players, (4104, 12296)):
            await player.connect()
            async with asyncio.timeout(20):
                while not player.positions:
                    if player.task.done():
                        raise RuntimeError("Disconnected before spawn")
                    await asyncio.sleep(.1)
            await console(f"minecraft:tp {player.name} {x}.5 -60 8.5")
        await asyncio.sleep(1)
        if phase == "first":
            await console("coins give FieldTest 75")
            await balances("funded")
            await command("overdraft", payer, "coins pay RidgeTest 1000")
            await balances("after-rejection")
            await command("transfer", payer, "coins pay RidgeTest 19")
            await balances("paid")
        else:
            await balances("persisted")
            await command("reverse", subject, "coins pay FieldTest 7")
            await balances("returned")
        clients = [dict(name=p.name, position=p.positions[-1], connected=not p.task.done(), windows=p.windows) for p in players]
        Path(phase + "-coins.json").write_text(json.dumps(dict(clients=clients, steps=steps), indent=2))
    finally:
        for player in players:
            if hasattr(player, "task"):
                player.close()
                await asyncio.gather(player.task, return_exceptions=True)
        await asyncio.sleep(1)


if __name__ == "__main__":
    stock_players.exercise = exercise
    result = asyncio.run(stock_players.main())
    if result == 0:
        # Only inspect the native SQLite rows once the JVM has stopped.
        with sqlite3.connect('file:plugins/CoinsEngine/data.db?mode=ro', uri=True) as db:
            rows = db.execute('SELECT name, coins, money FROM coinsengine_users ORDER BY name').fetchall()
        Path(sys.argv[1] + '-balances.json').write_text(json.dumps(rows, indent=2))
    sys.exit(result)
