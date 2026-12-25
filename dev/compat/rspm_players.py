"""Two distant clients receive, reject and re-request ResourcePackManager's self-hosted pack."""
import asyncio
import hashlib
import json
from pathlib import Path
import sys
import urllib.request
import uuid

import stock_players
from client import take, var
from stock_players import Visitor

LOADED, FAILED, ACCEPTED, DOWNLOADED = 0, 2, 3, 4


class PackClient(Visitor):
    def __init__(self, name):
        super().__init__(name)
        self.sends = []
        self.reject = 0
        self.jobs = set()

    def observe_play(self, pid, data):
        super().observe_play(pid, data)
        if pid == 83:
            key, rest = data[:16], data[16:]
            size, rest = take(rest)
            url, rest = rest[:size].decode(), rest[size:]
            size, rest = take(rest)
            digest = rest[:size].decode()
            record = dict(id=str(uuid.UUID(bytes=key)), url=url, sha1=digest, at=asyncio.get_running_loop().time())
            self.sends.append(record)
            job = asyncio.create_task(self.answer(key, record))
            self.jobs.add(job)
            job.add_done_callback(self.jobs.discard)

    async def answer(self, key, record):
        self.send(50, key + var(ACCEPTED))
        if self.reject:
            self.reject -= 1
            record["result"] = "rejected"
            self.send(50, key + var(FAILED))
        else:
            body = await asyncio.to_thread(lambda: urllib.request.urlopen(record["url"], timeout=10).read())
            record["result"] = "loaded"
            record["match"] = hashlib.sha1(body).hexdigest() == record["sha1"]
            self.send(50, key + var(DOWNLOADED))
            self.send(50, key + var(LOADED))
        await self.writer.drain()


async def exercise(server, phase):
    async def console(command, wait=.6):
        server.stdin.write((command + "\n").encode())
        await server.stdin.drain()
        await asyncio.sleep(wait)

    async def until(ready, limit, what):
        try:
            async with asyncio.timeout(limit):
                while not ready():
                    await asyncio.sleep(.1)
        except TimeoutError:
            raise RuntimeError("Timed out waiting for " + what) from None

    everyone = []

    async def join(name, x):
        player = PackClient(name)
        everyone.append(player)
        await player.connect()
        await until(lambda: player.positions, 20, name + " to spawn")
        await console(f"minecraft:tp {name} {x}.5 -60 8.5")
        return player

    def loaded(player):
        return [s for s in player.sends if s.get("result") == "loaded"]

    steps = {}
    try:
        a, b = await join("FieldTest", 4104), await join("RidgeTest", 12296)
        # The first boot mixes from scratch. The join send or the broadcast must reach both regions.
        await until(lambda: loaded(a) and loaded(b), 60, "the first pack")
        await asyncio.sleep(3)
        steps["join"] = [len(a.sends), len(b.sends)]

        before = len(a.sends), len(b.sends)
        await console("rspm reload")
        await until(lambda: len(a.sends) > before[0] and len(b.sends) > before[1], 40, "the console reload")
        await asyncio.sleep(8)
        steps["console_reload"] = [len(a.sends) - before[0], len(b.sends) - before[1]]

        # The same command from a player's region must still finish on the global tick.
        before = len(a.sends), len(b.sends)
        await console("minecraft:op FieldTest")
        await a.command("rspm reload")
        await until(lambda: len(a.sends) > before[0] and len(b.sends) > before[1], 40, "the player reload")
        await asyncio.sleep(8)
        steps["player_reload"] = [len(a.sends) - before[0], len(b.sends) - before[1]]
        await console("minecraft:deop FieldTest")

        # A failed download is retried on the same player only.
        b.close()
        await asyncio.gather(b.task, return_exceptions=True)
        await asyncio.sleep(1)
        before = len(a.sends)
        b2 = PackClient("RidgeTest")
        b2.reject = 1
        everyone.append(b2)
        await b2.connect()
        await until(lambda: loaded(b2), 30, "the retry after a failed download")
        await asyncio.sleep(3)
        steps["rejoin"] = [s["result"] for s in b2.sends]
        steps["bystander"] = len(a.sends) - before
        await console("rspm status", 1)
        # Its upload cannot leave this namespace. The result message must still come back from the async task.
        await console("logify", 3)
        Path(phase + "-rspm.json").write_text(json.dumps(dict(
            steps=steps, connected=[not a.task.done(), not b2.task.done()],
            sends={"FieldTest": a.sends, "RidgeTest": b.sends + b2.sends},
            positions=[a.positions[-1], b.positions[-1]]), indent=2))
    finally:
        for player in everyone:
            if hasattr(player, "task"):
                player.close()
                await asyncio.gather(player.task, *player.jobs, return_exceptions=True)
        await asyncio.sleep(1)


if __name__ == "__main__":
    stock_players.exercise = exercise
    sys.exit(asyncio.run(stock_players.main()))
