"""Fail the two-player generator check on partial success or lost restart data."""
import json
from pathlib import Path
from tempfile import TemporaryDirectory
import unittest

from check_void import check, SHA


class VoidTests(unittest.TestCase):
    def test_requires_arrival_and_restart_markers(self):
        with TemporaryDirectory() as tmp:
            folder = Path(tmp)
            (folder / "world-copy").mkdir()
            result = dict(status="started", disabled_at_stop=True, plugin_errors=0,
                          event_or_task_error=False, owner_denied=False)
            run = dict(ready=True, stopped=True, exit=0, unsafe_diagnostics=0, workers=4,
                       jar_results=dict(VoidWorld=result, VoidProbe=result))
            report = dict(first=run, restart=run, network="isolated", players=2, minecraft="26.4.1",
                          profiles=["admission.default=strict", "VoidWorld=reviewed"],
                          plugins=[dict(name="VoidWorld", sha256=SHA), dict(name="VoidProbe", sha256="probe")])
            (folder / "result.json").write_text(json.dumps(report))
            clients = {"FieldTest": dict(connected=True, position=[4104.5, 100, 8.5]),
                       "RidgeTest": dict(connected=True, position=[12296.5, 100, 8.5])}
            for i, phase in enumerate(("first", "restart")):
                log = ("Admitted VoidWorld v1.0.0 using experimental GENERATOR_ONLY compatibility\n"
                       f"[VoidProbe] VOID FieldTest chunk=256,0 nonair={i} marker=GOLD_BLOCK\n"
                       f"[VoidProbe] VOID RidgeTest chunk=768,0 nonair={i} marker=GOLD_BLOCK\n")
                evidence = folder / (phase + ".log")
                evidence.write_text(log)
                state = folder / "world-copy" / (phase + "-void.json")
                state.write_text(json.dumps(clients))
            check(folder)
            for bad in (log.replace("nonair=1", "nonair=0"), log.replace("768,0", "256,0"),
                        log.replace("GOLD_BLOCK", "AIR"), log + log.splitlines()[-1]):
                evidence.write_text(bad)
                with self.assertRaises(ValueError):
                    check(folder)
            evidence.write_text(log)
            clients["RidgeTest"]["connected"] = False
            state.write_text(json.dumps(clients))
            with self.assertRaises(ValueError):
                check(folder)
