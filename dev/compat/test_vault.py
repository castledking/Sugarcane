import unittest

from check_vault import GRANTS, PROVIDERS, verify_actions


def sample():
    log = "".join("[LP] " + line + "\n" for line in GRANTS)
    clients = {}
    for name, x, tag, amounts in (
        ("FieldTest", 4104.5, "Meadow true", ("0.0 read 0.0", "0.0 SUCCESS 37.0", "37.0 SUCCESS 25.0",
                                           "25.0 SUCCESS 30.0", "30.0 read 30.0")),
        ("RidgeTest", 12296.5, "Cliff false", ("0.0 read 0.0", "0.0 SUCCESS 62.0", "62.0 SUCCESS 39.0",
                                             "39.0 denied 39.0", "39.0 read 39.0")),
    ):
        log += f"{name} has the following entity data: [{x}d, -60.0d, 8.5d]\n"
        replies = []
        for action, amount in zip(("check", "deposit", "withdraw", "bonus", "check"), amounts):
            text = f"VAULT {name} {action} {tag} {amount}"
            log += "[VaultProbe] " + text + PROVIDERS + "\n"
            replies.append([125, text])
        clients[name] = dict(connected=True, positions=[[x, -60, 8.5]], messages=replies)
    return clients, {"FieldTest": "30.0", "RidgeTest": "39.0"}, log


class VaultServices(unittest.TestCase):
    def test_providers_and_permission_effects(self):
        clients, balances, log = sample()
        self.assertFalse(verify_actions("first", clients, balances, log)["RidgeTest"]["bonus"])
        for old, new in (("EssentialsX Economy", "Other Economy"), ("Cliff", "Meadow"),
                         ("39.0 denied 39.0", "39.0 SUCCESS 44.0"), ("SUCCESS 37.0", "FAILURE 37.0")):
            with self.assertRaises(ValueError):
                verify_actions("first", clients, balances, log.replace(old, new))

    def test_client_and_disk_must_agree(self):
        clients, balances, log = sample()
        with self.assertRaises(ValueError):
            verify_actions("first", clients, {**balances, "FieldTest": "25.0"}, log)
        clients["FieldTest"]["messages"][-1] = clients["RidgeTest"]["messages"][-1]
        with self.assertRaises(ValueError):
            verify_actions("first", clients, balances, log)

    def test_restart_requires_existing_balances_and_no_grants(self):
        clients, balances, log = sample()
        with self.assertRaisesRegex(ValueError, "permissions"):
            verify_actions("restart", clients, balances, log)
        with self.assertRaisesRegex(ValueError, "transaction"):
            verify_actions("restart", clients, balances, log[log.index("FieldTest has"):])
