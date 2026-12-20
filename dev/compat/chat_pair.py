"""Two ordinary players, opposing directions, normal delivery and one duplicate."""
import asyncio
import json
from pathlib import Path
import struct
import sys
import time

import stock_players
from client import string


class Observer(stock_players.Visitor):
    def __init__(self, name):
        super().__init__(name)
        self.events = []

    def observe_play(self, pid, data):
        super().observe_play(pid, data)
        if pid in (34, 67, 125) and len(data) < 8192:
            self.events.append([pid, data.hex()])


async def exercise(server, phase):
    a, b = clients = [Observer(name) for name in ("FieldTest", "RidgeTest")]
    evidence = {"phase": phase, "steps": {}}

    async def console(line):
        server.stdin.write((line + "\n").encode())
        await server.stdin.drain()
        await asyncio.sleep(.6)

    async def say(step, sender, msg):
        start = {p.name: len(p.events) for p in clients}
        print("CHAT_CHECK", step, sender.name, msg, flush=True)
        sender.send(9, string(msg) + struct.pack(">qq", int(time.time()*1000), 0) + bytes(6))
        await sender.writer.drain()
        await asyncio.sleep(1.7)
        evidence["steps"][step] = {"sender": sender.name, "text": msg,
                                   "received": {p.name: p.events[start[p.name]:] for p in clients}}

    try:
        for p, x in zip(clients, (4104.5, 12296.5)):
            await p.connect()
            async with asyncio.timeout(20):
                while not p.positions:
                    if p.task.done():
                        raise RuntimeError("Client disconnected before login")
                    await asyncio.sleep(.1)
            if phase == "restart":
                # The anti-bot gate compares the current location with the login location.
                # After restart, never walk straight back to the persisted login coordinates.
                x = p.positions[-1][0]
                if p is a:
                    await say("immobile", p, "waiting by the oak")
            else:
                await console(f"minecraft:tp {p.name} {x} -60 8.5")
            async with asyncio.timeout(20):
                while abs(p.positions[-1][0] - x) > .05:
                    if p.task.done():
                        raise RuntimeError("Disconnected before teleport")
                    await asyncio.sleep(.1)
            # A real walk satisfies the default anti-bot move check after both joins.
            for step in range(1, 21):
                p.send(30, struct.pack(">dddB", x + step * .20, -60., 8.5, 1))
                p.send(13)  # ServerboundClientTickEndPacket
                await asyncio.sleep(.075)
            await console(f"minecraft:data get entity {p.name} Pos")
        await asyncio.sleep(2)
        left, right = (("maple forest at dusk", "the meadow is quiet") if phase == "first"
                       else ("sunlight on the river", "clouds above the hills"))
        await say("outbound", a, left)
        await say("inbound", b, right)
        await say("duplicate", a, left)
        await say("different", a, "purple flowers nearby" if phase == "first" else "golden leaves are falling")
        await asyncio.sleep(1)
        evidence["clients"] = {p.name: {"connected": not p.task.done(), "teleports": p.positions,
                                       "chat": p.events} for p in clients}
        Path(phase + "-chat.json").write_text(json.dumps(evidence, indent=2))
    finally:
        for p in clients:
            if hasattr(p, "task"):
                p.close()
                await asyncio.gather(p.task, return_exceptions=True)
        await asyncio.sleep(1)


if __name__ == "__main__":
    stock_players.exercise = exercise
    sys.exit(asyncio.run(stock_players.main()))
