import unittest

from check_hearts import PLAYERS, STAGES, expected_rows, verify_actions, verify_reply


def count(value):
    text = (str(value) + " ").encode()
    return [(b"LifeStealZ You currently have hearts!\x08\x00\x04text\x00" + bytes([len(text)]) + text + b"\x00").hex()]


class HeartChecks(unittest.TestCase):
    def setUp(self):
        self.log = "System chat: RidgeTest was slain by FieldTest\n"
        self.sample = dict(phase="first", attacker="FieldTest", defender="RidgeTest",
                           combat_positions=[[4104.5, -60, 8.5], [4106.5, -60, 8.5]],
                           pre_attack=[dict(hp=20, respawns=1), dict(hp=20, respawns=2)],
                           clients=[dict(name="FieldTest", hp=[20, 18, 20, 22], connected=True, entity=1, respawns=1),
                                    dict(name="RidgeTest", hp=[20, 18, 20, 0, 18], connected=True, entity=2, respawns=3)])
        heart = ('[{Slot: 0b, id: "minecraft:nether_star", count: 1, "lifestealz:customitemid": "defaultheart", '
                 '"lifestealz:customheartvalue": 1, ...}]')
        for label, hp in zip(STAGES, [(20, 20), (18, 18), (20, 20), (22, 18)]):
            self.sample[label] = dict(sqlite=expected_rows(dict(zip(PLAYERS, hp))),
                                      replies=[count(value // 2) for value in hp],
                                      positions=[[4104.5, -60, 8.5], [12296.5, -60, 8.5]])
            for name, value in zip(PLAYERS, hp):
                stock = "[]"
                if label == "after_withdraw":
                    self.log += name + " issued server command: /withdrawheart 1\n"
                    stock = heart
                self.log += (name + " issued server command: /hearts\n"
                             f"The base value of attribute Max Health for entity {name} is {value}.0\n"
                             f"{name} has the following entity data: {stock}\n")
        self.saved = self.sample["after_pvp"]["sqlite"]
        verify_actions("first", self.sample, self.log, self.saved)

    def test_failed_intermediate_write_cannot_be_hidden_by_later_saves(self):
        self.sample["after_withdraw"]["sqlite"][0][-1] = 20
        with self.assertRaisesRegex(ValueError, "persisted heart count"):
            verify_actions("first", self.sample, self.log, self.saved)

    def test_duplicate_item_wrong_recipient_or_missed_death(self):
        for invalid in [self.log.replace("count: 1", "count: 2"), self.log.replace("by FieldTest", "by RidgeTest")]:
            with self.assertRaises(ValueError):
                verify_actions("first", self.sample, invalid, self.saved)
        self.sample["clients"][1]["hp"] = [20, 18, 20, 18]
        with self.assertRaises(ValueError):
            verify_actions("first", self.sample, self.log, self.saved)

    def test_reply_and_shutdown_are_independent(self):
        for wrong in [[], count(10), count(9) * 2]:
            with self.assertRaises(ValueError):
                verify_reply(wrong, 18)
        with self.assertRaisesRegex(ValueError, "Shutdown"):
            verify_actions("first", self.sample, self.log, self.sample["start"]["sqlite"])
