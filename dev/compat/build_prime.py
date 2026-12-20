"""Build only the original PrimeSeller 3.0.1 lab fixture and the payment observer. JDK 25."""
import argparse
import hashlib
import os
from pathlib import Path
import subprocess
import tarfile
from zipfile import ZipFile, ZipInfo, ZIP_DEFLATED

from check_prime import ORIGINAL_PINS

SOURCE = "db0170c0d0bfbd6ade9760c0aa4be53627d34cef957e954942efaced5608aa3b"
ROOT = "primeseller-e38de220640e4a6c05477095da4a728d896e0613/src/main/"
PROBE = """name: PrimeOwner
version: '1.0'
main: lab.PrimeOwner
depend: [CoinsEngine]
api-version: '1.21'
folia-supported: true
"""


def write(archive, name, data):
    info = ZipInfo(name, (1980, 2, 1, 0, 0, 0))
    info.compress_type = ZIP_DEFLATED
    info.external_attr = 0o100644 << 16
    archive.writestr(info, data)


def verify(path, expected):
    if hashlib.sha256(path.read_bytes()).hexdigest() != expected:
        raise ValueError(f"Unexpected build {path.name}. Do not change pins to bypass this check.")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("archive", type=Path)
    parser.add_argument("output", type=Path)
    parser.add_argument("compile_path", help="Classpath for the upstream plugin")
    parser.add_argument("observer_path", help="Classpath for PrimeOwner on the 26.4.1 test server")
    args = parser.parse_args()
    verify(args.archive, SOURCE)
    out = args.output.resolve()
    out.mkdir(mode=0o700)
    with tarfile.open(args.archive, "r:gz") as tar:
        for entry in tar:
            if not entry.isfile() or not entry.name.startswith(ROOT):
                continue
            target = out / "sources" / entry.name[len(ROOT):]
            if not target.resolve().is_relative_to(out / "sources"):
                raise ValueError("Unexpected source path")
            target.parent.mkdir(parents=True, exist_ok=True)
            target.write_bytes(tar.extractfile(entry).read())
    classes = out / "classes"
    sources = sorted((out / "sources/java").rglob("*.java"))
    subprocess.run(["javac", "-encoding", "UTF-8", "-g", "-proc:none", "--release", "21",
                    "-cp", args.compile_path, "-d", classes, *sources], check=True)
    plugin = out / "PrimeSeller-3.0.1.jar"
    with ZipFile(plugin, "x") as jar:
        write(jar, "META-INF/MANIFEST.MF", b"Manifest-Version: 1.0\r\n\r\n")
        for root in (classes, out / "sources/resources"):
            for file in sorted(root.rglob("*")):
                if not file.is_file():
                    continue
                data = file.read_bytes()
                if file.name == "plugin.yml":
                    # Same expansion as the upstream processResources task.
                    data = data.replace(b"${group}", b"me.byteswing.primeseller")
                    data = data.replace(b"${name}", b"PrimeSeller").replace(b"${version}", b"3.0.1")
                write(jar, file.relative_to(root).as_posix(), data)
    verify(plugin, ORIGINAL_PINS["PrimeSeller"])
    probe = out / "observer"
    subprocess.run(["javac", "-encoding", "UTF-8", "-proc:none", "-cp", args.observer_path, "-d", probe,
                    Path(__file__).with_name("PrimeOwner.java")], check=True)
    (probe / "plugin.yml").write_text(PROBE)
    observer = out / "PrimeOwner.jar"
    subprocess.run(["jar", "--create", "--file", observer, "--date=2025-01-01T00:00:00Z", "-C", probe, "lab",
                    "-C", probe, "plugin.yml"], check=True)
    verify(observer, ORIGINAL_PINS["PrimeOwner"])
    print("Matched both fixture hashes")


if __name__ == "__main__":
    os.umask(0o077)
    main()
