"""Negative controls for the protocol 779 potion event and packet verifier."""
import unittest
from unittest.mock import patch

import check_potions


def trace():
    events = [
        [0, "splash_potion", "entity", 3, 74], [1, "splash_potion", "entity", 4, 74],
        [5, "splash_potion", "pickup", 3, 2, 1], [6, "splash_potion", "pickup", 4, 2, 1],
        [100, "veto", "use", 1, 0], [400, "first", "use", 2, 0],
        [410, "first", "entity", 6, 110], [600, "early", "use", 3, 0],
        [1800, "after", "use", 4, 0], [1810, "after", "entity", 7, 110],
        [3200, "interrupted", "use", 5, 0], [3400, "release", "action", 6],
        [4200, "drink", "use", 7, 0], [7500, "swap", "action", 8], [7510, "swap", "slot", 45, 2],
        [8100, "offhand", "use", 9, 1], [8110, "offhand", "entity", 8, 111],
        [8120, "offhand", "slot", 45, 1], [8300, "retry", "use", 10, 1],
        [8310, "retry", "slot", 45, 1], [9630, "return", "action", 8], [9640, "return", "slot", 45, 0],
    ]
    for start, stage, item in ((410, "first", "splash_potion"), (1810, "after", "splash_potion"),
                               (5800, "drink", "potion"), (8110, "offhand", "lingering_potion")):
        events.append([start, stage, "cooldown", "minecraft:" + item, 20])
        events.append([start + 990, stage, "cooldown", "minecraft:" + item, 0])
    return dict(name="FieldTest", position=[4104.5, -60., 8.5], entity=2, protocol=779,
                connected=True, events=sorted(events))


class PotionChecks(unittest.TestCase):
    def check(self, player):
        events = ("veto SPLASH_POTION id=5", "launch SPLASH_POTION id=6", "launch SPLASH_POTION id=7",
                  "consume POTION", "launch LINGERING_POTION id=8")
        log = "".join(f"[PotionProbe] FieldTest {event}\n" for event in events)
        with patch.object(check_potions, "inventory", return_value={}):
            return check_potions.verify_actions(player, "restart", log)

    def test_complete(self):
        self.assertEqual(self.check(trace())["consume_ms"], 1600)

    def test_wrong_recipient(self):
        player = trace()
        player["events"][2][4] = 1
        with self.assertRaisesRegex(ValueError, "pickup"):
            self.check(player)

    def test_cancelled_projectile_seen(self):
        player = trace()
        player["events"].insert(5, [101, "veto", "entity", 5, 110])
        with self.assertRaisesRegex(ValueError, "projectile"):
            self.check(player)

    def test_premature_drink_cooldown(self):
        player = trace()
        for e in player["events"]:
            if e[1:3] == ["drink", "cooldown"]:
                e[0] -= 1500
        with self.assertRaisesRegex(ValueError, "before consumption"):
            self.check(player)

    def test_offhand_lost_two(self):
        player = trace()
        next(e for e in player["events"] if e[1:3] == ["retry", "slot"])[4] = 0
        with self.assertRaisesRegex(ValueError, "off-hand"):
            self.check(player)

    def test_no_expiry(self):
        player = trace()
        player["events"] = [e for e in player["events"] if e[0] != 1400]
        with self.assertRaisesRegex(ValueError, "cooldown"):
            self.check(player)
