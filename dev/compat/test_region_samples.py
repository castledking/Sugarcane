import unittest

from check_loot import verify_drops
from check_prime import fields
from check_wire import verify_replies


class RegionEvidenceTest(unittest.TestCase):
    def test_modified_utf8_zero_is_not_silently_discarded_from_receipts(self):
        field = b"\x08\x00\x04text\x00\x06$\xc0\x80\xc0\x80!"
        self.assertEqual(["$\0\0!"], fields(field.hex()))

    def test_mixed_protocol_replies_cannot_be_swapped_or_replayed(self):
        clients, messages = [], []
        for name, x, protocol in (("FieldTest", 4104.5, 776), ("RidgeTest", 12296.5, 777)):
            replies = []
            for i in (1, 2):
                text = f"SCWIRE {name} first{i} {protocol} 777"
                messages.append("[ViaProbe] " + text)
                replies.append(text.encode().hex())
            clients.append(dict(name=name, pos=[x, -60, 8.5], protocol=protocol, online=True, replies=replies))

        def verify():
            verify_replies(clients, "\n".join(messages), "ViaProbe", "first", "via", "26.3")

        verify()
        clients[0]["replies"][1] = clients[1]["replies"][1]
        self.assertRaises(ValueError, verify)
        clients[0]["replies"][1] = clients[0]["replies"][0]
        self.assertRaises(ValueError, verify)

    def test_drop_check_requires_the_control_and_persisted_items(self):
        clients = [dict(name=name, position=[x, -61, 8.5], connected=True, mined={"updates": [0]})
                   for name, x in (("FieldTest", 4103.5), ("RidgeTest", 12295.5))]
        log = ("Changed the block at 4103, -61, 8\n"
               "[LootProbe] CHECK FieldTest before dirt=1 emeralds=3\n"
               "[LootProbe] CHECK RidgeTest before dirt=1 emeralds=0\n"
               "[LootProbe] CHECK FieldTest after dirt=2 emeralds=3\n"
               "[LootProbe] CHECK RidgeTest after dirt=2 emeralds=3\n")
        verify_drops("restart", log, clients)
        for corrupted in (log.replace("before dirt=1", "before dirt=0"), log.replace("4103", "12295"),
                          log.replace("FieldTest after dirt=2 emeralds=3", "FieldTest after dirt=2 emeralds=6")):
            self.assertRaises(ValueError, verify_drops, "restart", corrupted, clients)
        clients[0]["mined"]["updates"].append(1)
        self.assertRaises(ValueError, verify_drops, "restart", log, clients)
