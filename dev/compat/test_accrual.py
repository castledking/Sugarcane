"""Reject stale, duplicate and off-policy award evidence."""
import unittest

from check_accrual import verify_actions


class AccrualTests(unittest.TestCase):
    def test_grants_caps_and_persistence(self):
        players = [dict(position=[x, -60, 10.5], connected=True) for x in (4104.5, 12296.5)]
        lines = ["PULSE actual-parent"] * 3
        for user, cap, amounts, results in [
            ("FieldTest", 150, [40, 20, 40], [150, 150, 150, 150]),
            ("RidgeTest", 80000, [16, 8, 16], [124, 140, 148, 148]),
        ]:
            lines.append(f"BALANCE {user} 0 {results[0]} cap={cap}")
            for i, amount in enumerate(amounts, 1):
                lines.append(f"AWARD {user} {amount} idle={str(i == 2).lower()} cancelled={str(i == 3).lower()}")
                lines.append(f"BALANCE {user} {i} {results[i]} cap={cap}")
        log = "".join("[AccrualProbe] " + line + "\n" for line in lines)
        verify_actions(log, players, False)
        for bad in (log.replace("actual-parent", "direct-owner", 1), log.replace("Test 8 idle", "Test 16 idle"),
                    log.replace("0 124", "0 100"), log.replace("3 148", "3 164"), log.replace("cap=150", "cap=130"),
                    log.replace("cancelled=true", "cancelled=false"), log + log):
            with self.assertRaises(ValueError):
                verify_actions(bad, players, False)
        with self.assertRaises(ValueError):
            verify_actions(log, players[:1], False)
