import unittest

from check_logout import verify_actions


class LogoutTest(unittest.TestCase):
    def setUp(self):
        attacker, defender = "RidgeTest", "FieldTest"
        active = b"CombatLogX text\x00\x047.75\x00You have  seconds remaining."
        expired = b"CombatLogX You are not in combat."
        self.sample = dict(
            phase="restart", attacker=attacker, defender=defender,
            clients=[dict(name=name, entity=i, connected=i in (0, 3), health=[0, 20] if i == 3 else [20],
                          respawns=int(i == 3)) for i, name in enumerate([attacker, defender, defender, defender])],
            hits=[dict(attacker=0, defender=i, positions=[[4104.5, -60, 8.5], [4106.5, -60, 8.5]],
                       health=[20, 19, 20]) for i in (1, 2)],
            activeTimer=[[active.hex()], [active.hex()]], expiredTimer=[[expired.hex()], [expired.hex()]],
        )
        self.lines = []
        for name, role, count in [(attacker, "ATTACKER", 1), (defender, "ATTACKED", 0)]:
            def state(label, tagged="false", value=count):
                return f"STATE {name} {label} combat={tagged} count={value} dead=false op=false"

            self.lines.extend([state("before"), f"TAG {name} {role}", state("tagged", "true"),
                               f"UNTAG {name} EXPIRE global=true", state("expired"), "HANDLER EntityHandler_26_1_R1"])
            if name == defender:
                self.lines.append(f"QUIT {name} dead=false")
            self.lines.extend([state("safe"), f"TAG {name} {role}", state("retagged", "true")])
            if name == defender:
                self.lines.extend([f"PUNISH {name} QUIT", f"DEATH {name}", f"UNTAG {name} QUIT global=false",
                                   f"QUIT {name} dead=true"])
            else:
                self.lines.append(f"UNTAG {name} ENEMY_DEATH global=false")
            self.lines.extend([state("returned", value=1), f"QUIT {name} dead=false"])
        self.lines.extend([f"HIT {attacker} {defender} 1.0"] * 2)
        self.log = "".join("[LogoutProbe] " + line + "\n" for line in self.lines)

    def test_rejects_wrong_player_count_death_or_fallback(self):
        verify_actions("restart", self.sample, self.log)
        for original, replacement in [
            ("PUNISH FieldTest QUIT", "PUNISH RidgeTest QUIT"),
            ("DEATH FieldTest", "DEATH RidgeTest"),
            ("before combat=false count=1", "before combat=false count=0"),
            ("QUIT FieldTest dead=true", "QUIT FieldTest dead=false"),
            ("EntityHandler_26_1_R1", "EntityHandler_Fallback"),
            ("ATTACKER", "ATTACKED"),
            ("EXPIRE global=true", "QUIT global=false"),
        ]:
            with self.subTest(original=original), self.assertRaises(ValueError):
                verify_actions("restart", self.sample, self.log.replace(original, replacement))

    def test_rejects_no_damage_false_respawn_and_wrong_timer(self):
        for key, value in [
            ("hits", [dict(hit, health=[20]) for hit in self.sample["hits"]]),
            ("clients", [dict(player, health=[20]) for player in self.sample["clients"]]),
            ("activeTimer", self.sample["expiredTimer"]),
            ("expiredTimer", self.sample["activeTimer"]),
            ("activeTimer", self.sample["activeTimer"][:1]),
        ]:
            with self.subTest(key=key), self.assertRaises(ValueError):
                verify_actions("restart", {**self.sample, key: value}, self.log)
