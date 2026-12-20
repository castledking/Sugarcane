import unittest

from check_services import PLAYERS, verify_actions, verify_sessions


class ServiceResults(unittest.TestCase):
    def test_plan_sessions_cannot_be_rewritten_or_duplicated(self):
        first = [[name, uid, 10, 20] for name, uid in PLAYERS.items()]
        second = [[name, uid, 30, 40] for name, uid in PLAYERS.items()]
        verify_sessions(first, [])
        verify_sessions(first + second, first)
        for rows in (second, first + first, second + first, first + [second[0]] * 2, first + second * 2):
            with self.assertRaises(ValueError):
                verify_sessions(rows, first)

    def test_restarted_party_requires_global_events_and_separate_viewers(self):
        clients = {"FieldTest": dict(position=[4104.5, -60, 8.5], connected=True, windows=[[1, 2]]),
                   "RidgeTest": dict(position=[12296.5, -60, 8.5], connected=True, windows=[])}
        replies = {"party info": [[], ["Horizon FieldTest RidgeTest"]],
                   "papi parse me %rp_test%": [["Example text with a permission condition"], []],
                   "papi parse RidgeTest %rp_test%": [["This is an example"], []]}
        for msg in ("FirstHello", "SecondHello"):
            replies["p " + msg] = [["[Party] " + msg], ["[Party] " + msg]]
        event = "[ServiceProbe] SERVICE BukkitPartiesPlayerPreChatEvent veto=false async=false primary=true global=true\n"
        verify_actions("restart", clients, replies, event * 2)
        for log in (event, event * 3, event * 2 + event.replace("global=true", "global=false")):
            with self.assertRaises(ValueError):
                verify_actions("restart", clients, replies, log)
        for key in ("p FirstHello", "p SecondHello", "party info", "papi parse RidgeTest %rp_test%"):
            with self.assertRaises(ValueError):
                verify_actions("restart", clients, {**replies, key: [[], []]}, event * 2)
