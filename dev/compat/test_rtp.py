import unittest

from check_rtp import check, check_restart


class RtpTest(unittest.TestCase):
    def setUp(self):
        self.run_data = dict(ready=True, stopped=True, exit=0, workers=4, unsafe_diagnostics=0,
                             jar_results={"BetterRTP": {"status": "started"}},
                             rtp=dict(origin_ok=True, veto_held=True, landed=[True, True], connected=[True, True],
                                      end=[[10.5, 65, 7.5], [-200.5, 66, 4.5]]))
        self.log = ("RTP_VETO owner=true\nBetterRTP teleport did not complete for test\n"
                    "RTP_POST FieldTest arrived=true clear=true solid=true floor=GRASS_BLOCK\n"
                    "RTP_POST RidgeTest arrived=true clear=true solid=true floor=STONE\n")

    def test_veto_and_one_success_each(self):
        check(self.run_data, self.log)
        for bad in (self.log.replace("solid=true", "solid=false"), self.log + "RTP_POST FieldTest",
                    self.log.replace("FieldTest", "RidgeTest"), self.log + "SQLiteException"):
            with self.assertRaises(ValueError):
                check(self.run_data, bad)

    def test_connected_is_not_arrival(self):
        for key, value in (("landed", [False, True]), ("veto_held", False)):
            with self.subTest(key=key), self.assertRaises(ValueError):
                check({**self.run_data, "rtp": {**self.run_data["rtp"], key: value}}, self.log)

    def test_login_coordinates(self):
        log = ("FieldTest[/127.0.0.1:1] logged in at ([minecraft:overworld]10.5, 65.0, 7.5)\n"
               "RidgeTest[/127.0.0.1:2] logged in at ([minecraft:overworld]-200.5, 66.0, 4.5)")
        check_restart(self.run_data, log)
        with self.assertRaises(ValueError):
            check_restart(self.run_data, log.replace("-200.5", "10.5"))
