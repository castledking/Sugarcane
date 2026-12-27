"""Follow one plugin's steps from tryouts.json with scripted clients and print what each client saw."""
import asyncio
import http.server
import io
import json
from pathlib import Path
import re
import struct
import sys
import threading
import time
import urllib.request
import zipfile
import zlib

import stock_players
from client import java_uuid, string, take, var
from flame_players import Guest


def out(*parts):
    print("TRY", *parts, flush=True)


def nbt(data, at, kind):
    """One tag of network NBT. Returns the value and where the next tag starts."""
    if kind == 8:
        size, = struct.unpack_from(">H", data, at)
        return data[at + 2:at + 2 + size].decode("utf-8", "replace"), at + 2 + size
    if kind == 9:
        inner, count = struct.unpack_from(">bi", data, at)
        at, items = at + 5, []
        for _ in range(count):
            item, at = nbt(data, at, inner)
            items.append(item)
        return items, at
    if kind == 10:
        found = {}
        while data[at]:
            name, start = nbt(data, at + 1, 8)
            found[name], at = nbt(data, start, data[at])
        return found, at + 1
    if kind in (7, 11, 12):
        size, = struct.unpack_from(">i", data, at)
        return None, at + 4 + size * {7: 1, 11: 4, 12: 8}[kind]
    form = {1: ">b", 2: ">h", 3: ">i", 4: ">q", 5: ">f", 6: ">d"}[kind]
    return struct.unpack_from(form, data, at)[0], at + struct.calcsize(form)


def plain(part):
    """The words of a chat component, without colours and clicks."""
    if isinstance(part, list):
        return "".join(map(plain, part))
    if not isinstance(part, dict):
        return "" if part is None else str(part)
    text = str(part.get("text", part.get("", "")))
    if "translate" in part:
        text += part["translate"] + "".join(f" [{plain(value)}]" for value in part.get("with", ()))
    return text + plain(part.get("extra", []))


def words(part, key=""):
    """Every text in a dialog, in the order it was sent."""
    if isinstance(part, dict):
        return [word for name, value in part.items() for word in words(value, name)]
    if isinstance(part, list):
        return [word for value in part for word in words(value, key)]
    return [part.strip()] if isinstance(part, str) and part.strip() and key in ("", "text", "title", "label", "contents") else []


class Tester(Guest):
    watched = ()
    view = 0

    def __init__(self, name):
        super().__init__(name)
        self.chunks = 0

    def send(self, pid, data=b""):
        super().send(pid, data)
        if self.view and pid == 3 and self.state == "login":
            super().send(0, string("en_us") + bytes([self.view]) + var(0) + b"\1\x7f" + var(1) + b"\0\1" + var(0))

    def observe_config(self, pid, data):
        if pid == 9:
            self.job = asyncio.create_task(self.take_pack(6, data))

    async def take_pack(self, reply, data):
        """Accept a resource pack, download it and say so, like the game does."""
        size, rest = take(data[16:])
        # Some plugins only serve their pack to the game.
        ask = urllib.request.Request(rest[:size].decode(), headers={
            "User-Agent": "Minecraft Java/26.4.1", "X-Minecraft-Username": self.name, "X-Minecraft-Version": "26.4.1",
            "X-Minecraft-UUID": java_uuid(("OfflinePlayer:" + self.name).encode()).hex})
        self.send(reply, data[:16] + var(3))
        try:
            pack = await asyncio.to_thread(lambda: urllib.request.urlopen(ask, timeout=8).read())
            out(self.name, "loaded a pack with", len(zipfile.ZipFile(io.BytesIO(pack)).namelist()), "files")
            self.send(reply, data[:16] + var(4))
            self.send(reply, data[:16] + var(0))
        except (OSError, zipfile.BadZipFile) as error:
            out(self.name, "could not load a pack:", repr(error))
            self.send(reply, data[:16] + var(2))
        await self.writer.drain()

    def observe_play(self, pid, data):
        super().observe_play(pid, data)
        self.chunks += pid == 47
        if pid == 125:
            try:
                text, end = nbt(data, 1, data[0])
                bar = "bar " if data[end] else ""
                # Operators also hear about every console command.
                if not (isinstance(text, dict) and str(text.get("translate", "")).startswith(("chat.type.admin", "multiplayer.player"))):
                    out(self.name, "heard", bar + re.sub(r"\s+", " ", re.sub("§.", "", plain(text)))[:500])
            except (struct.error, IndexError, KeyError):
                out(self.name, "heard something unreadable")
        elif pid == 144 and data[0] == 0:
            out(self.name, "dialog", " | ".join(words(nbt(data, 2, data[1])[0]))[:900])
        elif pid in (34, 67):
            out(self.name, "chat", " ".join(run.decode() for run in re.findall(rb"[ -~]{3,}", data))[:300])
        elif pid == 83:
            self.job = asyncio.create_task(self.take_pack(50, data))
        elif pid == 61:
            self.asked = self.menu
        elif pid == 19 and self.menu and take(data)[0] == self.menu and getattr(self, "asked", 0) == self.menu:
            self.asked = 0
            out(self.name, "window", self.slots)
        for word in self.watched:
            if word in data:
                out(self.name, "packet", pid, "has", word.decode())


def picture(size):
    def chunk(kind, body):
        return struct.pack(">I", len(body)) + kind + body + struct.pack(">I", zlib.crc32(kind + body))

    rows = b"".join(b"\0" + b"\xff\x20\x20" * size for _ in range(size))
    return (b"\x89PNG\r\n\x1a\n" + chunk(b"IHDR", struct.pack(">IIBBBBB", size, size, 8, 2, 0, 0, 0))
            + chunk(b"IDAT", zlib.compress(rows)) + chunk(b"IEND", b""))


class Pictures(http.server.BaseHTTPRequestHandler):
    """A red square, 8 pixels wide under /8 and 128 pixels wide anywhere else."""

    def do_GET(self):
        out("fetched", self.path)
        body = picture(8 if self.path.endswith("/8") else 128)
        self.send_response(200)
        self.send_header("Content-Type", "image/png")
        self.send_header("Content-Length", str(len(body)))
        self.end_headers()
        if self.command == "GET":
            self.wfile.write(body)

    do_HEAD = do_GET

    def log_message(self, *args):
        pass


async def exercise(server, phase):
    players = {}

    async def console(command, wait=.8):
        server.stdin.write((command + "\n").encode())
        await server.stdin.drain()
        await asyncio.sleep(wait)

    async def join(name, x=None):
        player = players[name] = Tester(name)
        await player.connect()
        async with asyncio.timeout(20):
            while not player.positions:
                if player.task.done():
                    raise RuntimeError(f"{name} was disconnected: {player.task.exception()}")
                await asyncio.sleep(.1)
        if x:
            await console(f"minecraft:tp {name} {x}.5 -60 8.5 -90 0", 1.5)

    def spot(x, y, z):
        return struct.pack(">Q", (x & 0x3ffffff) << 38 | (z & 0x3ffffff) << 12 | y & 0xfff)

    async def act(player, what, rest):
        seen, wait = len(player.blocks), 1.2
        if what.startswith("/"):
            await player.command(" ".join([what[1:], *rest]))
            wait = 0
        elif what == "says":
            player.send(9, string(" ".join(rest)) + struct.pack(">qq", int(time.time() * 1000), 0) + bytes(6))
        elif what == "clicks":
            button = int(rest[1]) if len(rest) > 1 else 0
            player.send(18, var(player.menu) + var(player.menu_state) + struct.pack(">hb", int(rest[0]), button) + var(0) + bytes(2))
        elif what == "places":
            player.send(66, var(0) + spot(*map(int, rest)) + var(1) + struct.pack(">fff", .5, 1, .5) + bytes(2) + var(1))
        elif what == "uses":
            player.send(67, var(0) + var(1) + struct.pack(">ff", 0, 0))
        elif what == "holds":
            player.send(54, struct.pack(">h", int(rest[0])))
        elif what == "swaps":
            player.send(41, var(6) + bytes(8) + b"\1" + var(2))
        elif what == "attacks":
            player.send(1, var(players[rest[0]].entity))
        elif what == "punches":
            face = int(rest[3]) if len(rest) > 3 else 1
            player.send(41, var(0) + spot(*map(int, rest[:3])) + bytes([face]) + var(9))
        elif what == "digs":
            await player.dig(int(rest[0]), int(rest[1]))
            wait = 0
        elif what == "mines":
            x, y, z = (int(value // 1) for value in player.positions[-1][:3])
            player.send(41, var(0) + spot(x, y - 1, z) + b"\1" + var(20))
            await asyncio.sleep(.3)
            player.send(41, var(2) + spot(x, y - 1, z) + b"\1" + var(21))
        elif what == "closes":
            if player.menu:
                player.send(19, var(player.menu))
                player.menu = 0
        elif what == "where":
            out(player.name, "at", *(round(value, 1) for value in player.positions[-1][:3]))
            wait = 0
        elif what == "leaves":
            player.close()
            await asyncio.gather(player.task, return_exceptions=True)
            return
        else:
            raise ValueError("Unknown step: " + what)
        await player.writer.drain()
        await asyncio.sleep(wait)
        if what in ("places", "punches", "mines"):
            for key, block in player.blocks[seen:]:
                packed, = struct.unpack(">q", key)
                out(player.name, "block", packed >> 38, ((packed & 0xfff) ^ 0x800) - 0x800, block)

    try:
        plan = json.loads(Path("steps.json").read_text())
        Tester.protocol = {"26.4": 778, "26.4.1": 779}[plan.get("minecraft", "26.4.1")]
        for step in plan[phase]:
            out(">", step)
            head, *rest = step.split(" ")
            if head == "join":
                await join(*rest)
            elif head == "console":
                await console(" ".join(rest))
            elif head == "wait":
                await asyncio.sleep(float(rest[0]))
            elif head == "watch":
                Tester.watched = tuple(word.encode() for word in " ".join(rest).split("|"))
            elif head == "view":
                Tester.view = int(rest[0])
            elif head == "chunks":
                for player in players.values():
                    out(player.name, "chunks", player.chunks)
            elif head == "pictures":
                threading.Thread(target=http.server.ThreadingHTTPServer(("127.0.0.1", 8099), Pictures).serve_forever, daemon=True).start()
            elif head == "together":
                await asyncio.gather(*(act(players[name], what, more) for name, what, *more in
                                       (part.split(" ") for part in " ".join(rest).split(" & "))))
            else:
                await act(players[head], rest[0], rest[1:])
        out("connected", all(not player.task.done() for player in players.values() if not player.closed))
    finally:
        for player in players.values():
            if not player.closed:
                player.close()
                await asyncio.gather(player.task, return_exceptions=True)
        await asyncio.sleep(1)


stock_players.exercise = exercise
if __name__ == "__main__":
    sys.exit(asyncio.run(stock_players.main()))
