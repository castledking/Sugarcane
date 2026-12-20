"""Measure actual positions after a BetterRTP command from two isolated operator clients."""
import asyncio
import json
from pathlib import Path
import sys

from client import Client, string


async def exercise(server,phase,veto):
    async def console(line):
        server.stdin.write((line+"\n").encode())
        await server.stdin.drain()
        await asyncio.sleep(.9)
    a,b=Client('FieldTest',25566),Client('RidgeTest',25566)
    result={}
    try:
        for c in (a,b):
            await c.connect()
            async with asyncio.timeout(20):
                while not c.positions:
                    if c.task.done():raise RuntimeError("lost connection")
                    await asyncio.sleep(.1)
        for c,x in zip((a,b),(4104,12296)):
            await console("op "+c.name)
            await console("minecraft:gamemode creative "+c.name)
            await console("minecraft:tp "+c.name+" "+str(x)+".5 205 8.5")
        await asyncio.sleep(4)
        result["start"]=[list(c.positions[-1]) for c in (a,b)]
        result["origin_ok"]=all(abs(loc[0]-x)<.01 for loc,x in zip(result["start"],(4104.5,12296.5)))
        if "-Dlab.rtp=true" in sys.argv:
            a.send(7,string("betterrtp:rtp"))
            await asyncio.wait_for(veto.wait(),40)
            await asyncio.sleep(1.5)
            result["veto_held"]=list(a.positions[-1]) == result["start"][0]
        for c in (a,b):
            c.send(7,string("betterrtp:rtp"))
        for _ in range(60):
            await asyncio.sleep(.5)
            if all(abs(c.positions[-1][0])<1100 for c in (a,b)):break
        await asyncio.sleep(1.5)
        result["end"]=[list(c.positions[-1]) for c in (a,b)]
        result["landed"]=[abs(x)<1100 and abs(z)<1100 and -64<y<205 for x,y,z in result["end"]]
        result["connected"]=[not c.task.done() for c in (a,b)]
    finally:
        Path(phase+"-rtp.json").write_text(json.dumps(result,indent=2))
        for c in (a,b):
            if hasattr(c,'task'):
                c.close()
                await asyncio.gather(c.task,return_exceptions=True)
        await asyncio.sleep(1.5)

async def main():
    server = await asyncio.create_subprocess_exec(*sys.argv[2:], stdin=asyncio.subprocess.PIPE,
        stdout=asyncio.subprocess.PIPE, stderr=asyncio.subprocess.STDOUT)
    ready = asyncio.Event()
    veto = asyncio.Event()

    async def relay():
        async for line in server.stdout:
            sys.stdout.buffer.write(line)
            if b"RTP_VETO owner=true" in line:
                veto.set()
            if b')! For help, type "help"' in line:
                ready.set()

    log = asyncio.create_task(relay())
    try:
        await asyncio.wait_for(ready.wait(), 110)
        await exercise(server, sys.argv[1], veto)
    finally:
        if server.returncode is None:
            server.stdin.write(b"stop\n")
            await server.stdin.drain()
        await asyncio.wait_for(server.wait(), 70)
        await log
    return server.returncode


if __name__ == "__main__":
    sys.exit(asyncio.run(main()))
