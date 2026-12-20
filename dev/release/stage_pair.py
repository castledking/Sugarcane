"""Check and stage a numbered 26.x Paper and Canvas pair without publishing it."""
import argparse
import hashlib
from pathlib import Path
import re
import shutil
import tempfile
from zipfile import ZipFile

GROUP = {"paper": "io.papermc.paper", "canvas": "io.canvasmc.canvas"}


def sha256(path):
    with path.open("rb") as stream:
        return hashlib.file_digest(stream, "sha256").hexdigest()


def check(path, version, flavor, build):
    with ZipFile(path) as jar:
        versions = jar.read("META-INF/versions.list").decode().splitlines()
        if len(versions) != 1 or versions[0].split("\t")[1:] != [version, f"{version}/{flavor}-{version}.jar"]:
            raise ValueError(f"Expected {flavor} {version} server in {path}")
        libraries = [row.split("\t") for row in jar.read("META-INF/libraries.list").decode().splitlines()]
        apis = [row for row in libraries if any(f":{name}-api:" in row[1] for name in GROUP)]
        expected = f"{GROUP[flavor]}:{flavor}-api:{version}.build.{build}-"
        if len(apis) != 1 or not apis[0][1].startswith(expected):
            raise ValueError(f"Expected exactly one {expected}<channel> in {path}")
        digest, _, member = apis[0]
        with jar.open("META-INF/libraries/" + member) as stream:
            if hashlib.file_digest(stream, "sha256").hexdigest() != digest:
                raise ValueError(f"Bundled API checksum mismatch in {path}")
        return jar.read("META-INF/download-context").decode().split()[0]


def stage(version, build, paper, canvas, out):
    if not re.fullmatch(r"26\.\d+(?:\.\d+)?", version) or build < 1:
        raise ValueError("Expected a 26.x version and positive build number")
    if out.exists():
        raise FileExistsError(out)
    with tempfile.TemporaryDirectory(dir=out.parent) as temp:
        folder = Path(temp) / "pair"
        folder.mkdir()
        pins, sums = set(), []
        for flavor, source in (("paper", paper), ("canvas", canvas)):
            dest = folder / f"Sugarcane-{version}-{flavor}-{build}.jar"
            shutil.copyfile(source, dest)
            pins.add(check(dest, version, flavor, build))
            sums.append(f"{sha256(dest)}  {dest.name}\n")
        if len(pins) != 1 or not re.fullmatch("[a-f0-9]{64}", next(iter(pins))):
            raise ValueError("Expected a shared Minecraft SHA-256")
        (folder / "SHA256SUMS").write_text("".join(sums))
        folder.rename(out)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("version")
    parser.add_argument("build", type=int)
    for name in ("paper", "canvas", "out"):
        parser.add_argument(name, type=Path)
    stage(**vars(parser.parse_args()))
