import unittest

from check_prime import check_owners


def payment(player, old, new, timer=False):
    source = "managers.AutoSellManager" if timer else "listeners.SellerListener"
    return (f"[PrimeOwner] SALE player={player} old={old}.0 new={new}.0 owned=true "
            f"global=false stack=[me.byteswing.primeseller.{source}]\n")


MANUAL = (payment("FieldTest", 0, 30) + payment("RidgeTest", 0, 70)
          + payment("RidgeTest", 70, 70) + payment("FieldTest", 30, 30))
AUTO = payment("RidgeTest", 70, 82, True) + payment("FieldTest", 30, 34, True)


class PaymentTest(unittest.TestCase):
    def test_interleaved_credits(self):
        check_owners(MANUAL, "first", False)
        check_owners(MANUAL + AUTO, "first", True)

    def test_right_balance_on_wrong_thread(self):
        for wrong in (AUTO.replace("owned=true", "owned=false"), AUTO.replace("global=false", "global=true")):
            with self.assertRaisesRegex(ValueError, "Off-owner"):
                check_owners(MANUAL + wrong, "first", True)

    def test_missing_duplicate_unexpected_and_incorrect_payments(self):
        for wrong in ("", AUTO + AUTO, AUTO.replace("RidgeTest", "Unknown"),
                      AUTO.replace("34.0", "30.0"), AUTO.replace("managers.AutoSellManager", "other"),
                      AUTO.replace("managers.AutoSellManager", "listeners.SellerListener")):
            with self.subTest(wrong=wrong), self.assertRaises(ValueError):
                check_owners(MANUAL + wrong, "first", True)
        with self.assertRaises(ValueError):
            check_owners(MANUAL + AUTO, "restart", True)
