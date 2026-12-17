"""Fingerprint what the plugin loader sees. This command never loads or authorizes a plugin."""
from hashlib import sha256
from pathlib import Path
from struct import pack
import sys
from zipfile import ZipFile


def fingerprint(path):
    result = sha256()
    with ZipFile(path) as jar:
        entries = [entry for entry in jar.infolist() if not entry.is_dir()]
        if not entries or len(entries) > 16384 or len({entry.filename for entry in entries}) != len(entries):
            raise ValueError("empty, duplicate or excessive jar entries")
        if sum(entry.file_size for entry in entries) > 128 << 20:
            raise ValueError("uncompressed jar exceeds 128 MiB")
        for item in entries:
            name = item.filename.encode()
            result.update(pack(">I", len(name)))
            result.update(name)
            result.update(pack(">Q", item.file_size))
            with jar.open(item) as src:
                while block := src.read(65536):
                    result.update(block)
    return result.hexdigest()


if __name__ == "__main__":
    if len(sys.argv) < 2:
        sys.exit("Usage: python3 fingerprint.py plugin.jar [...]")
    for path in map(Path, sys.argv[1:]):
        print(fingerprint(path), path)
