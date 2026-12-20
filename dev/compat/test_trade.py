"""Require inventory evidence for both players and both item types."""
import unittest

from check_trade import inventory


class TradeEvidence(unittest.TestCase):
    def setUp(self):
        self.rows = [
            "System chat: No items were found on player FieldTest",
            "System chat: Found 2 matching item(s) on player FieldTest",
            "System chat: Found 3 matching item(s) on player RidgeTest",
            "System chat: No items were found on player RidgeTest",
        ]

    def test_accepted_trade_counts(self):
        self.assertEqual(inventory("\n".join(self.rows)), [0, 2, 3, 0])

    def test_missing_duplicate_and_wrong_recipient(self):
        for bad in (self.rows[:-1], self.rows + self.rows, self.rows[:2] * 2):
            with self.subTest(rows=bad), self.assertRaises(ValueError):
                inventory("\n".join(bad))

    def test_messages_are_insufficient(self):
        with self.assertRaises(ValueError):
            inventory("TradePro has started successfully!\nThe trade was successful!")
