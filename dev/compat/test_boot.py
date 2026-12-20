"""Regression tests for plugin attribution in the paired boot ledger."""
from pathlib import Path
from tempfile import TemporaryDirectory
import unittest
from boot import (assess, summarize, is_reviewed_economy, is_reviewed_event, is_reviewed_generator,
                  is_reviewed_pack, reviewed_packs)


class SchedulerMessages(unittest.TestCase):
    def test_shutdown_during_enable_does_not_count_as_ready(self):
        done = '[INFO]: Done (1s)! For help, type "help"\n'
        stop = '[INFO]: Stopping server\n'
        with TemporaryDirectory() as folder:
            log = Path(folder) / 'server.log'
            log.write_text(stop + done)
            self.assertFalse(summarize(log, 0, [])["ready"])
            log.write_text(done + stop)
            self.assertTrue(summarize(log, 0, [])["ready"])

    def status(self,message):
        trace=("\n[INFO]: [Example] Enabling Example v1.2\n"+message+
               "\n[INFO]: Stopping server\n[INFO]: [Example] Disabling Example v1.2\n")
        return assess(trace,{"name":"Example"})

    def test_minepacks_early_disable_only(self):
        banner = "[INFO]: [Minepacks] \x1b[31m Minepacks has been disabled. \x1b[33m :( \x1b[0m"
        def classify(before, after):
            return assess("[INFO]: [Minepacks] Enabling Minepacks v1\n" + before +
                          "\n[INFO]: Stopping server\n[INFO]: [Minepacks] Disabling Minepacks v1\n" +
                          after, {"name": "Minepacks"})["status"]
        self.assertEqual("failed-or-disabled", classify(banner, ""))
        self.assertEqual("started", classify("", banner))
        self.assertEqual("started", classify(banner.replace("[Minepacks]", "[Other]"), ""))

    def test_self_disable_warning_before_server_stop(self):
        msg = "[08:50:30 WARN]: [Example] Disabling the Example plugin."
        self.assertEqual(self.status(msg)["status"], "failed-or-disabled")
        self.assertEqual(self.status(msg.replace("[Example]", "[Other]"))["status"], "started")

    def test_legacy_class_conversion_failure_before_enable(self):
        msg = "[ERROR]: Fatal error trying to convert Example v4.0.0:path/Example.class"
        self.assertEqual(self.status(msg)["status"], "started-with-errors")
        self.assertEqual(self.status(msg.replace("Example v", "ExampleX v"))["status"], "started")

    def test_essentialslite_blames_only_the_bundled_script(self):
        def check(message):
            log = ("[INFO]: [EssentialsLite] Enabling EssentialsLite v5.0.4\n"
                   "[INFO]: Stopping server\n[INFO]: [EssentialsLite] Disabling EssentialsLite v5.0.4\n" + message)
            return assess(log, {"name": "EssentialsLite"})

        unload = "[ERROR]: #!#! Current trigger: unload (script unload) (EssentialsLite/EssentialsLite.sk, line 71)"
        parse = ("[INFO]: [Skript] Line 808: (EssentialsLite/EssentialsLite.sk)\r\n"
                 "[INFO]:     Can't understand this structure: on tab complete")
        self.assertTrue(check(unload)["event_or_task_error"])
        self.assertEqual(check(parse)["plugin_errors"], 1)
        for message in (parse, unload):
            self.assertEqual(check(message)["status"], "started-with-errors")
            self.assertEqual(check(message.replace("EssentialsLite/", "Other/"))["status"], "started")
        self.assertEqual(check(parse.replace("Can't understand this structure", "Warning"))["status"], "started")

    def test_fawe_async_command_and_linkage_failures(self):
        banner = "[ERROR]: Error occurred executing player action\n"
        cause = "java.lang.NoSuchFieldError: currentTick\n"
        frame = "\tat editor.jar//com.sk89q.worldedit.bukkit.adapter.impl.fawe.v26_4.NativeAccess.run(NativeAccess.java:64)"
        def classified(message):
            text = ("[INFO]: [FastAsyncWorldEdit] Enabling FastAsyncWorldEdit v2.16.4\n" + message
                    + "\n[INFO]: Stopping server\n[INFO]: [FastAsyncWorldEdit] Disabling FastAsyncWorldEdit v2.16.4\n")
            return assess(text, {"name": "FastAsyncWorldEdit"})["status"]
        self.assertEqual(classified("[ERROR]: [com.fastasyncworldedit.core.FaweCache] Catching"), "started-with-errors")
        self.assertEqual(classified(banner + cause + frame), "started-with-errors")
        self.assertEqual(classified(banner + cause + "\tat other.Plugin.run(Plugin.java:2)\n" + frame), "started")
        self.assertEqual(classified("[ERROR]: An unexpected error while handling a FastAsyncWorldEdit command"), "started-with-errors")

    def test_error_suffix_does_not_hide_an_unsupported_server(self):
        self.assertEqual("started-with-errors", self.status("[ERROR]: [Example_ERROR] unsupported")["status"])
        self.assertEqual("started", self.status("[ERROR]: [ExampleExt_ERROR] unsupported")["status"])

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

    def test_named_disabled_banner_overrides_bukkit_lifecycle(self):
        record=self.status("[12:18:17 INFO]: Example | Status: Disabled")
        self.assertFalse(record["early_disable"])
        self.assertTrue(record["reported_disabled"] and record["disabled_at_stop"])
        self.assertEqual(record["status"],"failed-or-disabled")

    def test_banner_must_belong_to_this_plugin_before_shutdown(self):
        for message in ("[INFO]: ExampleX | Status: Disabled",
                        "[INFO]: [Chat] Example | Status: Disabled",
                        "[INFO]: Example | Status: Disabled for one command",
                        "[INFO]: Stopping server\n[INFO]: Example | Status: Disabled"):
            with self.subTest(message=message):
                self.assertEqual(self.status(message)["status"],"started")


class ReviewedEvents(unittest.TestCase):
    def test_claim_blocks_uses_only_reviewed_event_profile(self):
        pin = "883c8d674ed19d6e678d07b340984e1c06ecfe6719e21f45c88c89f062f2327f"
        meta = dict(name="TradableClaimBlocks", version="1.0", descriptor="plugin.yml",
                    eligible=True, declares_folia=False)
        self.assertTrue(is_reviewed_event(None, meta, lambda _: pin))
        self.assertFalse(is_reviewed_event(None, meta, lambda _: "0"*64))
        self.assertFalse(is_reviewed_event(None, meta | dict(version="1.1"), lambda _: pin))


    def test_gpd_update_requires_a_new_review(self):
        pin="658b836a6b69a875f86d2fd5f790b8421f74d34c51a81bf8499d978a930dcecd"
        meta=dict(name="GPDupeFix",version="1.0.0",descriptor="plugin.yml",eligible=True,declares_folia=False)
        self.assertTrue(is_reviewed_event(None,meta,lambda _:pin))
        self.assertFalse(is_reviewed_event(None,meta,lambda _:"0"*64))
        for change in (dict(name="Other"),dict(version="1.0.1"),dict(descriptor="paper-plugin.yml"),
                       dict(eligible=False),dict(declares_folia=True)):
            with self.subTest(change=change):
                self.assertFalse(is_reviewed_event(None,meta|change,lambda _:pin))


class ReviewedEconomy(unittest.TestCase):
    def test_only_exact_unmarked_paper_economy_build(self):
        row = dict(name="CoinsEngine", version="2.7.0", descriptor="paper-plugin.yml", declares_folia=False)
        pin = "4426d19c7b288945161dc5511b455324d6ed02731deada5b124fd7af57bd267c"
        self.assertTrue(is_reviewed_economy(None, row, lambda path: pin))
        self.assertFalse(is_reviewed_economy(None, row, lambda path: "0" * 64))
        for change in (dict(name="Other"), dict(version="2.7.1"), dict(descriptor="plugin.yml"), dict(declares_folia=True)):
            with self.subTest(change=change):
                self.assertFalse(is_reviewed_economy(None, row | change, lambda path: pin))


class ReviewedPacks(unittest.TestCase):
    def test_exact_generator_only(self):
        pin = "8d2392d0454ff11f8a1ee57041d170d50baca4edde78022be15f7c460f44254e"
        row = dict(name="VoidWorld", version="1.0.0", descriptor="paper-plugin.yml", declares_folia=False)
        self.assertTrue(is_reviewed_generator(None, row, lambda _: pin))
        self.assertFalse(is_reviewed_generator(None, row, lambda _: "0"*64))
        for change in (dict(name="Other"), dict(version="1.0.1"), dict(descriptor="plugin.yml"),
                       dict(declares_folia=True)):
            self.assertFalse(is_reviewed_generator(None, row | change, lambda _: pin))

    def test_exact_pack_only(self):
        pins=reviewed_packs()
        self.assertEqual(len(pins),19)
        name="no-enderman-grief"
        self.assertEqual(pins[name],"20ad66ffe352bb1131a08b148cb5839d870651c7c655fb7be1c6040c65b69822")
        self.assertNotIn("afk-announcer",pins)
        self.assertNotIn("sleep",pins)
        pack=dict(name=name,descriptor="paper-plugin.yml",declares_folia=False)
        def valid(_):
            return pins[name]
        self.assertTrue(is_reviewed_pack(None,pack,valid))
        self.assertFalse(is_reviewed_pack(None,pack,lambda _:"0"*64))
        for change in (dict(name="other"),dict(name="craft-elytras"),dict(descriptor="plugin.yml"),
                       dict(declares_folia=True)):
            with self.subTest(change=change):
                self.assertFalse(is_reviewed_pack(None,pack|change,valid))


if __name__=="__main__":
    unittest.main()
