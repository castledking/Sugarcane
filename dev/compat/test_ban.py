"""A partial moderation outcome or an unrelated disconnect must never pass."""
import unittest
from types import SimpleNamespace

import check_ban
from ban_players import state


def sample(phase):
    status = dict(status="started", owner_denied=False, disabled_at_stop=True)
    return dict(behavior=check_ban.EXPECTED[phase].copy(), unsafe_diagnostics=0,
                jar_results={"AdvancedBan": status})


class ModerationChecks(unittest.TestCase):
    def test_control(self):
        for phase in ("first", "restart"):
            self.assertEqual(check_ban.failures(phase, sample(phase)), [])

    def test_persistence_does_not_substitute_for_a_kick(self):
        run = sample("first")
        run["behavior"]["after_ban"] = "joined"
        self.assertEqual(check_ban.failures("first", run), ["after_ban"])

    def test_wrong_guest_or_lost_ban(self):
        for key, value in (("initial", "joined"), ("other_guest", "refused"), ("after_unban", "refused")):
            run = sample("restart")
            run["behavior"][key] = value
            self.assertEqual(check_ban.failures("restart", run), [key])

    def test_owner_failure_despite_unban(self):
        run = sample("restart")
        run["jar_results"]["AdvancedBan"]["owner_denied"] = True
        self.assertIn("ownership", check_ban.failures("restart", run))

    def test_disconnect_must_carry_the_trial_reason(self):
        guest = SimpleNamespace(positions=[], reader=SimpleNamespace(reason=False),
            task=SimpleNamespace(done=lambda:True, exception=lambda:ValueError(("login", 0, b"busy"))))
        self.assertEqual(state(guest), "unexpected disconnect")
        guest.reader.reason = True
        self.assertEqual(state(guest), "refused")
        guest.positions.append((0, 64, 0))
        self.assertEqual(state(guest), "unexpected disconnect")
        guest.task.exception = lambda:ValueError(("disconnected", b"kick"))
        self.assertEqual(state(guest), "kicked")
