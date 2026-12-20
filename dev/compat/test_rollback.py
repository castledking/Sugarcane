import unittest

from check_rollback import feedback, inventory, saved_slots


class RollbackTests(unittest.TestCase):
    def test_duplicate_or_misattributed_inventory_observation(self):
        row = "System chat: No items were found on player {}\n"
        data = row.format("FieldTest") * 2 + row.format("RidgeTest") * 2
        self.assertEqual(inventory(data), [0] * 4)
        for wrong in (data + row.format("RidgeTest"), data.replace("FieldTest", "RidgeTest")):
            with self.assertRaises(ValueError):
                inventory(wrong)
        with self.assertRaises(ValueError):
            inventory(data, offline=True)

    def test_success_must_reach_both_players_once(self):
        staff = [125, "InventoryRollbackPlus RidgeTest's main inventory has been restored."]
        target = [125, "InventoryRollbackPlus Your inventory has been restored by FieldTest from backup."]
        feedback([[staff], [target]], False, False)
        for bad in ([[staff], []], [[staff, staff], [target]], [[target], [staff]]):
            with self.assertRaises(ValueError):
                feedback(bad, False, False)
        with self.assertRaises(ValueError):
            feedback([[staff], [target]], False, True)

    def test_disconnect_cannot_also_report_success(self):
        no = [125, "InventoryRollbackPlus You can't restore RidgeTest's ender chest while they are offline."]
        yes = [125, "InventoryRollbackPlus RidgeTest's ender chest has been restored."]
        feedback([[no], []], True, True)
        with self.assertRaises(ValueError):
            feedback([[no, yes], []], True, True)

    def test_saved_chest_slot_and_amount(self):
        empty = b"\t\0\tInventory" + bytes(5) + b"\t\0\nEnderItems"
        item = b"\n\0\0\0\1\1\0\4Slot\0\x08\0\2id\0\x11minecraft:diamond\3\0\5count\0\0\0\7\0"
        saved_slots(empty + item, False, True)
        for wrong in (item.replace(b"Slot\0", b"Slot\1"), item[:-2] + b"\6\0", bytes(5)):
            with self.assertRaises(ValueError):
                saved_slots(empty + wrong, False, True)
