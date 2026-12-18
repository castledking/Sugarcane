"""The same evidence must fail on lost rewards, duplicates or missed interactions."""
import unittest

from check_rewards import score


class Rewards(unittest.TestCase):
    def setUp(self):
        self.trace = "[LP] Set daily.claim to true for ridgetest in context global.\n"+(
            "issued server command: /advancedkits:kit Snowman\nissued server command: /daily\n"*2)
        self.data = {"online": [True, True]}
        for key in ("kit", "kit_again", "daily", "daily_again", "skills"):
            x = 4104.5 if key.startswith("kit") else 12296.5
            self.data[key] = dict(position=[x, -60.0, 8.5], menu=True, clicked=key.startswith("daily"))
        self.a = [[("minecraft:snowball", 1)], 1, 1234]
        self.b = [[("minecraft:diamond", 1)], 0, 0]

    def check(self):
        return score(self.data, self.trace, self.a, self.b)["passed"]

    def test_one_reward_of_each_type(self):
        self.assertTrue(self.check())

    def test_consumed_cooldown_without_item(self):
        self.a[0] = []
        self.assertFalse(self.check())

    def test_double_payment_and_missing_cooldown(self):
        self.b[0] = [("minecraft:diamond", 2)]
        self.assertFalse(self.check())
        self.b[0] = [("minecraft:diamond", 1)]
        self.a[2] = 0
        self.assertFalse(self.check())

    def test_an_old_item_cannot_hide_a_missing_click(self):
        self.data["daily_again"]["clicked"] = False
        self.assertFalse(self.check())

    def test_failed_permission_assignment_is_not_a_plugin_failure(self):
        self.trace = self.trace.replace("to true", "to false")
        with self.assertRaises(ValueError):
            self.check()

    def test_owner_error_still_fails_with_both_rewards(self):
        self.trace += "[SugarcaneLegacy] DailyRewardsPlus schedule owner=unknown"
        self.assertFalse(self.check())

    def test_wrong_position_is_not_a_plugin_failure(self):
        self.data["skills"]["position"][0] = 4104.5
        with self.assertRaises(ValueError):
            self.check()


if __name__ == "__main__":
    unittest.main()
