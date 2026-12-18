"""Regression tests for plugin attribution in the paired boot ledger."""
import unittest
from boot import assess


class SchedulerMessages(unittest.TestCase):
    def status(self,message):
        trace=("\n[INFO]: [Example] Enabling Example v1.2\n"+message+
               "\n[INFO]: Stopping server\n[INFO]: [Example] Disabling Example v1.2\n")
        return assess(trace,{"name":"Example"})

    def test_folia_and_bukkit_task_failures(self):
        for prefix in ("Async task for","Global task for","Entity task for","Region task for",
                       "Task #82 for","Plugin"):
            with self.subTest(prefix=prefix):
                record=self.status("[WARN]: [Example] "+prefix+" Example v1.2 generated an exception")
                self.assertTrue(record["event_or_task_error"])
                self.assertEqual(record["status"],"started-with-errors")

    def test_unrelated_task_does_not_fail_every_plugin_in_a_group(self):
        for plugin in ("ExampleExtension","Other"):
            record=self.status(f"[WARN]: [{plugin}] Async task for {plugin} v1.2 generated an exception")
            self.assertFalse(record["event_or_task_error"])
            self.assertEqual(record["status"],"started")

    def test_location_task_includes_world_and_signed_chunk(self):
        message=("[Example] Location task for Example v5.1.6-b1 in world "
                 "CraftWorld{key=minecraft:overworld} at 499, -64 generated an exception")
        self.assertEqual(self.status(message)["status"],"started-with-errors")
        for unrelated in (message.replace("for Example","for ExampleExtra"),
                          message.replace(" at ", " \n at ")):
            self.assertFalse(self.status(unrelated)["event_or_task_error"])

    def test_command_failure_is_attributed(self):
        trace="CommandException: Unhandled exception executing command 'rtp' in plugin Example v1.2"
        self.assertEqual(self.status(trace)["status"],"started-with-errors")
        self.assertEqual(self.status(trace.replace("Example","ExampleX"))["status"],"started")

    def test_task_cannot_span_log_lines(self):
        record=self.status("[INFO]: Task initialized\n[INFO]: Waiting for Example v1.2 generated an exception")
        self.assertEqual(record["status"],"started")


if __name__=="__main__":
    unittest.main()
