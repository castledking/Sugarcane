import unittest
from copy import deepcopy

from boot import is_reviewed_teams
from check_teams import verify_actions


class TeamSamples(unittest.TestCase):
    def test_pin_is_exact(self):
        meta = dict(name="BetterTeams", version="5.1.9", async_only_eligible=True)
        pin = "feda6a5f39ab8de62614b4e176bcb8f1a7050e91c493c7f78651ade7964787d5"
        self.assertTrue(is_reviewed_teams(None, meta, lambda _: pin))
        self.assertFalse(is_reviewed_teams(None, meta, lambda _: "0" * 64))
        for change in (dict(name="Other"), dict(version="5.1.8"), dict(async_only_eligible=False)):
            self.assertFalse(is_reviewed_teams(None, meta | change, lambda _: pin))

    def test_restart_requires_delivery_and_fresh_state(self):
        red = b"\x00\x05Cedar\x08\x00\x05color\x00\x07#D734A3\x08\x00\x04text\x00\x13ColorProbeFieldTest"
        green = b"\x08\x00\x05color\x00\x0adark_green\x08\x00\x04text\x00\x13ColorProbeRidgeTest"
        sample = dict(clients=[dict(connected=True, position=[x, -60, 8.5], expired=[], chat=[red.hex(), green.hex()])
                               for x in (4104.5, 12296.5)],
                      replies=dict(left=[[125, "You have left the team"]], after=[["extra result=-end text"], ["extra Cedar text"]],
                                   lookup=[["extra result=2-end text"], ["extra result=#d734a3-end text"]],
                                   info=[["Name: Cedar"], ["Name: Cedar"]],
                                   identity=[["extra Cedar/2 text"], ["extra Cedar/2 text"]],
                                   check=[["Your color is currently: #D734A3"], ["Your color is currently: dark_green"]]))
        verify_actions(sample, False)
        for key, value in [("connected", False), ("expired", ["has expired"]),
                           ("chat", [red.hex(), red.hex()]), ("chat", [red.hex(), (b"\x00\x05Cedar" + green).hex()]),
                           ("chat", [red.replace(b"D734A3", b"D734A4").hex(), green.hex()])]:
            broken = deepcopy(sample)
            broken["clients"][1][key] = value
            with self.assertRaises(ValueError):
                verify_actions(broken, False)
        sample["replies"]["after"][0] = ["extra result=Cedar-end text"]
        with self.assertRaises(ValueError):
            verify_actions(sample, False)
