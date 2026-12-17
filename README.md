# Sugarcane on Canvas · Minecraft 26.3

This is the experimental `feature/canvas-26.3` line. Sugarcane's technical Minecraft patches run on [Canvas](https://github.com/CraftCanvasMC/Canvas/tree/0cb80d2cc5bbbf1d3c9eb4cbd5052cc912f0437f) with Folia region ownership. Independent regions can simulate concurrently. Nearby machines still share the same region, and actions across regions do not share a global tick order.

Use a disposable world. Keep production servers on the [published Paper builds](https://castled.codes/sugarcane/downloads) during development. The [Paper-based 26.3 branch](https://github.com/castledking/Sugarcane/tree/ver/26.3) retains the existing plugin ecosystem.

## Build

Use a full Git checkout, JDK 25 and the included Gradle wrapper. Run the two invocations separately so Gradle loads the generated module scripts.

```sh
./gradlew applyAllPatches
./gradlew :canvas-server:sugarcaneJar :canvas-server:test --tests org.bukkit.support.suite.SugarcaneTestSuite
```

The runnable Paperclip jar is `build/libs/sugarcane-26.3-canvas-dev.jar`. The Canvas module names are intentional. The launcher and the patched server have different roles. Start the launcher in its own test directory and follow the Minecraft EULA prompts.

## Compatibility

- Folia admission and thread checks remain the default. The [opt-in compatibility guide](dev/legacy/README.md) lists the exact reviewed builds, owner-aware Bukkit timers, diagnostics and disposable tests. No plugin is opted in by default.
- Use an entity scheduler for an entity that can move, a region scheduler for a fixed block or chunk, and the global scheduler for global work. Preload asynchronously. Recheck ownership and session identity in callbacks. A teleport's submission result alone cannot establish arrival.
- [GlobalTimers](dev/region-tests/GlobalTimers.java) is a **test-only source adapter** for explicitly reviewed global tasks. It preserves cancellation handles and distinguishes plugin generations. It rejects `callSyncMethod`. It is independent of the runtime bridge.
- Cross-region synchronous reads, forced waits, global plugin reload, arbitrary Bukkit event replay, commands with unknown targets and unreviewed plugin binaries remain unsupported.

See the [patch map and attribution](docs/migration.md), [integration tests](dev/region-tests/README.md), [upstream Canvas documentation](CANVAS.md) and [license](LICENSE). Report issues with this branch to [Sugarcane](https://github.com/castledking/Sugarcane/issues). Include the commit, Java version, plugin versions and relevant owner-thread logs.
