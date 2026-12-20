import unittest

from check_orders import verify_pages


def clients():
    initial = ["Money per item", "All items"]
    return {
        name: dict(connected=True, position=[x, -60, 8.5], slots=90,
                   windows=[[n, 5] for n in range(1, 7)],
                   pages=["board", "board", "board", "mine", "board", "mine"],
                   choices=[initial, step, last, [], last, []])
        for name, x, step, last in (
            ("FieldTest", 4104.5, ["Recently listed", "All items"], ["Most delivered", "All items"]),
            ("RidgeTest", 12296.5, ["Money per item", "Blocks"], ["Money per item", "Tools"]),
        )
    }


class OrdersTests(unittest.TestCase):
    def test_reject_crossed_filters_or_reset_on_return(self):
        pair = clients()
        verify_pages(pair)
        pair["RidgeTest"]["choices"][4] = pair["FieldTest"]["choices"][4]
        with self.assertRaises(ValueError):
            verify_pages(pair)
        pair["RidgeTest"]["choices"][4] = pair["RidgeTest"]["choices"][0]
        with self.assertRaises(ValueError):
            verify_pages(pair)

    def test_reject_partial_menu_sequences(self):
        for field in ("windows", "pages", "choices"):
            pair = clients()
            pair["FieldTest"][field].pop()
            with self.assertRaises(ValueError):
                verify_pages(pair)
