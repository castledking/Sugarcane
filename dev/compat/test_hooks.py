"""Regression checks for the two-client hook evidence."""
import unittest

from check_hooks import NAMES, verify_actions


class HookTests(unittest.TestCase):
    def setUp(self):
        self.sample = dict(distant=[[4104.5, -60, 8.5], [12296.5, -60, 8.5]],
                           clients=[dict(connected=True, position=[4104.5, -60, z]) for z in (8.5, 10.5)],
                           replies={"self": [["Resolved=member-" + name] for name in NAMES],
                                    "other": [["extra member-" + name + " text"] for name in reversed(NAMES)]})
        self.log = "Successfully registered internal expansion: sugarprobe [1.7.1]\n"
        for template in ("BREAK {} stone result=false after=STONE", "BREAK {} dirt result=true after=AIR",
                         "TAG before {}=false", "STRIKE FieldTest damage=1.0",
                         "TAG after {}=true", "TAG expired {}=false"):
            for name in NAMES if "{}" in template else ("FieldTest",):
                self.log += "[HookProbe] " + template.format(name) + "\n"

    def test_requires_persisted_protection_and_combat_expiry(self):
        verify_actions(self.sample, self.log, False)
        for altered in (self.log.replace("after=STONE", "after=AIR"), self.log.replace("damage=1.0", "damage=0.0"),
                        self.log.replace("TAG expired RidgeTest=false", "TAG expired RidgeTest=true"),
                        self.log.replace("TAG after FieldTest=true", "TAG after FieldTest=false"),
                        self.log + self.log.splitlines()[-1],
                        self.log + "Region flag deny-block-break set on '__global__' to '[STONE]'"):
            with self.assertRaises(ValueError):
                verify_actions(self.sample, altered, False)

    def test_requires_separate_player_identities(self):
        self.sample["replies"]["other"].reverse()
        with self.assertRaises(ValueError):
            verify_actions(self.sample, self.log, False)

    def test_requires_arrival(self):
        self.sample["clients"][1]["connected"] = False
        with self.assertRaises(ValueError):
            verify_actions(self.sample, self.log, False)
