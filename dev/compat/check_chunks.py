"""Check on Canvas 26.4.1 that players see exactly the blocks that the server has, whoever compresses the chunks.

Three players, one of them with a hooked connection, travel between two places. The chunks there use every way in which
the game stores and sends sections, and their blocks change all the time. Every change is sent only once, so a player who
gets it before the chunk, or a chunk that is older than the change, stays wrong until the end. The check applies
everything a player is told, in the same order, and compares the result with the server. Then nothing changes anymore, and
chunks have to be the same bytes as those that the game writes on its own, compressed by workers or not.
After the restart anti-xray is on. Then only the diamonds may differ, and those inside of stone must.
"""
import argparse
import base64
from collections import Counter, defaultdict
import json
import os
from pathlib import Path
import re
import struct
import subprocess
import sys
import zlib

import yaml

import boot

sys.path.append(str(Path(__file__).resolve().parent.parent / "region-tests"))
from client import take

HERE = Path(__file__).resolve().parent
PLACES = (4104 // 16, 12296 // 16)
BOTTOM, SECTIONS = -64, 24


def run(root, phase, jars, delay, players):
    if phase == "first":
        properties = root / "server.properties"
        properties.write_text(properties.read_text().replace("compression-threshold=-1", "compression-threshold=256")
                              .replace("view-distance=3", "view-distance=5"))
    else:
        path = root / "config/paper-world-defaults.yml"
        config = yaml.safe_load(path.read_text())
        config["anticheat"]["anti-xray"].update({"enabled": True, "engine-mode": 1, "hidden-blocks": ["diamond_ore"], "max-block-height": 64})
        path.write_text(yaml.safe_dump(config))
    java = ["-Xmx1500M" if s.startswith("-Xmx") else "-XX:ActiveProcessorCount=4" if "ActiveProcessorCount" in s else s for s in boot.JAVA]
    cmd = boot.BOX + [root, "/lab", "--chdir", "/lab"]
    for source, name in ((HERE / "stock_players.py", "stock_players.py"), (HERE.parent / "region-tests/client.py", "client.py"),
                         (HERE / "chunk_players.py", "players.py")):
        cmd += ["--ro-bind", source, "/test/" + name]
    log = root.parent / (phase + ".log")
    with log.open("xb") as stream:
        result = subprocess.run(cmd + ["python3", "-Bu", "/test/players.py", phase] + java, stdout=stream, stderr=subprocess.STDOUT, timeout=200)
    return boot.summarize(log, result.returncode, jars)


def container(data, at, size, linear, largest):
    """One paletted container: the values, how it was stored, and where it ends."""
    bits, at = data[at], at + 1
    if not bits:
        value, rest = take(data[at:at + 5])
        return [value] * size, 0, at + min(5, len(data) - at) - len(rest)
    palette = None
    if bits <= largest:
        count, rest = take(data[at:at + 5])
        at += min(5, len(data) - at) - len(rest)
        palette = []
        for _ in range(count):
            value, rest = take(data[at:at + 5])
            at += min(5, len(data) - at) - len(rest)
            palette.append(value)
    each, mask, values = 64 // bits, (1 << bits) - 1, []
    longs = struct.unpack_from(f">{-(-size // each)}Q", data, at)
    for word in longs:
        for _ in range(each):
            values.append(word & mask)
            word >>= bits
    values = values[:size]
    return [palette[v] for v in values] if palette is not None else values, bits, at + 8 * len(longs)


def sections(data):
    """The state ids of a whole chunk from the bottom to the top, and the kinds of its sections."""
    at, blocks, kinds = 0, [], []
    for _ in range(SECTIONS):
        states, bits, at = container(data, at + 4, 4096, 4, 8)
        _, _, at = container(data, at, 64, 3, 3)
        blocks += states
        kinds.append(bits)
    if at != len(data):
        raise ValueError(f"{len(data) - at} bytes after the last section")
    return blocks, kinds


def chunk(data):
    """The sections of a chunk packet and everything after them."""
    count, rest = take(data)
    for _ in range(count):
        size, rest = take(take(rest)[1])
        rest = rest[8 * size:]
    size, rest = take(rest)
    return rest[:size], rest[size:]


def changes(kind, data):
    """Where blocks changed, counted as in sections(), and to what."""
    if kind == "block":
        place = struct.unpack_from(">Q", data)[0]
        y = (place & 0xFFF ^ 0x800) - 0x800
        yield (y - BOTTOM << 8) + ((place >> 12 & 15) << 4) + (place >> 38 & 15), take(data[8:])[0]
        return
    section = (struct.unpack_from(">Q", data)[0] & 0xFFFFF ^ 0x80000) - 0x80000
    count, rest = take(data[8:])
    for _ in range(count):
        change = shift = 0  # A VarLong
        while True:
            byte, rest = rest[0], rest[1:]
            change |= (byte & 127) << shift
            shift += 7
            if byte < 128:
                break
        x, z, y = change >> 8 & 15, change >> 4 & 15, change & 15
        yield ((section << 4) + y - BOTTOM << 8) + (z << 4) + x, change >> 12


def check(folder):
    report, wrong = json.loads((folder / "result.json").read_text()), []

    def need(ok, what):
        if not ok:
            wrong.append(what)

    for phase in ("first", "restart"):
        state, log = report[phase], (folder / (phase + ".log")).read_text(errors="replace")
        need(state["ready"] and state["stopped"] and not state["exit"] and not state["unsafe_diagnostics"], f"server state on {phase}")
        notes = json.loads((folder / "world-copy" / (phase + "-chunks.json")).read_text())
        need(notes["connected"] and "generated an exception" not in log and "Unhandled exception" not in log and "Error sending packet" not in log,
             f"clients or exceptions on {phase}")
        need(notes["compressed"], f"compression on {phase}")
        need(notes["repeated"] >= 18, f"only {notes['repeated']} compressed chunks were used again on {phase}")
        ids, truth, raw, stored = notes["ids"], {}, {}, set()
        for number in range(18):
            place = PLACES[number // 9] - 1 + number % 3, number // 3 % 3 - 1
            raw[place] = (folder / "world-copy" / f"{phase}-{number}.bin").read_bytes()
            truth[place], kinds = sections(raw[place])
            stored |= set(kinds)
        need({0, 4, 5, 6, 7, 8} < stored and max(stored) > 8, f"sections on {phase} only have {sorted(stored)} bits")

        def right(place, seen):
            """Whether a player sees what is there. With anti-xray, some diamonds look like the stone around them."""
            if seen == truth[place]:
                return True
            hides = {(ids["diamond"], ids["stone"], True), (ids["diamond"], ids["deepslate"], False)}
            return phase == "restart" and {(a, b, i >> 8 >= -BOTTOM) for i, (a, b) in enumerate(zip(truth[place], seen)) if a != b} <= hides

        for name, told in notes["told"].items():
            held, counts, quiet, finished = {}, Counter(), None, defaultdict(set)
            for kind, x, z, data in told:
                place = x, z
                if kind == "mark":
                    if data == "quiet":
                        for place, seen in held.items():
                            need(right(place, seen), f"{name} saw something else in {place} on {phase}, after {dict(counts)}")
                    quiet = data
                    continue
                counts[kind if quiet is None else f"{kind}, {quiet}"] += 1
                data = zlib.decompress(base64.b64decode(data))
                if kind == "chunk":
                    body, rest = chunk(data)
                    held[place] = sections(body)[0]
                    if quiet is None:
                        continue
                    finished[place].add(data)
                    need(right(place, held[place]), f"{name} got another chunk {place} on {phase}, {quiet}")
                    need(phase == "restart" or body == raw[place], f"{name} got other bytes for {place} on {phase}, {quiet}")
                    number = PLACES.index(min(PLACES, key=lambda p: abs(p - x))) * 9 + (z + 1) * 3 + (x + 1 - min(PLACES, key=lambda p: abs(p - x)))
                    need(all(f"Line {line} of {number}/{i}".encode() in rest for line in range(4) for i in range(4)), f"signs in {place} for {name} on {phase}")
                    if phase == "restart":
                        for y in (21, 22, 23, 24, -29, -28, -27, -26):
                            for i in range(16):
                                at = (y - BOTTOM << 8) + (6 + i // 4 << 4) + 6 + i % 4
                                need(truth[place][at] == ids["diamond"] and held[place][at] == ids["stone" if y > 0 else "deepslate"],
                                     f"{name} could see a hidden diamond in {place}, {quiet}")
                elif kind == "forget":
                    held.pop(place, None)
                elif place not in held:
                    need(False, f"{name} heard of {kind} in {place} before the chunk on {phase}, after {dict(counts)}")
                else:
                    for at, now in changes(kind, data):
                        held[place][at] = now
            need(set(finished) == set(truth) and all(len(v) == 1 for v in finished.values()),
                 f"finished chunks of {name} on {phase}: {[len(v) for v in finished.values()]}")
            need(counts["chunk"] > 60 and counts["blocks"] > 1000 and counts["block"] > 300 and counts["chunk, without workers"] >= 18
                 and counts["chunk, quiet"] >= 36, f"{name} on {phase} was only told {dict(counts)}")
            print(phase, name, dict(counts))
        need(re.search(r"compress-on-workers.*false", log), f"the setting on {phase}")
    return sorted(set(wrong), key=wrong.index)


if __name__ == "__main__":
    os.umask(0o077)
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    for name in ("server", "mojang", "eula", "libraries", "out"):
        parser.add_argument(name, type=lambda value: Path(value).resolve())
    parser.add_argument("--packet-plugins", type=lambda value: Path(value).resolve(), nargs="+", default=[],
                        help="plugins that hook every connection. Nothing may change with them")
    args = parser.parse_args()
    args.out.mkdir(mode=0o700)
    classes, jar = args.out / "classes", args.out / "ChunkProbe.jar"
    cp = os.pathsep.join(map(str, sorted(args.libraries.rglob("*.jar"))))
    subprocess.run(["javac", "-proc:none", "--release", "25", "-cp", cp, "-d", classes, HERE / "ChunkProbe.java"], check=True)
    (classes / "plugin.yml").write_text("name: ChunkProbe\nversion: '1'\nmain: lab.ChunkProbe\napi-version: '26.4'\n"
                                        "folia-supported: true\ncommands: {chunkprobe: {}}\n")
    subprocess.run(["jar", "--create", "--file", jar, "--date=2026-01-01T00:00:00Z", "-C", classes, "."], check=True)
    args.jars, args.region, args.players, args.delay, args.profiles, args.auto = [jar, *args.packet_plugins], True, True, 0, None, True
    args.out = args.out / "run"
    boot.main(args, runner=run)
    problems = check(args.out)
    if problems:
        raise SystemExit(f"FAIL {len(problems)}: " + "; ".join(p[:300] for p in problems[:12]))
    print("PASS players see the blocks that the server has, whoever compresses the chunks")
