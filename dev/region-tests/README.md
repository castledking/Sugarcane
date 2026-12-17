# Disposable 26.3 integration test

Run from the branch root after building the launcher. Use JDK 25, Python 3.11 or newer and a Minecraft 26.3 server jar matching the Paperclip download digest. Supply an existing EULA file that you have accepted. The output directory must be new.

```sh
python3 -B dev/region-tests/run.py \
  build/libs/sugarcane-26.3-canvas-dev.jar \
  /path/to/mojang_26.3.jar /path/to/eula.txt \
  "$(mktemp -d)/run"
```

The runner binds to an ephemeral loopback port, disables RCON and query, and allows one offline test identity. It first queues a console stop during startup so the server generates a complete world and exercises early command processing. It then configures longer retention in the Nether and End, runs the writer checks, builds two test plugins and restarts the disposable world. Never load those plugins on a real server.

## Acceptance checks

- Heap, direct, sliced and multi-component Netty buffers must return the same two long values after a nonzero prefix.
- [LegacyPulse](LegacyPulse.java) must observe native rejection of an unreviewed Bukkit timer and a diagnostic for an ownerless synchronous call. Its explicit [source adapter](GlobalTimers.java) runs reviewed, world-independent timers on the global tick. A config reload changes the period, cancels old handles and opens a new generation. The second generation disables the fixture. No callbacks may survive cancellation, reload or disable. IDs are local to the adapter. This is not a server reload test.
- A protocol 777 client joins. An arrow inside a stone block must retain horizontal motion. Adult and baby villagers must tick near a composter. These are smoke checks, with no assertion about normal arrow impact, job allocation or trading behavior.
- The [lab](Lab.java) adds a pearl 8,192 blocks away, checks that the player is on a different owner, clears tracking, and submits the same Canvas snapshot twice. The player must track exactly one pearl with the original identity. This tests the duplicate restore path. Cold login races and replacement during a hand-off remain open.
- With view distance 9 and simulation distance 3, the player moves seven chunks away from a burning furnace. The lab observes the furnace without adding a chunk ticket for it. Tick 1 allows a transition. All 28 samples at ticks 5 through 275 must report a loaded `BORDER` chunk with unchanged fuel. Returning must restart fuel consumption. Disconnect must remove the session.

Inspect `init.log`, `console.log` and `result.json` in the output directory. The JSON includes the launcher digest, positions, lifecycle events and exit code. A failed startup may end before the result file is written.

## Comparison

The external Sugarcane 26.3 adapter lab also ran the native Allium transfer, CrowBar/GPExpansion and furnace scenarios against upstream [Folia 26.3 build 31](https://github.com/PaperMC/Folia/commit/78a3f6279967dbc6dc26f7683e29ab7c35106861), jar SHA-256 `c6c4db65d72cad13f3c6b3ebb994298c787db4b71e849ce44153876b349a086e`. Both servers passed arrival, disconnect, reconnect and mixed marker checks. Folia's furnace consumed another 199 fuel ticks before it reached `BORDER`. The port stayed at 1,573 through tick 275 in this run. Compare relative fuel changes when repeating the test.

The separate viewer-region marker scenario uses a GPExpansion test patch. It does not establish support in an unmodified GPExpansion install. Those external plugin jars, their harness and upstream Folia are outside this self-contained check. This runner uses the fork's internal pearl entry point, so run the portable native lab when comparing unmodified upstreams. No throughput or speedup is implied by these results.
