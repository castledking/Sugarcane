"""Two loopback 26.3 clients in boot.py's isolated network namespace."""
import asyncio
from functools import partial
import json
from pathlib import Path
import struct
import sys

import stock_players
from client import take, var


class Visitor(stock_players.Visitor):
    protocol = 777
    # Map only the 26.3 play packets this probe and the shared 26.4.1 client consume.
    play_ids = {11: 12, 17: 18, 18: 19, 20: 21, 32: 33, 45: 46, 50: 50,
                60: 61, 62: 63, 73: 74, 104: 104, 124: 125}

    def __init__(self, name):
        super().__init__(name)
        self.stage = "joining"
        self.entity = None
        self.menu = 0
        self.menu_state = -1
        self.gui = []
        self.equipment = []
        self.msg = []
        self.actions = []
        self.disconnect = None

    def observe_play(self, pid, data):
        super().observe_play(pid, data)
        if pid == 50:
            self.entity = struct.unpack_from(">i", data)[0]
        elif pid == 33:  # Mapped 26.3 play disconnect, before Client.read exits.
            self.disconnect = data.hex()
        elif pid == 104:
            entity, payload = take(data)
            self.equipment.append([self.stage, entity, payload.hex()])
        elif pid == 125:
            self.msg.append(data.hex())
        elif pid in (18, 19, 21, 61):
            window, rest = take(data)
            if pid == 61:
                self.menu, self.menu_state = window, -1
            if pid in (19, 21) and window == self.menu:
                self.menu_state, _ = take(rest)
            if window:
                self.gui.append([pid, window, data.hex()])

    def sample(self):
        return dict(protocol=self.protocol, positions=self.positions, online=not self.task.done(),
                    windows=self.windows, messages=self.msg, gui=self.gui, actions=self.actions,
                    equipment=self.equipment, entity=self.entity)


async def exercise(server, phase, *, stop_online=False, rejoin=False):
    players = [Visitor("FieldTest"), Visitor("RidgeTest")]

    async def console(command):
        server.stdin.write((command + "\n").encode())
        await server.stdin.drain()
        await asyncio.sleep(.8)

    try:
        for player, x in zip(players, (4104.5, 12296.5)):
            if rejoin:
                import hmc_race
                await hmc_race.connect(player, phase)
            else:
                await player.connect()
            async with asyncio.timeout(20):
                while not player.positions:
                    if player.task.done():
                        await player.task
                        raise RuntimeError("No spawn")
                    await asyncio.sleep(.1)
                await console(f"minecraft:tp {player.name} {x} -60 8.5")
                while player.positions[-1] != (x, -60., 8.5):
                    await asyncio.sleep(.1)
        await asyncio.sleep(2)
        for player in players:
            player.stage = "open"
            player.msg.clear()
            player.gui.clear()
        await asyncio.gather(*(player.command("cosmetics") for player in players))
        await asyncio.sleep(2)
        for player, slot in zip(players, (2, 3)):
            if player.menu <= 0 or player.menu_state < 0:
                continue  # The unadapted control never opens a menu.
            player.stage = "click"
            # Left-click, no predicted changes to inventory or carried item.
            player.send(18, var(player.menu) + var(player.menu_state) + struct.pack(">hb", slot, 0)
                        + var(0) + bytes(2))
            await player.writer.drain()
            player.actions.append(["click", player.menu, slot])
        await asyncio.sleep(2)
        for player in players:
            player.stage = "close"
            if player.menu:
                player.send(19, var(player.menu))
                await player.writer.drain()
                player.actions.append(["close", player.menu])
        await asyncio.sleep(2)
        for player in players:
            await console(f"minecraft:data get entity {player.name} Inventory")
        await asyncio.gather(*(player.command("cosmetics") for player in players))
        await asyncio.sleep(.6)
        if rejoin and phase == "restart":
            for player, slot in zip(players, (2, 3)):
                player.stage = "reequip"
                player.send(18, var(player.menu) + var(player.menu_state) + struct.pack(">hb", slot, 0)
                            + var(0) + bytes(2))
                await player.writer.drain()
                player.actions.append(["click", player.menu, slot])
            await asyncio.sleep(2)
        samples = {p.name: p.sample() for p in players}
        if stop_online:
            # Keep both sockets and the second views open through plugin disable.
            # stock_players.main only sends its own stop if Java is still running.
            if any(not sample["online"] for sample in samples.values()):
                raise RuntimeError("Client left before stop")
            server.stdin.write(b"stop\n")
            await server.stdin.drain()
            await asyncio.wait_for(server.wait(), 70)
            await asyncio.wait_for(asyncio.gather(*(p.task for p in players), return_exceptions=True), 5)
            for player in players:
                samples[player.name]["disconnect"] = player.disconnect
        Path(phase + "-hmc.json").write_text(json.dumps(samples))
    finally:
        # Leave the second menu open to exercise the disconnect close event.
        for player in players:
            if hasattr(player, "task"):
                player.close()
                await asyncio.gather(player.task, return_exceptions=True)
        await asyncio.sleep(1)


if __name__ == "__main__":
    stop_online = sys.argv[2] == "--stop-online"
    if stop_online:
        del sys.argv[2]
    rejoin = sys.argv[2] == "--rejoin"
    if rejoin:
        del sys.argv[2]
    stock_players.exercise = partial(exercise, stop_online=stop_online, rejoin=rejoin)
    sys.exit(asyncio.run(stock_players.main()))
