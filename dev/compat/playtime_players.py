"""Query personal playtime twice, attempt unauthorized remote lookups and reconnect after restart."""
import asyncio
import json
from pathlib import Path
import re
import sys

import stock_players


class Visitor(stock_players.Visitor):
    def observe_play(self, pid, data):
        if pid == 125 and len(data) < 8192:
            # Preserve short duration fields such as '5s'.
            text = " ".join(s.decode() for s in re.findall(rb"[ -~]{2,}", data))
            self.messages.append([pid, text[:600]])
        else:
            super().observe_play(pid, data)


async def exercise(server, phase):
    players = [Visitor(name) for name in ("FieldTest", "RidgeTest")]
    sample = {p.name: {} for p in players}

    async def console(cmd):
        server.stdin.write((cmd + "\n").encode())
        await server.stdin.drain()
        await asyncio.sleep(.7)

    async def command(key, commands):
        replies = await asyncio.gather(*(p.command(cmd) for p, cmd in zip(players, commands)))
        for p, reply in zip(players, replies):
            sample[p.name][key] = reply

    try:
        for p, x in zip(players, (4104.5, 12296.5)):
            await p.connect()
            async with asyncio.timeout(20):
                while not p.positions:
                    await asyncio.sleep(.1)
            if phase == "first":
                await console(f"minecraft:tp {p.name} {x} -60 8.5")
            async with asyncio.timeout(20):
                while abs(p.positions[-1][0] - x) > .05:
                    await asyncio.sleep(.1)
            await console(f"minecraft:data get entity {p.name} Pos")
        await asyncio.sleep(2)
        await command("before", ["playtime"] * 2)
        await command("remote", ["playtime " + p.name for p in reversed(players)])
        await command("top", ["pttop"] * 2)
        await asyncio.sleep(1)
        await command("after", ["playtime"] * 2)
        for p in players:
            sample[p.name].update(connected=not p.task.done(), positions=p.positions, windows=p.windows)
        Path(phase + "-playtime.json").write_text(json.dumps(sample, indent=2) + "\n")
    finally:
        for p in players:
            if hasattr(p, "task"):
                p.close()
                await asyncio.gather(p.task, return_exceptions=True)
        await asyncio.sleep(2)


if __name__ == "__main__":
    stock_players.exercise = exercise
    sys.exit(asyncio.run(stock_players.main()))
