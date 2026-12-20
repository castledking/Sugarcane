"""Checkout messages alone must never establish a successful purchase."""
from pathlib import Path
import json
from tempfile import TemporaryDirectory
import unittest

from check_shop import check_transactions, check_player


def log():
    lines = []
    for label, value, qty in (("setup", "2,000", 0), ("bought", "1,000", 8), ("sold", "1,100", 0)):
        inventory = "No items were found on player FieldTest" if not qty else "Found 8 matching item(s) on player FieldTest"
        lines.extend(["COUNT " + label, inventory, f"FieldTest's balance: ${value}.",
                      "No items were found on player RidgeTest", "RidgeTest's balance: $0."])
        if label == "setup":
            lines.append("[ShopGUIPlus] FieldTest bought 8 x Diamond for $1,000 from ores shop")
        elif label == "bought":
            lines.append("[ShopGUIPlus] FieldTest sold 8 x Diamond for $100 to ores shop")
    return "\n".join(lines) + "\n"


class Checkout(unittest.TestCase):
    def test_wrong_debit_missing_diamonds_or_duplicate_transaction(self):
        rows = dict(balances=[["FieldTest", 0, 1100], ["RidgeTest", 0, 0]])
        check_transactions(log(), rows, 2000)
        for old, new in (("Found 8 matching", "Found 0 matching"), ("$1,000.", "$1,001."),
                         ("RidgeTest's balance: $0.", "RidgeTest's balance: $100."),
                         ("COUNT sold", "[ShopGUIPlus] RidgeTest sold 8 x Diamond\nCOUNT sold")):
            with self.subTest(change=new), self.assertRaises(ValueError):
                check_transactions(log().replace(old, new), rows, 2000)
        rows["balances"][0][2] = 2000
        with self.assertRaises(ValueError):
            check_transactions(log(), rows, 2000)

    def test_rejected_buyer_cannot_receive_success_or_missing_menu(self):
        titles = ("Ores (page 1)", "Buying Diamond", "Ores (page 1)",
                  "Ores (page 1)", "Selling Diamond", "Ores (page 1)")
        packets, windows = [], []
        for menu, title in enumerate(titles, 1):
            mode = 4 if title.startswith("Ores") else 5
            windows.append([menu, mode])
            packets.append(["open", menu, (bytes([mode]) + title.encode()).hex()])
            packets.append(["contents", menu, 1, (mode + 1) * 9 + 36])
        buy = [125, "Shop > You need $1,000 to buy 8 x Diamond"]
        sell = [125, "Shop > You don't have 8 x Diamond to sell."]
        action = dict(buy=[{}, {"chat": [buy]}], sell=[{}, {"chat": [sell]}], origins=[0, 1],
                      RidgeTest=dict(connected=True, positions=[1], windows=windows, chat=[buy, sell]))
        with TemporaryDirectory() as folder:
            path = Path(folder) / "first-RidgeTest-menus.json"
            path.write_text(json.dumps(packets))
            check_player(path.parent, "first", action, 1)
            buy[1] = "Shop > You bought 8 x Diamond for $1,000"
            with self.assertRaises(ValueError):
                check_player(path.parent, "first", action, 1)
            buy[1] = "Shop > You need $1,000 to buy 8 x Diamond"
            path.write_text(json.dumps(packets[:-1]))
            with self.assertRaises(ValueError):
                check_player(path.parent, "first", action, 1)
