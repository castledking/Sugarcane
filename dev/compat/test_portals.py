"""The portal assertions must catch state changes even if the command succeeded."""
import unittest
from check_portals import verify


def sample():
    return dict(phase="restart",tests=[
        dict(case="denied",signal="RESULT true false 2 0 true",denial=True),
        dict(case="incomplete",signal="RESULT false true 1 0 true",denial=False),
        dict(case="wilderness",signal="RESULT false true 1 9 false",denial=False),
        dict(case="trusted",signal="RESULT false true 1 9 false",denial=False),
        dict(case="revoked",signal="RESULT true false 2 0 true",denial=True)])


class PortalChecks(unittest.TestCase):
    def test_expected_restart(self):
        verify(sample(),"restart")

    def test_cancelled_but_lost_item_or_block(self):
        for state in ("RESULT true false 1 0 true","RESULT true false 2 0 false","RESULT true true 2 0 true"):
            trial=sample()
            trial["tests"][0]["signal"]=state
            with self.assertRaises(ValueError):
                verify(trial,"restart")

    def test_missing_feedback_or_bad_activation(self):
        for i,key,value in ((4,"denial",False),(3,"signal","RESULT false true 1 8 false"),
                            (1,"signal","RESULT false true 1 9 false")):
            trial=sample()
            trial["tests"][i][key]=value
            with self.assertRaises(ValueError):
                verify(trial,"restart")
