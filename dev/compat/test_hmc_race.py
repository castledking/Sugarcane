"""Negative controls for the isolated delayed-login and write-audit fixture."""
from contextlib import closing
import json
from pathlib import Path
import sqlite3
import tempfile
import unittest

import hmc_race
from check_hmc import player_uuid


class DelayedLoginTest(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.world = Path(temp.name).resolve()
        self.uid = player_uuid("FieldTest")
        self.expected = {self.uid: "HELMET=baseball_hat", player_uuid("RidgeTest"): "HELMET=frog_hat"}
        self.path = self.world / hmc_race.DB
        self.path.parent.mkdir(parents=True)
        with closing(sqlite3.connect(self.path)) as db:
            db.execute("CREATE TABLE race_writes (op TEXT, uuid TEXT, value TEXT)")
            db.executemany("INSERT INTO race_writes VALUES ('INSERT',?,?)", list(self.expected.items()) * 2)
            db.commit()
        self.before = dict(protocol=777, entity=1, positions=[[0, 0, 0]], online=True,
                           equipment=[], actions=[], windows=[], gui=[])
        self.evidence = dict(journal="delete", early_loads=0, held_ms=850, writes_at_start=2,
                             first_locked="SQLITE_BUSY", second_locked="SQLITE_BUSY", new_entity=2,
                             stale=self.before)
        self.join = f"UUID of player FieldTest is {self.uid}\nFieldTest joined the game\n"
        self.load = f"Run User Join for {self.uid}\n"
        self.log = ("RACE locked\n" + self.join + "logged in with entity id 1 at spawn\nFieldTest left the game\n"
                    + self.join + "logged in with entity id 2 at spawn\nRACE releasing\n" + self.load)

    def verify(self, log=None, **changes):
        (self.world / "restart-race.json").write_text(json.dumps({**self.evidence, **changes}))
        return hmc_race.verify(self.world, "restart", log or self.log, {"entity": 2}, self.uid, self.expected)

    def test_requires_late_single_load_for_same_uuid_and_new_entity(self):
        self.assertEqual(self.verify()["successful_loads"], 1)
        for edit in (dict(early_loads=1), dict(held_ms=3000), dict(writes_at_start=3), dict(first_locked="OK"),
                     dict(second_locked="OK"), dict(stale=dict(self.before, entity=2)),
                     dict(stale=dict(self.before, equipment=["hat"]))):
            with self.subTest(edit=edit), self.assertRaises(ValueError):
                self.verify(**edit)
        for log in (self.log + self.load, self.log.replace(self.uid, "other-user", 1),
                    self.log.replace("FieldTest left the game", ""), self.log + "SQLITE_BUSY",
                    self.log.replace("RACE releasing", self.load + "RACE releasing")):
            with self.subTest(log=log), self.assertRaises(ValueError):
                self.verify(log=log)

    def test_extra_save_rejected_even_if_last_rows_are_correct(self):
        with closing(sqlite3.connect(self.path)) as db:
            db.execute("INSERT INTO race_writes VALUES ('INSERT', ?, ?)", (self.uid, self.expected[self.uid]))
            db.commit()
        with self.assertRaises(ValueError):
            self.verify()

    def test_missing_and_wrong_profile_writes(self):
        with closing(sqlite3.connect(self.path)) as db:
            for command in ("UPDATE race_writes SET value='' WHERE rowid=1", "DELETE FROM race_writes WHERE rowid=1"):
                db.execute(command)
                db.commit()
                with self.assertRaises(ValueError):
                    self.verify()
