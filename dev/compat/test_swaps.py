"""Check that reload credit requires client visibility, actual dispatch and removal."""
import copy
import unittest

from check_swaps import NAMES, verify_hot, verify_items


class SwapEvidence(unittest.TestCase):
    def setUp(self):
        self.log = ("[Allium] Enabling Allium\n[Allium] Disabling Allium\n[Allium] Allium disabled.\n" * 3
                    + "FieldTest issued server command: /sm pm reload Allium\n" * 2
                    + "".join("[Allium] HOTPROBE " + name + "\n" for name in NAMES))
        self.sample = {}
        for stage, key in enumerate(("before", "next", "original")):
            self.sample[key] = [
                dict(connected=True, position=[4104.5 + i * 8192, -60, 8.5], trees=[False, True, False][:stage + 1],
                     seen=[f"extra AlliumRevisionB-{name} text"] if stage == 1 else [])
                for i, name in enumerate(NAMES)
            ]

    def test_reload_requires_dispatch_and_tree_rollback(self):
        verify_hot(self.sample, self.log, True)
        for stage, change in [("next", dict(seen=[])), ("next", dict(trees=[False, False])),
                              ("original", dict(trees=[False, True, False, True])), ("before", dict(connected=False))]:
            sample = copy.deepcopy(self.sample)
            sample[stage][1].update(change)
            with self.assertRaises(ValueError):
                verify_hot(sample, self.log, True)
        with self.assertRaises(ValueError):
            verify_hot(self.sample, self.log + "[Allium] HOTPROBE FieldTest\n", True)

    def test_items_require_persisted_amount_and_matching_bar_removal(self):
        log = ""
        for player, xp in zip(NAMES, (160, 315)):
            log += (f"[MaterialProbe] TOME {player} amount={xp} xp=0\n"
                    f"[MaterialProbe] TOME {player} amount=0 xp={xp}\n") * 2
            log += f"[MaterialProbe] ENCHANT {player} 0 3 2 0 3\n[MaterialProbe] BARS {player} GRAY_DYE BELL\n"
        sample = self.sample["next"]
        for row in sample:
            row.update(windows=[[1, 0], [2, 0]], bars=[[0, "a"], [1, "a"]])
        verify_items(sample, log, False)
        for bad in (log.replace("amount=315", "amount=160"), log.replace("GRAY_DYE", "AIR"),
                    log.replace("0 3 2", "0 3 0")):
            with self.assertRaises(ValueError):
                verify_items(sample, bad, False)
        sample[0]["bars"][1][1] = "b"
        with self.assertRaises(ValueError):
            verify_items(sample, log, False)
