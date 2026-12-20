import struct
import unittest

from check_ajneb import inventory, xp_total
from trade_players import Trader


class AjnebTests(unittest.TestCase):
    def test_saved_experience_is_unique(self):
        tag = b"\x03\x00\x07XpTotal" + struct.pack(">i", 50)
        self.assertEqual(xp_total(b"other" + tag + b"data"), 50)
        for data in (b"", tag + tag):
            with self.assertRaises(ValueError):
                xp_total(data)

    def test_distinct_inventory_probes(self):
        row = "System chat: Found 5 matching item(s) on player {}\n"
        text = row.format("FieldTest") * 2 + row.format("RidgeTest") * 2
        self.assertEqual(inventory(text), [5, 5, 5, 5])
        with self.assertRaises(ValueError):
            inventory(text.replace("RidgeTest", "FieldTest"))

    def test_window_revision_does_not_replace_protocol_state(self):
        player = Trader("FieldTest")
        player.state = "play"
        player.observe_play(61, bytes([1, 5]))
        player.observe_play(19, bytes([1, 4, 90]))
        self.assertEqual(player.state, "play")
        self.assertEqual(player.menu_state, 4)
        player.observe_play(18, bytes([1]))
        player.observe_play(61, bytes([2, 4]))
        player.observe_play(19, bytes([2, 7, 81]))
        self.assertEqual(player.windows, [(1, 5), (2, 4)])
        self.assertEqual(player.menu_state, 7)
        self.assertEqual(player.slots, 81)
