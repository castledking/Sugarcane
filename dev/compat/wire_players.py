"""Loopback protocol 776, 777, and 779 clients with different packet IDs."""
import asyncio
import json
from pathlib import Path
import sys

from client import string
import stock_players
from stock_players import Visitor


class WireClient(Visitor):
    def __init__(self, name, protocol):
        super().__init__(name)
        self.protocol = protocol
        self.responses = []
        if protocol == 779:
            return
        if protocol == 776:
            # 26.3 introduced POST_EFFECTS at configuration packet 10.
            self.config_ids = {n: n + 1 for n in range(10, 20)}
        # IDs from ViaVersion 5.12.3-SNAPSHOT ClientboundPackets26_1 (also 26.2)
        # and ClientboundPackets26_3, translated to the client.py dispatch cases.
        self.play_ids = {11: 12, 32: 33}
        self.play_ids.update({776: {44: 46, 61: 63, 72: 74, 121: 125},
                              777: {45: 46, 62: 63, 73: 74, 124: 125}}[protocol])

    def observe_play(self, pid, data):
        if pid == 125 and b"SCWIRE" in data:
            self.responses.append(data.hex())


async def exercise(server, phase):
    mode, stage, version = phase.split("-")
    old, native = {"26.3": (776, 777), "26.4.1": (777, 779)}[version]
    players = [WireClient("FieldTest", old if mode == "via" else native), WireClient("RidgeTest", native)]

    async def wait_for(p, predicate):
        async with asyncio.timeout(18):
            while not predicate():
                if p.task.done():
                    await p.task
                    raise RuntimeError("disconnected")
                await asyncio.sleep(.1)

    try:
        await asyncio.sleep(2)
        for p, x in zip(players, (4104.5, 12296.5)):
            await p.connect()
            await wait_for(p, lambda: p.positions)
            server.stdin.write(f"minecraft:tp {p.name} {x} -60 8.5\n".encode())
            await server.stdin.drain()
            await wait_for(p, lambda: p.positions[-1] == (x, -60, 8.5))
        for step in (1, 2):
            for p in players:
                p.send(7, string(f"wireprobe {stage}{step}"))
                await p.writer.drain()
            for p in players:
                await wait_for(p, lambda: len(p.responses) >= step)
        await asyncio.sleep(.8)
        records = [dict(name=p.name, protocol=p.protocol, pos=p.positions[-1], replies=p.responses,
                        online=not p.task.done()) for p in players]
        Path(stage + "-wire.json").write_text(json.dumps(records, indent=2))
    finally:
        for p in players:
            if hasattr(p, "task"):
                p.close()
                await asyncio.gather(p.task, return_exceptions=True)
        await asyncio.sleep(1)


if __name__ == "__main__":
    stock_players.exercise = exercise
    sys.exit(asyncio.run(stock_players.main()))
