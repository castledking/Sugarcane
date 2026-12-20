"""Two real protocol-778 clients in a disconnected lab. The visitor never receives OP."""
import asyncio
import json
from math import dist
import struct
import sys

from client import Client, string, var


class Guest(Client):
    def __init__(self, name):
        super().__init__(name,25566)
        self.messages=[]

    def observe_play(self,pid,data):
        if pid==125:
            self.messages.append(data)

    async def command(self,line):
        index=len(self.messages)
        self.send(7,string(line))
        await asyncio.sleep(1.2)
        return b" ".join(self.messages[index:])


async def run(phase,native,java):
    server=await asyncio.create_subprocess_exec(*java,stdin=asyncio.subprocess.PIPE,
        stdout=asyncio.subprocess.PIPE,stderr=asyncio.subprocess.STDOUT)
    ready=asyncio.Event()
    signals=asyncio.Queue()
    owner,guest=Guest("FieldTest"),Guest("RidgeTest")
    entries=[]

    async def relay():
        async for line in server.stdout:
            sys.stdout.buffer.write(line)
            if b')! For help, type "help"' in line:
                ready.set()
            if b"[PortalProbe] PORTAL_" in line:
                signals.put_nowait(line.decode().strip().split("PORTAL_",1)[1])

    async def console(line):
        server.stdin.write((line+"\n").encode())
        await server.stdin.drain()
        await asyncio.sleep(.85)

    async def position(c,x):
        goal=(x+.5,-60,8.5)
        await console(f"minecraft:tp {c.name} {goal[0]} -60 8.5")
        async with asyncio.timeout(15):
            while not c.positions or dist(c.positions[-1],goal)>.01:
                await asyncio.sleep(.1)

    async def use(case):
        center=12290 if case=="wilderness" else 4098
        await position(guest,center-4)
        await guest.command("portalprobe "+case)
        if await asyncio.wait_for(signals.get(),10)!="READY "+case:
            raise RuntimeError("Setup did not complete in order")
        # Right click the top face with the main hand. Vanilla handles the interaction.
        packed=(center-2)<<38 | 8<<12 | (-60 & 4095)
        offset=len(guest.messages)
        guest.send(66,var(0)+struct.pack(">Qbfff??",packed,1,.5,.8125,.5,False,False)+var(len(entries)+1))
        signal=await asyncio.wait_for(signals.get(),10)
        await asyncio.sleep(.25)
        messages=b" ".join(guest.messages[offset:]).lower()
        entries.append(dict(case=case,signal=signal,denial=b"permission" in messages or b"fieldtest" in messages))

    output=asyncio.create_task(relay())
    try:
        await asyncio.wait_for(ready.wait(),115)
        for c in (owner,guest):
            await c.connect()
            async with asyncio.timeout(30):
                while not c.positions:
                    await asyncio.sleep(.1)
            await asyncio.sleep(1)
        await console("op FieldTest")
        await position(owner,4104)
        if phase=="first":
            await console("adjustbonusclaimblocks FieldTest 500")
            await console("minecraft:clear FieldTest")
            await console("minecraft:give FieldTest minecraft:golden_shovel")
            created = await owner.command("claim create 5" if native else "claim 5")
            if b"claim created" not in created.lower():
                raise RuntimeError("Claim creation failed: "+repr(created[:300]))
        await owner.command("claimslist")
        await use("denied")
        await use("incomplete")
        await use("wilderness")
        await owner.command("trust RidgeTest")
        await use("trusted")
        await owner.command("untrust RidgeTest")
        await use("revoked")
        if any(c.task.done() for c in (owner,guest)) or not signals.empty():
            raise RuntimeError("Disconnected client or extra callback")
        print("PORTAL_CLIENT "+json.dumps(dict(phase=phase,tests=entries)))
    finally:
        for c in (owner,guest):
            if hasattr(c,"writer"):
                c.close()
                await asyncio.gather(c.task,return_exceptions=True)
        await asyncio.sleep(1)
        if server.returncode is None:
            server.stdin.write(b"stop\n")
            await server.stdin.drain()
            await asyncio.wait_for(server.wait(),70)
        await output
    return server.returncode


if __name__=="__main__":
    sys.exit(asyncio.run(run(sys.argv[1],sys.argv[2]=="gp3d",sys.argv[3:])))
