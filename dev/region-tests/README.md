# Disposable 26.4.1 integration test

Run from the branch root after building the launcher. Use JDK 25, Python 3.11 or newer and a Minecraft 26.4.1 server jar matching the Paperclip download digest. Supply an existing EULA file that you have accepted. The output directory must be new.

```sh
python3 -B dev/region-tests/run.py \
  build/libs/sugarcane-26.4.1-canvas-dev.jar \
  /path/to/mojang_26.4.1.jar /path/to/eula.txt \
  "$(mktemp -d)/run"
```

The runner binds to an ephemeral loopback port, disables RCON and query, and allows one offline test identity. It first queues a console stop during startup so the server generates a complete world and exercises early command processing. It then configures longer retention in the Nether and End, runs the writer checks, builds two test plugins and restarts the disposable world. Never load those plugins on a real server.

## Acceptance checks

- The 26.4.1 simulation, legacy and SF labs set four region workers in their disposable Paper configuration and check the actual Canvas scheduler startup line. A small JVM can otherwise default to a single worker. The reported count describes available workers. Parallel execution of a particular pair of callbacks needs separate evidence.
- Heap, direct, sliced and multi-component Netty buffers must return the same two long values after a nonzero prefix.
- [LegacyPulse](LegacyPulse.java) must observe native rejection of an unreviewed Bukkit timer and a diagnostic for an ownerless synchronous call. Its explicit [source adapter](GlobalTimers.java) runs reviewed, world-independent timers on the global tick. A config reload changes the period, cancels old handles and opens a new generation. The second generation disables the fixture. No callbacks may survive cancellation, reload or disable. IDs are local to the adapter. This is not a server reload test.
- A protocol 779 client joins. An arrow inside a stone block must retain horizontal motion. Adult and baby villagers must tick near a composter. These are smoke checks, with no assertion about normal arrow impact, job allocation or trading behavior.
- The [lab](Lab.java) adds a pearl 8,192 blocks away, checks that the player is on a different owner, clears tracking, and submits the same Canvas snapshot twice. The player must track exactly one pearl with the original identity. This tests the duplicate restore path. Cold login races and replacement during a hand-off remain open.
- With view distance 9 and simulation distance 3, the player moves seven chunks away from a burning furnace. The lab observes the furnace without adding a chunk ticket for it. Tick 1 allows a transition. All 28 samples at ticks 5 through 275 must report a loaded `BORDER` chunk with unchanged fuel. Returning must restart fuel consumption. Disconnect must remove the session.

Inspect `init.log`, `console.log` and `result.json` in the output directory. The JSON includes the launcher digest, positions, lifecycle events and exit code. A failed startup may end before the result file is written.

## Comparison

The earlier native tests use Folia 26.3 as a control for the 26.3 branch. This harness uses 26.4.1 and exercises fork-specific entry points. For SF, compare both 26.4.1 servers on matching disposable inputs. See the [SF lab](../sf/README.md).
