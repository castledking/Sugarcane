import unittest
import uuid

from check_lpc import KICK, PLAYERS, chat_packet, verify_version


class PermissionPackets(unittest.TestCase):
    def test_chat_identity_and_color(self):
        first, second = PLAYERS
        head = b"\0" + uuid.UUID(PLAYERS[first]).bytes + b"\0\0\x04walk"
        body = (b"\x08\0\x05color\0\x05green\x08\0\x04text\0\x11[Meadow]FieldTest"
                b"\0\x08\0\0\0\x02: \0\x08\0\0\0\x04walk")
        chat_packet((67, (head + body).hex()), first, "walk")
        for altered in (body + body, body.replace(b"green", b"white"), body.replace(b"Meadow", b"Stream")):
            with self.assertRaises(ValueError):
                chat_packet((67, (head + altered).hex()), first, "walk")
        with self.assertRaises(ValueError):
            chat_packet((67, (head + body).hex()), second, "walk")

    def test_kick_is_distinct_from_a_leak_or_silent_refusal(self):
        first, second = PLAYERS
        version = [125, b"Sugarcane 26.4.1-DEV-test".hex()]
        kick = [33, (b"\x08" + len(KICK).to_bytes(2, "big") + KICK.encode()).hex()]
        for case, field in (("stock", [kick]), ("control", [version]), ("custom", [])):
            data = {first: field, second: [version]}
            verify_version(data, case)
            for wrong in {"stock", "custom", "control"} - {case}:
                with self.assertRaises(ValueError):
                    verify_version(data, wrong)
            for bad in ({first: [version, kick], second: [version]}, {first: field, second: []},
                        {first: [[33, b"unrelated disconnect".hex()]], second: [version]}):
                with self.assertRaises(ValueError):
                    verify_version(bad, case)
