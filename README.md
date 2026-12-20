# Sugarcane on Canvas · Minecraft 26.4

This is the experimental `feature/canvas-26.4` line. Sugarcane's technical Minecraft patches run on [Canvas](https://github.com/CraftCanvasMC/Canvas/tree/b8fb1e954efd2537cee1b20b6176db09465d1872) with Folia region ownership. Independent regions can simulate concurrently. Nearby machines still share the same region, and actions across regions do not share a global tick order.

Use a disposable world. Keep production servers on the [published Paper builds](https://castled.codes/sugarcane/downloads) during development. This 26.4 candidate keeps the same Minecraft data version as the SF server. See the [SF checks](dev/sf/README.md) before considering a migration.

## Build

Use a full Git checkout, JDK 25 and the included Gradle wrapper. Run the two invocations separately so Gradle loads the generated module scripts.

```sh
./gradlew applyAllPatches
./gradlew :canvas-server:sugarcaneJar :canvas-server:test --tests org.bukkit.support.suite.SugarcaneTestSuite
```

The runnable Paperclip jar is `build/libs/sugarcane-26.4-canvas-dev.jar`. The Canvas module names are intentional. The launcher and the patched server have different roles. Start the launcher in its own test directory and follow the Minecraft EULA prompts.

## Compatibility

- This branch tries eligible legacy Bukkit plugins automatically and logs a warning. Use `admission.default=strict` in `config/sugarcane-legacy.properties` for opt-in testing. Read the [compatibility guide](dev/legacy/README.md) and [player tests](dev/compat/README.md#skript-and-invsee-on-264) before interpreting a green plugin list.
- Use an entity scheduler for an entity that can move, a region scheduler for a fixed block or chunk, and the global scheduler for global work. Preload asynchronously. Recheck ownership and session identity in callbacks. A teleport's submission result alone cannot establish arrival.
- [GlobalTimers](dev/region-tests/GlobalTimers.java) is a **test-only source adapter** for explicitly reviewed global tasks. It preserves cancellation handles and distinguishes plugin generations. It rejects `callSyncMethod`. It is independent of the runtime bridge.
- Cross-region synchronous reads, forced waits, global plugin reload, arbitrary Bukkit event replay, commands with unknown targets and unreviewed plugin binaries remain unsupported.

See the [patch map and attribution](docs/migration.md), [integration tests](dev/region-tests/README.md), [upstream Canvas documentation](CANVAS.md) and [license](LICENSE). Report issues with this branch to [Sugarcane](https://github.com/castledking/Sugarcane/issues). Include the commit, Java version, plugin versions and relevant owner-thread logs.
