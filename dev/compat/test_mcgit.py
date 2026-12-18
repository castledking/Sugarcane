"""Check McGit receipts without a running server or third-party archives."""
import unittest

from check_mcgit import check


class TestMcGit(unittest.TestCase):
    def setUp(self):
        receipt=dict(saved=True,redacted=True)
        self.data=dict(mode="push",manual=receipt.copy(),shutdown=receipt.copy(),tagged=receipt.copy(),
                       commits=4,doctor=True,reloaded=True,excluded=True,live_untouched=True,
                       restored_first=True,remote_matches=True,remote_empty=False,backup_errors=0)
        self.result=dict(exit=0,ready=True,stopped=True,unsafe_diagnostics=0,
                         jar_results={"McGit":{"status":"started"}},mcgit=self.data)

    def test_restore_must_keep_active_file(self):
        check(self.result,"restart","push")
        self.data["live_untouched"]=False
        with self.assertRaises(ValueError):
            check(self.result,"restart","push")

    def test_shutdown_cannot_reuse_first_commit(self):
        self.data["shutdown"]["saved"]=False
        with self.assertRaises(ValueError):
            check(self.result,"restart","push")

    def test_missing_token_proves_local_only(self):
        self.data.update(mode="missing",backup_errors=3,remote_matches=False,remote_empty=True)
        check(self.result,"restart","missing")
        self.data["mode"]="offline"
        with self.assertRaises(ValueError):
            check(self.result,"restart","offline")
        self.data["backup_errors"]=0
        check(self.result,"restart","offline")

    def test_strict_mode_must_mask_sample(self):
        self.data["tagged"]["redacted"]=False
        with self.assertRaises(ValueError):
            check(self.result,"restart","push")

    def test_remote_must_match(self):
        self.data["remote_matches"]=False
        with self.assertRaises(ValueError):
            check(self.result,"restart","push")
