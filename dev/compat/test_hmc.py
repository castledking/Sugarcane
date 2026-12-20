"""Offline regression checks for the HMCCosmetics packet and SQLite verifier."""
from contextlib import closing
import json
from pathlib import Path
import sqlite3
import tempfile
import unittest

from check_hmc import MARKER, player_uuid, verify_actions, verify_log, verify_storage


class HatTest(unittest.TestCase):
    def setUp(self):
        self.user = player_uuid("FieldTest")
        self.log = ("Run User Join for " + self.user + "\n"
                    + "FieldTest issued server command: /cosmetics\n" * 2
                    + "FieldTest has the following entity data: []\nFieldTest left the game\n")
        gui = []
        for win in (1, 2):
            gui.append([19, win, (bytes([win, 1, 90]) + b"Baseball Hat Frog Hat").hex()])
            for slot, label in ((2, b"Baseball Hat"), (3, b"Frog Hat")):
                gui.append([21, win, (bytes([win, 2, 0, slot]) + label).hex()])
        self.hat = (b"\x05\x01Baseball Hat\x00hibiscuscommons:owner\x00$" + self.user.encode()
                    + b"hmccosmetics:cosmetic\x00\x0cbaseball_hat").hex()
        self.sample = dict(online=True, protocol=777, entity=1, positions=[[4104.5, -60., 8.5]],
                           gui=gui, actions=[["click", 1, 2], ["close", 1]], windows=[[1, 5], [2, 5]],
                           messages=[], equipment=[["click", 1, self.hat], ["close", 1, self.hat]])

    def check(self, phase="first", case="granted", **edits):
        return verify_actions(dict(self.sample, **edits), "FieldTest", phase, case, False, self.log)

    def test_both_windows_and_correct_slot(self):
        self.check()
        for edit in (dict(windows=[[1, 5]]), dict(gui=self.sample["gui"][:-1]),
                     dict(actions=[["click", 1, 3], ["close", 1]]), dict(online=False)):
            with self.assertRaises(ValueError):
                self.check(**edit)

    def test_hat_owner_and_restoration(self):
        self.check("restart", equipment=[["open", 1, self.hat], ["click", 1, "0500"]])
        wrong = self.hat.replace(self.user.encode().hex(), player_uuid("RidgeTest").encode().hex())
        for entity, payload in ((2, self.hat), (1, wrong), (1, "0500")):
            with self.assertRaises(ValueError):
                self.check(equipment=[["click", entity, payload], ["close", 1, self.hat]])
        for missing in ([["open", 1, self.hat]], [["click", 1, "0500"]]):
            with self.assertRaises(ValueError):
                self.check("restart", equipment=missing)

    def test_denial_needs_client_reply_and_no_equipment(self):
        denied = [b"You do not have permission for this cosmetic!".hex()]
        self.check(case="denied", messages=denied, equipment=[])
        with self.assertRaises(ValueError):
            self.check(case="denied", messages=denied)
        with self.assertRaises(ValueError):
            self.check(case="denied", equipment=[])

    def test_online_stop_requires_server_disconnect_and_no_quit(self):
        def check(log, disconnect):
            return verify_actions(dict(self.sample, disconnect=disconnect), "FieldTest", "first", "granted",
                                  False, log, stop_online=True)

        log = self.log.partition("FieldTest left the game")[0]
        disconnect = b"\x08\x00\x0dServer closed".hex()
        check(log, disconnect)
        for bad, payload in ((self.log, disconnect), (log + "FieldTest lost connection", disconnect),
                             (log, None), (log, b"Timed out".hex()), (log, disconnect + "ff")):
            with self.assertRaises(ValueError):
                check(bad, payload)

    def test_join_adapter_runs_once(self):
        log = "\n".join([MARKER, "Admitted HMCCosmetics v2.9.3 using experimental OWNER_AND_ASYNC",
                         "Successfully Enabled HMCCosmetics", "Data storage is set to sqlite",
                         "16 Cosmetics Successfully Setup", "4 Menus Successfully Setup",
                         "1 Wardrobes Successfully Setup", "Saved all player data",
                         "Run User Join for 1", "Run User Join for 2", "Running Cosmetic Click Type",
                         "Running Cosmetic Click Type"])
        verify_log(log, "granted", False)
        sequence = ["Stopping the server", "[RegionShutdownThread] Scheduler halted", "Stopping server",
                    "[HMCCosmetics] Disabling HMCCosmetics v2.9.3", "[RegionShutdownThread] Removing players",
                    "[RegionShutdownThread] Players removed", "Saved all player data"]
        online = log.replace("Saved all player data", "\n".join(sequence))
        verify_log(online, "granted", False, stop_online=True)
        for bad in (log, online.replace("Players removed", "timed out"),
                    online.replace("Scheduler halted", "Removing players")):
            with self.assertRaises(ValueError):
                verify_log(bad, "granted", False, stop_online=True)
        for bad in (log.replace(MARKER, ""), log + MARKER, log + "owner=unknown", log + "Could not pass event"):
            with self.assertRaises(ValueError):
                verify_log(bad, "granted", False)

    def test_denied_rows_and_restart_database(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            rows = {self.user: "", player_uuid("RidgeTest"): ""}
            first = root / "first-db.json"
            first.write_text(json.dumps(rows))
            verify_storage(root, "first", "denied", False)
            with self.assertRaises(ValueError):
                verify_storage(root, "first", "granted", False)
            first.write_text("{}")
            with self.assertRaises(ValueError):
                verify_storage(root, "first", "denied", False)
            (root / "restart-db.json").write_text(json.dumps(rows))
            db = root / "world-copy/plugins/HMCCosmetics/database.db"
            db.parent.mkdir(parents=True)
            with closing(sqlite3.connect(db)) as session:
                session.execute("create table COSMETICDATABASE (UUID text, COSMETICS text)")
                session.executemany("insert into COSMETICDATABASE values (?, ?)", rows.items())
                session.commit()
                verify_storage(root, "restart", "granted", False)
                session.execute("update COSMETICDATABASE set COSMETICS = 'HELMET=frog_hat'")
                session.commit()
                with self.assertRaises(ValueError):
                    verify_storage(root, "restart", "granted", False)
