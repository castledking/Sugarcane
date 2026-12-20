import unittest

from check_quest import PLAYERS, verify_database


class QuestTests(unittest.TestCase):
    def test_completion_keeps_the_other_player_active(self):
        left, right = PLAYERS.values()
        first = dict(player_profile=[[uid, uid, "default"] for uid in (left, right)],
                     objectives=[[right, "lab>visit", ""]], tags=[[left, "lab>visited"]], points=[[left, "lab>merit", 7]])
        verify_database(first, "first")
        for bad in (dict(objectives=[]), dict(points=[[left, "lab>merit", 14]]),
                    dict(tags=[[right, "lab>visited"]]), dict(points=first["points"] * 2)):
            with self.assertRaises(ValueError):
                verify_database(first | bad, "first")
        with self.assertRaises(ValueError):
            verify_database(first, "restart")
