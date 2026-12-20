import unittest

from check_combat import damage, verify_actions


class CombatTest(unittest.TestCase):
    def test_health_drops_ignore_regeneration(self):
        self.assertEqual(damage([20, 15.5, 16.5]), 4.5)
        self.assertEqual(damage([16.5, 17.5, 9.5, 10.5]), 8)
        for bad in ([], [20], [18, 19], [20, 15, 13], [20, float("nan")], [20, 0]):
            with self.assertRaises(ValueError):
                damage(bad)

    def test_both_clients_and_guard_are_required(self):
        players = [dict(name=name, entity=i, connected=True, position=[x, -60., 8.5], protocol=777)
                   for i, (name, x) in enumerate((("FieldTest", 4104.5), ("RidgeTest", 4106.5)), 1)]
        log = "".join(f'attribute Attack Speed for entity {p["name"]} is 37.6\n'
                      + p["name"] + ' has the following entity data: {id: "minecraft:diamond_sword", count: 1}\n'
                      for p in players)
        sword = 'RidgeTest has the following entity data: [minecraft:diamond_sword animation: "block" oldcombatmechanics:sword_consumable]\n'
        sample = dict(players=players, guarded=[20, 15.5], released=[18, 10])
        verify_actions(sample, log + sword * 2)
        for invalid in (log + sword, log + sword + sword.replace("block", "eat"),
                        log + sword + sword.replace("diamond_sword", "shield")):
            with self.assertRaises(ValueError):
                verify_actions(sample, invalid)
        with self.assertRaises(ValueError):
            verify_actions(dict(sample, guarded=[20, 12]), log + sword * 2)
        players[0]["connected"] = False
        with self.assertRaises(ValueError):
            verify_actions(sample, log + sword * 2)
