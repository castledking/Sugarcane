"""Check issuer-independent ban enforcement with two unprivileged protocol-779 guests."""
import asyncio
import json
from pathlib import Path
import sys

from client import Client, string


class PacketReader:
    """Check only the latest packet. The base client truncates disconnects for diagnostics."""
    def __init__(self, reader):
        self.reader = reader
        self.reason = False

    async def readexactly(self, length):
        data = await self.reader.readexactly(length)
        self.reason = b"BanTrial264" in data
        return data


def state(guest):
    if not guest.task.done():
        return "joined" if guest.positions else "pending"
    error = guest.task.exception()
    if isinstance(error, ValueError) and error.args and isinstance(error.args[0], tuple):
        info = error.args[0]
        if guest.reader.reason and info[0] == "disconnected" and guest.positions:
            return "kicked"
        if guest.reader.reason and info[:2] == ("login", 0) and not guest.positions:
            return "refused"
    return "unexpected disconnect"


async def run(phase, java):
    ready = asyncio.Event()
    clients = []
    server = await asyncio.create_subprocess_exec(*java, stdin=asyncio.subprocess.PIPE,
        stdout=asyncio.subprocess.PIPE, stderr=asyncio.subprocess.STDOUT, limit=2**21)

    async def echo():
        async for line in server.stdout:
            sys.stdout.buffer.write(line)
            if b')! For help, type "help"' in line:
                ready.set()

    async def console(line):
        server.stdin.write((line+"\n").encode())
        await server.stdin.drain()

    async def connect(name):
        guest = Client(name, 25566)
        await guest.connect()
        clients.append(guest)
        guest.reader = PacketReader(guest.reader)
        async with asyncio.timeout(30):
            while not guest.positions and not guest.task.done():
                await asyncio.sleep(.1)
        await asyncio.sleep(1)
        return guest

    output = asyncio.create_task(echo())
    try:
        await asyncio.wait_for(ready.wait(), 120)
        witness = await connect("FieldTest")
        if state(witness) != "joined":
            raise RuntimeError("Could not establish a second session")
        target = await connect("RidgeTest")
        result = {"initial": state(target)}
        if phase == "first":
            if result["initial"] != "joined":
                raise RuntimeError("Expected guest online before ban")
            await console("advancedban:ban RidgeTest BanTrial264")
            await asyncio.wait([target.task], timeout=8)
            result["after_ban"] = state(target)
            # A failed kick must remain a failure even if the next login is denied.
            target.close()
            await asyncio.sleep(1.5)
            result["retry"] = state(await connect("RidgeTest"))

            # Repeat with a player as the issuer. The command and its async task belong to that player's region.
            await console("advancedban:unban RidgeTest")
            await asyncio.sleep(3)
            target = await connect("RidgeTest")
            result["rejoined"] = state(target)
            if result["rejoined"] != "joined":
                raise RuntimeError("Expected guest online before the player's ban")
            await console("op FieldTest")
            for guest, x in ((witness, 4104.5), (target, 12296.5)):
                await console(f"minecraft:tp {guest.name} {x} -60 8.5")
                async with asyncio.timeout(20):
                    while abs(guest.positions[-1][0] - x) > .05:
                        await asyncio.sleep(.1)
            await asyncio.sleep(2)
            witness.send(7, string("advancedban:ban RidgeTest BanTrial264"))
            await asyncio.wait([target.task], timeout=8)
            result["after_player_ban"] = state(target)
            target.close()
            await console("deop FieldTest")
            await asyncio.sleep(1.5)
        else:
            await console("advancedban:unban RidgeTest")
            await asyncio.sleep(3)
            if target.task.done():
                result["after_unban"] = state(await connect("RidgeTest"))
        result["other_guest"] = state(witness)
        print("BANLAB", phase, result)
        Path(phase+"-ban.json").write_text(json.dumps(result, indent=2)+"\n")
    finally:
        for guest in clients:
            guest.close()
        await asyncio.gather(*(c.task for c in clients), return_exceptions=True)
        if server.returncode is None:
            await console("stop")
        await asyncio.wait_for(server.wait(), 70)
        await output
        if server.returncode:
            raise RuntimeError("Server failed during moderation trial")


if __name__ == "__main__":
    asyncio.run(run(sys.argv[1], sys.argv[2:]))
