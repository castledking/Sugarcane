"""Wire evidence for the two viewers must agree with the actual stand IDs."""
import unittest

from check_holograms import verify_capture


def capture():
    west = ("SugarWest", 4104.5, 4, 17)
    east = ("SugarEast", 12296.5, 13, 22)
    steps, clicks, events = [], [], [[], []]

    def visit(step, first, second):
        pair = (first, second)
        steps.append([step, [[[x, -60, 8.5], [label]] for label, x, _, _ in pair]])
        for i, (label, x, text, hit) in enumerate(pair):
            position = [5, x, -58.5, 8.5]
            if step != "rejoin" or i == 0:
                events[i].extend([[step, "spawn", text, position], [step, "text", label, text, position],
                                  [step, "spawn", hit, [5, x, -57.5, 8.5]]])
            events[i].append([step, "text", label, text, position])
        hits = [first[3], second[3]]
        clicks.append([step, "foreign", hits[::-1], [[], []]])
        for kind, verb in (("attack", "Tap"), ("use", "Use")):
            clicks.append([step, kind, hits, [[f"extra {verb}{first[0]} FieldTest text"],
                                               [f"extra {verb}{second[0]} RidgeTest text"]]])

    def leave(step, first, second):
        steps.append([step, [[[line[1] + 96, -60, 8.5], []] for line in (first, second)]])
        clicks.append([step, "stale", [first[3], second[3]], [[], []]])
        for i, (label, _, text, hit) in enumerate((first, second)):
            events[i].extend([[step, "remove", text, label], [step, "remove", hit, None]])

    visit("near", west, east)
    leave("away", west, east)
    visit("swap", east, west)
    visit("rejoin", east, west)
    leave("clear", east, west)
    return dict(online=[True, True], events=events, clicks=clicks, steps=steps)


class HologramEvidence(unittest.TestCase):
    def test_repeated_metadata_is_normal(self):
        verify_capture(capture())

    def test_disconnected_or_wrong_location(self):
        sample = capture()
        sample["online"][1] = False
        with self.assertRaises(ValueError):
            verify_capture(sample)
        sample = capture()
        sample["steps"][2][1][0][0][0] = 4104.5
        with self.assertRaises(ValueError):
            verify_capture(sample)

    def test_reconnect_requires_new_stands(self):
        sample = capture()
        sample["events"][0] = [event for event in sample["events"][0] if event[0] != "rejoin"]
        with self.assertRaises(ValueError):
            verify_capture(sample)

    def test_spawn_and_removal_both_matter(self):
        for index in (0, 2, 4, 5):
            for duplicate in (True, False):
                sample = capture()
                stream = sample["events"][1]
                if duplicate:
                    stream.insert(index, stream[index])
                else:
                    stream.pop(index)
                with self.subTest(index=index, duplicate=duplicate), self.assertRaises(ValueError):
                    verify_capture(sample)

    def test_wrong_marker_or_click_target(self):
        sample = capture()
        sample["events"][0][3][2] = "SugarEast"
        with self.assertRaises(ValueError):
            verify_capture(sample)
        sample = capture()
        sample["clicks"][1][2][0] = 4  # The text, not the hitbox.
        with self.assertRaises(ValueError):
            verify_capture(sample)

    def test_missing_duplicate_leaked_or_misdirected_feedback(self):
        for index, messages in ((1, []), (1, ["extra TapSugarWest RidgeTest text"]),
                                (2, ["extra UseSugarWest FieldTest text"] * 2),
                                (0, ["extra TapSugarEast FieldTest text"]),
                                (3, ["extra TapSugarWest FieldTest text"])):
            sample = capture()
            sample["clicks"][index][3][0] = messages
            with self.subTest(index=index), self.assertRaises(ValueError):
                verify_capture(sample)

    def test_all_click_attempts_required(self):
        for index in range(11):
            sample = capture()
            sample["clicks"].pop(index)
            with self.subTest(index=index), self.assertRaises(ValueError):
                verify_capture(sample)
        sample = capture()
        sample["clicks"].append(sample["clicks"][-1])
        with self.assertRaises(ValueError):
            verify_capture(sample)
