"""Check first import and restart evidence from boot.py for the stock Multiverse trio."""
import argparse
import json
import math
from pathlib import Path
import re

import yaml

CORE_581 = "bc3f34e2d747fdf024f44868747bb016b08fa11d98ccb4ffcac958f083151a83"
PLUGINS = {
    "Multiverse-Core": "5eef63454113aa9a0fe1b2e7a624c24b6020b0cbd16f9b2575b102a8f719de1c",
    "Multiverse-Inventories": "6e0c19a4bca45f8da1a231a3df0b8a9154708ea55d6fc0d8f4a2e3053b4d5a9f",
    "Multiverse-Portals": "345f0f296bb54e1fd98494260f93fb1ab97ba92f8ad7f6bfba129ea90021ea8d",
}
WORLDS = {"world": "minecraft:overworld", "world_nether": "minecraft:the_nether",
          "world_the_end": "minecraft:the_end"}


def check(root):
    result = json.loads((root / "result.json").read_text())
    expected = {**PLUGINS, "Multiverse-Core": CORE_581}
    jars = {p["name"]: p["sha256"] for p in result["plugins"]}
    if result["minecraft"] != "26.4.1" or jars not in (PLUGINS, expected):
        raise ValueError("Expected the exact 26.4.1 Multiverse fixture")
    worlds = yaml.safe_load((root / "world-copy/plugins/Multiverse-Core/worlds.yml").read_text())
    for phase in ("first", "restart"):
        run = result[phase]
        if (not run["ready"] or not run["stopped"] or run["exit"] or run["unsafe_diagnostics"]
                or any(run["jar_results"][p]["status"] != "started" for p in PLUGINS)):
            raise ValueError(f"Invalid {phase} lifecycle")
        log = (root / (phase + ".log")).read_text(errors="replace")
        if re.search(r"Cannot wait for chunk|Could not (?:check saved|verify|update|save adjusted) spawn|rejected adjusted spawn", log):
            raise ValueError(f"Failed deferred spawn check on {phase}")
        adjusted = re.findall(r"New Spawn for '([^']+)' is located at: [^:\r\n]+:([-\d.]+),([-\d.]+),([-\d.]+):", log)
        if phase == "restart" and ("Saved region-checked spawn" in log or adjusted):
            raise ValueError("Existing spawns were re-adjusted on restart")
        for name, x, y, z in adjusted:
            saved = worlds[WORLDS[name]]["spawn-location"]
            if (f"Saved region-checked spawn for {name}" not in log or
                    any(not math.isclose(float(n), saved[k], abs_tol=0.006) for k, n in zip("xyz", (x, y, z)))):
                raise ValueError(f"Adjusted spawn did not persist for {name}")
        print(phase, "passed,", len(adjusted), "adjusted spawn(s)")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("run", type=Path)
    check(parser.parse_args().run)
