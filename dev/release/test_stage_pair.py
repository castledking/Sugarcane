import hashlib
from pathlib import Path
import tempfile
from unittest import TestCase
from zipfile import ZipFile

from stage_pair import GROUP, sha256, stage


class PairTests(TestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.root = Path(tmp.name)
        self.out = self.root / "out"
        self.paper = self.launcher("paper")
        self.canvas = self.launcher("canvas")

    def launcher(self, flavor, api="26.4.1.build.16-alpha", pin="a", damaged=False):
        target = self.root / f"{flavor}.jar"
        with ZipFile(target, "w") as jar:
            jar.writestr("META-INF/versions.list", f"hash\t26.4.1\t26.4.1/{flavor}-26.4.1.jar\n")
            digest = hashlib.sha256(b"data").hexdigest()
            jar.writestr("META-INF/libraries.list", f"{digest}\t{GROUP[flavor]}:{flavor}-api:{api}\tapi.jar\n")
            jar.writestr("META-INF/libraries/api.jar", b"corrupt" if damaged else b"data")
            jar.writestr("META-INF/download-context", pin * 64 + "\turl\tmojang.jar")
        return target

    def test_identity_checksums_and_no_overwrite(self):
        stage("26.4.1", 16, self.paper, self.canvas, self.out)
        for src in (self.paper, self.canvas):
            dest = self.out / f"Sugarcane-26.4.1-{src.stem}-16.jar"
            self.assertEqual(src.read_bytes(), dest.read_bytes())
            self.assertIn(f"{sha256(src)}  {dest.name}\n", (self.out / "SHA256SUMS").read_text())
        with self.assertRaises(FileExistsError):
            stage("26.4.1", 16, self.paper, self.canvas, self.out)

    def test_mismatches_publish_neither_file(self):
        for change in ({"api": "26.4.1.local-SNAPSHOT"}, {"api": "26.4.1.build.15-alpha"},
                       {"damaged": True}, {"pin": "b"}):
            with self.subTest(change=change), self.assertRaises(ValueError):
                stage("26.4.1", 16, self.paper, self.launcher("canvas", **change), self.out)
            self.assertFalse(self.out.exists())
        with self.assertRaises(ValueError):
            stage("26.4.1", 16, self.canvas, self.paper, self.out)
        self.assertFalse(self.out.exists())
