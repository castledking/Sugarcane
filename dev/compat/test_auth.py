"""An AuthMe result requires both command attempts and observable access decisions."""
import unittest

from check_auth import verify_actions


class AuthTests(unittest.TestCase):
    def test_guest_and_logout_are_checked_on_both_boots(self):
        attempts = "FieldTest issued server command: /checkaccess\nRidgeTest issued server command: /checkaccess\n"
        success = "[AuthProbe] ACCESS FieldTest authenticated=true\n"
        log = "[AuthMe] FieldTest logged in\n" + attempts + success + "[AuthMe] FieldTest logged out\n" + attempts
        sample = dict(dialogs=["authme:prejoin-login/submit", "authme:prejoin-register/cancel"],
                      member=[["extra Probe-access-FieldTest-true text"], []], logged_out=[[], []],
                      connected=[True, True], unknown=False)
        verify_actions(sample, log, False)
        for altered in (log + success, log.replace(attempts, "", 1), log + "[AuthMe] RidgeTest logged in\n",
                        log.replace(success, ""), log + "[AuthMe] FieldTest registered\n",
                        log + "[AuthMe] FieldTest logged in\n", log + "[AuthMe] FieldTest logged out\n"):
            with self.assertRaises(ValueError):
                verify_actions(sample, altered, False)
        for invalid in (dict(connected=[False, True]), dict(logged_out=sample["member"]), dict(dialogs=[]),
                        dict(unknown=True)):
            with self.assertRaises(ValueError):
                verify_actions(sample | invalid, log, False)
        with self.assertRaises(ValueError):
            verify_actions(sample, log, True)
        verify_actions(sample | dict(dialogs=["authme:prejoin-register/submit", sample["dialogs"][1]]),
                       "[AuthMe] FieldTest registered\n" + log, True)

    def test_explicit_registration_requires_no_immediate_access(self):
        sample = dict(dialogs=["authme:prejoin-register/submit", "authme:prejoin-register/cancel"],
                      member=[[], []], connected=[True, True], unknown=False)
        log = ("[AuthMe] FieldTest registered\nFieldTest issued server command: /checkaccess\n"
               "RidgeTest issued server command: /checkaccess\n")
        verify_actions(sample, log, True, True)
        with self.assertRaisesRegex(ValueError, "member account as unknown"):
            verify_actions(sample | dict(unknown=True), log, True, True)
        for extra in ("[AuthMe] FieldTest logged in", "[AuthProbe] ACCESS RidgeTest authenticated=false"):
            with self.assertRaises(ValueError):
                verify_actions(sample, log + extra, True, True)
        with self.assertRaises(ValueError):
            verify_actions(sample, log, True)
