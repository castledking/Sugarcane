"""Small loopback-only 26.4.1 wire client. Packet numbers come from Mojang's protocol 779 report."""
import asyncio
import hashlib
import struct
import uuid
import zlib


def var(i):
    return bytes([i]) if i < 128 else bytes([i & 127 | 128]) + var(i >> 7)


def take(data):
    n = 0
    for i in range(5):
        n |= (data[i] & 127) << (7 * i)
        if data[i] < 128:
            return n, data[i+1:]
    raise ValueError("bad VarInt")


def string(s):
    b = s.encode()
    return var(len(b)) + b


def java_uuid(b):
    return uuid.UUID(bytes=hashlib.md5(b).digest(), version=3)


class Client:
    protocol = 779
    play_ids = None
    config_ids = None

    def __init__(self, name, port, channels=()):
        self.channels = channels
        self.payloads = []
        self.name, self.port = name, port
        self.positions = []
        self.closed = False
        self.compressed = False
        self.state = "login"

    async def connect(self):
        self.reader, self.writer = await asyncio.open_connection("127.0.0.1", self.port)
        self.send(0, var(self.protocol) + string("127.0.0.1") + struct.pack(">H", self.port) + var(2))
        self.send(0, string(self.name) + java_uuid(("OfflinePlayer:" + self.name).encode()).bytes)
        self.task = asyncio.create_task(self.read())

    def send(self, pid, data=b""):
        packet = (b"\0" if self.compressed else b"") + var(pid) + data
        self.writer.write(var(len(packet)) + packet)

    def close(self):
        self.closed = True
        self.writer.close()

    def observe_play(self, pid, data):
        """Hook for command tests that inspect the messages received by this player."""

    def observe_config(self, pid, data):
        """Hook for tests that answer something the server asks for before the player joins."""

    def show_dialog(self, data):
        """Optional configuration-phase dialog handler."""

    async def read(self):
        compression = False
        try:
            while not self.closed:
                n = 0
                for i in range(5):
                    b = (await self.reader.readexactly(1))[0]
                    n |= (b & 127) << (7 * i)
                    if b < 128:
                        break
                if not 0 < n <= 2 ** 24:
                    raise ValueError("bad packet length")
                packet = await self.reader.readexactly(n)
                if self.compressed:
                    size, packet = take(packet)
                    if size:
                        packet = zlib.decompress(packet)
                        if len(packet) != size:
                            raise ValueError("bad packet size")
                pid, data = take(packet)
                if self.state == "play":
                    if self.play_ids is not None:
                        pid = self.play_ids.get(pid, -1)
                    self.observe_play(pid, data)
                if self.state == "login" and pid == 3:
                    compression = True
                elif self.state == "login":
                    if pid != 2:
                        raise ValueError(("login", pid, data[:150]))
                    self.send(3)
                    self.compressed = compression  # From here on, both ways
                    self.state = "config"
                elif self.state == "config":
                    if self.config_ids is not None:
                        pid = self.config_ids.get(pid, pid)
                    self.observe_config(pid, data)
                    if pid == 0:
                        self.send(1, data + b"\0")
                    elif pid in (4, 5):
                        self.send(pid, data)
                    elif pid == 15:
                        self.send(7, var(0))
                    elif pid == 19:
                        self.show_dialog(data)
                    elif pid == 20:
                        self.send(9)
                    elif pid == 3:
                        self.send(3)
                        self.state = "play"
                    elif pid == 2:
                        raise ValueError(("config disconnect", data[:150]))
                elif pid == 51 and self.channels:
                    self.send(22, string("minecraft:register") + b"\0".join(c.encode() for c in self.channels))
                elif pid == 25 and self.channels:
                    size, rest = take(data)
                    key = rest[:size].decode()
                    if key in self.channels:
                        self.payloads.append((key, rest[size:]))
                elif pid == 74:
                    tid, rest = take(data)
                    xyz = struct.unpack_from(">ddd", rest)
                    self.positions.append(xyz)
                    self.send(0, var(tid) + rest[:24] + rest[-12:-4])
                    if len(self.positions) == 1:
                        self.send(44)
                elif pid == 12:
                    self.send(11, struct.pack(">f", 25))
                elif pid in (46, 63):
                    self.send({46: 28, 63: 45}[pid], data)
                elif pid == 33:
                    raise ValueError(("disconnected", data[:180]))
                await self.writer.drain()
        except (EOFError, ConnectionError):
            if not self.closed:
                raise
