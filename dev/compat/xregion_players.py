"""Cross-region hopper regression: separate ticking regions, rig on the seam.

Lab config: grid-exponent 4 (16-chunk / 256-block region sections) and
simulation-distance 3. West player at x=4300 ticks through chunk 271
(last block x=4351, section 16). The chest sits at x=4352 (chunk 272,
section 17) with buffer sections east of it; the east player anchors a
separate region at x=4864 after placing the chest on a temporary visit,
so during measurement the chest chunk belongs to no ticking region (or
the east one) while the hopper ticks in the west region. A same-region
control rig must transfer at vanilla rate; the seam rig must not lose
items or throw. Finally the east player returns to the chest side to
check whether transfers resume once both sides tick again.
"""
import asyncio
from pathlib import Path
import json
import sys

import stock_players

Y = -60
Z = 8.5
WEST_X = 4300.5
EAST_HOME_X = 4864.5
EAST_VISIT_X = 4400.5
EDGE_X = 4351  # last block of section 16 (chunks 256..271)


async def wait_near(player, x):
    async with asyncio.timeout(30):
        while abs(player.positions[-1][0] - x) > 2:
            await asyncio.sleep(.1)


async def exercise(server, phase):
    west = stock_players.Visitor("FieldTest")
    east = stock_players.Visitor("RidgeTest")
    results = {}

    async def console(line):
        server.stdin.write((line + "\n").encode())
        await server.stdin.drain()

    async def tp(player, x):
        await console(f"minecraft:tp {player.name} {x} {Y} {Z}")
        await wait_near(player, x)
        await asyncio.sleep(2)

    async def bring(player, x):
        await player.connect()
        async with asyncio.timeout(20):
            while not player.positions:
                await asyncio.sleep(.1)
        await tp(player, x)

    try:
        # East first, so its empty-section creation can claim the buffer
        # section before the west region annexes it.
        await bring(east, EAST_HOME_X)
        await asyncio.sleep(5)
        await bring(west, WEST_X)
        await asyncio.sleep(3)

        # Place the chest in the buffer section via the region scheduler; no
        # player crosses the seam, so the two ticking regions never merge.
        results["xr-chest-remote"] = await west.command(f"hopperbench xr2-chest-remote {EDGE_X + 1} 8")
        await asyncio.sleep(3)

        # Ownership at the seam, seen from the hopper's region thread
        for probe_x in (EDGE_X, EDGE_X + 1):
            results[f"west-own-{probe_x}"] = await west.command(f"hopperbench xr2-own {probe_x} 8")
            await asyncio.sleep(1)

        # Full hopper on the last west-owned column, facing the chest
        results["xr-hopper"] = await west.command(f"hopperbench xr2-hopper {EDGE_X} 8")
        await asyncio.sleep(1)
        results["count-start"] = await west.command("hopperbench xr-count start")
        await asyncio.sleep(2)

        # Same-region control next to the west player
        results["control-build"] = await west.command("hopperbench xr-control")
        await asyncio.sleep(20)
        results["count-after"] = await west.command("hopperbench xr-count after")
        await asyncio.sleep(2)
        results["control-count"] = await west.command("hopperbench xr-control-count")
        await asyncio.sleep(1)

        # East returns to the chest side: do transfers resume?
        await tp(east, EAST_VISIT_X)
        await asyncio.sleep(10)
        results["count-resumed"] = await west.command("hopperbench xr-count resumed")
        await asyncio.sleep(2)
        results["online"] = {p.name: not p.task.done() for p in (west, east)}
        Path(phase + "-xregion.json").write_text(json.dumps(results, indent=2) + "\n")
    finally:
        for p in (west, east):
            if hasattr(p, "task"):
                p.close()
                await asyncio.gather(p.task, return_exceptions=True)
        await asyncio.sleep(1)


if __name__ == "__main__":
    stock_players.exercise = exercise
    sys.exit(asyncio.run(stock_players.main()))
