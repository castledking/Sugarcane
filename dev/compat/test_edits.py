import unittest

from check_edits import samples
from edit_players import Editor


def history():
    records = []
    for player, block in [("FieldTest", "GOLD_BLOCK"), ("RidgeTest", "DIAMOND_BLOCK")]:
        for stage, material in [("before", "AIR"), ("placed", block), ("replaced", "GLOWSTONE"), ("restored", block), ("settled", block)]:
            blocks = ",".join(["AIR"] * 2 + [material] * 4 + ["AIR"] * 2)
            light = "14,14" if stage == "replaced" else "0,0"
            records.append(f"[EditProbe] LIGHT {player} {stage} {light}")
            records.append(f"[EditProbe] EDIT {player} {stage} {blocks}")
    return "\n".join(records)


class EditTests(unittest.TestCase):
    def test_edit_checks_both_selections_and_neighbors(self):
        log = history()
        samples(log, "first")
        for bad in (log.replace("DIAMOND_BLOCK", "GOLD_BLOCK"), log.replace("AIR,GOLD_BLOCK", "STONE,GOLD_BLOCK"),
                    log.replace("GLOWSTONE", "AIR"), log.replace("14,14", "14,0"), log + "\n" + log, log.replace("restored", "placed")):
            with self.assertRaises(ValueError):
                samples(bad, "first")

    def test_restart_requires_persistence_before_edit(self):
        log = history()
        with self.assertRaises(ValueError):
            samples(log, "restart")
        saved = [line.replace(" placed ", " before ") for line in log.splitlines() if " before " not in line]
        samples("\n".join(saved), "restart")

    def test_barrel_and_partial_undo_are_observed(self):
        log = history()
        for line in log.splitlines():
            if " EDIT " in line:
                _, _, name, step, _ = line.split()
                log += f"\n[EditProbe] BARREL {name} {step} EMERALD 7"
        samples(log, "first", True)
        for bad in (log.replace("EMERALD 7", "EMERALD 6", 1),
                    log.replace("DIAMOND_BLOCK,DIAMOND_BLOCK,AIR,AIR", "GLOWSTONE,GLOWSTONE,AIR,AIR")):
            with self.assertRaises(ValueError):
                samples(bad, "first", True)

    def test_count_is_a_number_not_an_incidental_four(self):
        p = Editor("FieldTest")
        p.observe_play(125, b"Counted: \x00\x014")
        p.observe_play(125, b"Counted: \x00\x08\x00\x05color\x00\x04gray\x08\x00\x04text\x00\x0240")
        p.observe_play(125, b"Other message\x00\x014")
        self.assertEqual(p.counts, [4, 40])
