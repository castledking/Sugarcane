"""Minimal Anvil region-file block scanner (std-lib only).

Reads block names for a coordinate box from a stopped server's world,
so explosion crater comparisons use exact coordinate sets instead of
in-game command feedback (which Paper/Folia route differently).
Supports the modern (1.18+) section/block_states palette format.
"""
import gzip
import struct
import zlib
from pathlib import Path


class Nbt:
    def __init__(self, data):
        self.d = data
        self.p = 0

    def u8(self):
        v = self.d[self.p]; self.p += 1; return v

    def i8(self):
        v = struct.unpack_from(">b", self.d, self.p)[0]; self.p += 1; return v

    def i16(self):
        v = struct.unpack_from(">h", self.d, self.p)[0]; self.p += 2; return v

    def i32(self):
        v = struct.unpack_from(">i", self.d, self.p)[0]; self.p += 4; return v

    def i64(self):
        v = struct.unpack_from(">q", self.d, self.p)[0]; self.p += 8; return v

    def name(self):
        n = struct.unpack_from(">H", self.d, self.p)[0]; self.p += 2
        s = self.d[self.p:self.p + n].decode("utf-8", "replace"); self.p += n
        return s

    def payload(self, tag):
        if tag == 1:
            return self.i8()
        if tag == 2:
            return self.i16()
        if tag == 3:
            return self.i32()
        if tag == 4:
            return self.i64()
        if tag == 5:
            v = struct.unpack_from(">f", self.d, self.p)[0]; self.p += 4; return v
        if tag == 6:
            v = struct.unpack_from(">d", self.d, self.p)[0]; self.p += 8; return v
        if tag == 7:
            n = self.i32(); v = self.d[self.p:self.p + n]; self.p += n; return v
        if tag == 8:
            return self.name()
        if tag == 9:
            elem = self.u8(); n = self.i32()
            return [self.payload(elem) for _ in range(n)]
        if tag == 10:
            out = {}
            while True:
                t = self.u8()
                if t == 0:
                    return out
                key = self.name()  # must read name before payload (RHS evaluates first)
                out[key] = self.payload(t)
        if tag == 11:
            n = self.i32(); v = list(struct.unpack_from(f">{n}i", self.d, self.p)); self.p += 4 * n; return v
        if tag == 12:
            n = self.i32(); v = list(struct.unpack_from(f">{n}q", self.d, self.p)); self.p += 8 * n; return v
        raise ValueError(f"bad tag {tag}")

    def root(self):
        tag = self.u8()
        self.name()
        return self.payload(tag)


def chunk_blocks(region_file, cx, cz):
    """Yield (x, y, z, block_name) for one chunk from a region file."""
    data = Path(region_file).read_bytes()
    idx = (cx & 31) + (cz & 31) * 32
    off = struct.unpack_from(">I", data, idx * 4)[0]
    sector, _len = off >> 8, off & 0xFF
    if sector == 0:
        return
    pos = sector * 4096
    length = struct.unpack_from(">i", data, pos)[0]
    scheme = data[pos + 4]
    raw = data[pos + 5:pos + 4 + length]
    if scheme == 1:
        raw = gzip.decompress(raw)
    elif scheme == 2:
        raw = zlib.decompress(raw)
    elif scheme != 3:
        return
    root = Nbt(raw).root()
    for section in root.get("sections", []):
        sy = section.get("Y", 0)
        states = section.get("block_states")
        if not states:
            continue
        palette = [entry if isinstance(entry, str) else entry.get("Name", "minecraft:air")
                   for entry in states.get("palette", [])]
        packed = states.get("data") or []
        if len(palette) == 1:
            for i in range(4096):
                yield (cx * 16 + (i & 15), sy * 16 + (i >> 8), cz * 16 + ((i >> 4) & 15), palette[0])
            continue
        bits = max(4, (len(palette) - 1).bit_length())
        per_long = 64 // bits
        mask = (1 << bits) - 1
        for i in range(4096):
            long_idx, slot = divmod(i, per_long)
            if long_idx >= len(packed):
                name = palette[0]
            else:
                word = packed[long_idx] & 0xFFFFFFFFFFFFFFFF
                name = palette[(word >> (slot * bits)) & mask]
            yield (cx * 16 + (i & 15), sy * 16 + (i >> 8), cz * 16 + ((i >> 4) & 15), name)


def scan_box(world_dir, box, wanted):
    """Return sorted coords in box=(x0,y0,z0,x1,y1,z1) whose block is in `wanted`."""
    x0, y0, z0, x1, y1, z1 = box
    found = []
    region_dir = Path(world_dir) / "region"
    if not region_dir.exists():
        alt = Path(world_dir) / "dimensions/minecraft/overworld/region"
        if alt.exists():
            region_dir = alt
    for rcx in range(x0 // 512, x1 // 512 + 1):
        for rcz in range(z0 // 512, z1 // 512 + 1):
            region_file = region_dir / f"r.{rcx}.{rcz}.mca"
            if not region_file.exists():
                continue
            for cx in range(max(rcx * 32, x0 // 16), min(rcx * 32 + 31, x1 // 16) + 1):
                for cz in range(max(rcz * 32, z0 // 16), min(rcz * 32 + 31, z1 // 16) + 1):
                    for x, y, z, name in chunk_blocks(region_file, cx, cz):
                        if x0 <= x <= x1 and y0 <= y <= y1 and z0 <= z <= z1 and name in wanted:
                            found.append([x, y, z])
    return sorted(found)
