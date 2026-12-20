"""Only run in the isolated network namespace created by check_travel.py."""
import asyncio
import sys

import stock_players
from stock_players import Visitor


async def exercise(server, phase):
    async def console(text):
        server.stdin.write((text+'\n').encode())
        await server.stdin.drain()
    if phase == "restart":
        await console("runtimecheck")
        await console("mv list")
        await asyncio.sleep(4)
        return

    a, b = players = [Visitor('FieldTest'), Visitor('RidgeTest')]
    try:
        for p in players:
            await p.connect()
            async with asyncio.timeout(20):
                while not p.positions:
                    await asyncio.sleep(.1)
        await console('op FieldTest')
        await asyncio.sleep(1)
        async def pos(label):
            await asyncio.gather(*(c.command("runtimecheck "+label) for c in players))
        await pos('start')
        print("WORLD", await a.command('world world_the_end'), flush=True)
        await asyncio.sleep(2)
        await pos('world')
        print("DENIED", await b.command("mv create forbidden normal -t flat"), flush=True)
        await console("runtimecheck deny")
        await asyncio.sleep(.3)
        await a.command('s RidgeTest')
        await pos('cancelled')
        await asyncio.sleep(1)
        print("SUMMON", await a.command('s RidgeTest'), flush=True)
        await asyncio.sleep(2)
        await pos('summon')
        print("CREATE", await a.command('mv create test normal -t flat'), flush=True)
        await asyncio.sleep(5)
        await console('runtimecheck')
        await console('plugins')
        await asyncio.sleep(1)
    finally:
        for c in players:
            if hasattr(c, "task"):
                c.close()
                await asyncio.gather(c.task, return_exceptions=True)


if __name__ == "__main__":
    stock_players.exercise = exercise
    sys.exit(asyncio.run(stock_players.main()))
