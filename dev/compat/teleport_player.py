"""Single-client driver. Mount in boot.BOX with a local fixture only."""
import asyncio
import json
import sys
from client import Client


async def run():
    phase = sys.argv[1]
    expected = (8192.5 if phase == "first" else 16384.5, -60., .5)
    java = await asyncio.create_subprocess_exec(*sys.argv[2:], stdin=asyncio.subprocess.PIPE,
        stdout=asyncio.subprocess.PIPE, stderr=asyncio.subprocess.STDOUT)
    ready,finished = asyncio.Event(),asyncio.Event()

    async def relay():
        async for line in java.stdout:
            sys.stdout.buffer.write(line)
            if b')! For help, type "help"' in line:
                ready.set()
            if any(x in line for x in (b"PROBE retired false",b"PROBE_FAILURE",b"PROBE transfer outcome=")):
                finished.set()

    output=asyncio.create_task(relay())
    visitor=Client("FieldTest",25566)
    try:
        await asyncio.wait_for(ready.wait(),115)
        await visitor.connect()
        await asyncio.wait_for(finished.wait(),55)
        print("MATERIAL_CLIENT "+json.dumps(dict(arrival=expected in visitor.positions,
                                                   positions=visitor.positions)))
    finally:
        if hasattr(visitor,"writer"):
            visitor.close()
            await asyncio.gather(visitor.task,return_exceptions=True)
        if java.returncode is None:
            java.stdin.write(b"stop\n")
            await java.stdin.drain()
            await asyncio.wait_for(java.wait(),70)
        await output
    return java.returncode


if __name__=="__main__":
    sys.exit(asyncio.run(run()))
