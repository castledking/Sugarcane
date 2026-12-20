import unittest

from check_openinv import EMERALDS, verify_actions


def transfer(phase):
    first = phase == "first"
    src, dst = (27, 81) if first else (81, 27)
    events = [
        "GRANT owner FieldTest true true true",
        "GRANT owner RidgeTest false false false",
        "OWNERS COMMAND RidgeTest FieldTest RidgeTest true true",
        "OWNERS COMMAND FieldTest FieldTest RidgeTest true true",
        f"OWNERS CLICK FieldTest {src} FieldTest RidgeTest true true",
        f"OWNERS CLICK FieldTest {dst} FieldTest RidgeTest true true",
    ]
    stack = '[{Slot: 0b, id: "minecraft:emerald", count: 3}]'
    inventories = ["[]", stack, stack, "[]"] if first else [stack, "[]", "[]", stack]
    log = "".join(f"[InvGrant] {event}\n" for event in events)
    if first:
        log += "Gave 3 [Emerald] to RidgeTest\n"
    for name, items in zip(["FieldTest", "RidgeTest"] * 2, inventories):
        log += f"System chat: {name} has the following entity data: {items}\n"

    title = b"openinv.container.inventory.other openinv.container.inventory.editable RidgeTest"
    content = bytes([1, 1, 90]) + bytes(src) + EMERALDS + bytes(90 - src)
    menu = [
        [61, 1, title.hex()], [19, 1, content.hex()],
        [21, 1, bytes([1, 2, 0, src, 0]).hex()],
        [21, 1, (bytes([1, 3, 0, dst]) + EMERALDS).hex()],
    ]
    changes = [[21, 0, "00050024" + EMERALDS.hex()]]
    if first:
        changes.append([21, 0, "0006002400"])
    viewer = dict(connected=True, protocol=777, positions=[[4104.5, -60, 8.5]], windows=[[1, 5]],
                  clicks=[[1, 1, src], [1, 2, dst]], packets=menu)
    target = dict(connected=True, protocol=777, positions=[[4106.5, -60, 8.5]], windows=[], clicks=[],
                  messages=[[125, "command.unknown.command /openinv FieldTest"]], packets=changes)
    return {"FieldTest": viewer, "RidgeTest": target}, log


class OpenInvTransfers(unittest.TestCase):
    def test_both_owners_and_persistent_inventories_are_required(self):
        for phase in ("first", "restart"):
            clients, log = transfer(phase)
            verify_actions(phase, clients, log)
            for wrong in (log.replace("RidgeTest true true", "RidgeTest true false", 1),
                          log.replace("count: 3", "count: 6", 1),
                          log.replace("false false false", "true true true")):
                with self.assertRaises(ValueError):
                    verify_actions(phase, clients, wrong)
        with self.assertRaises(ValueError):
            verify_actions("restart", clients, log + "Gave 3 [Emerald] to RidgeTest")

    def test_require_denial_and_agreement_from_both_clients(self):
        for phase in ("first", "restart"):
            for name, key in (("FieldTest", "packets"), ("RidgeTest", "packets"), ("RidgeTest", "messages")):
                clients, log = transfer(phase)
                clients[name][key].pop()
                with self.assertRaises(ValueError):
                    verify_actions(phase, clients, log)
            clients, log = transfer(phase)
            clients["RidgeTest"]["windows"].append([1, 5])
            with self.assertRaises(ValueError):
                verify_actions(phase, clients, log)
