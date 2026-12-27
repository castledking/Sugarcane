![Sugarcane](https://repository-images.githubusercontent.com/1504155505/024b613d-0079-42dd-a047-1e75f950bbb9)

# Sugarcane on Canvas · Minecraft 26.4.1

This is the experimental `canvas/26.4.1` line. Sugarcane's technical Minecraft patches run on [Canvas](https://github.com/CraftCanvasMC/Canvas/tree/080f5ae84ae97b75a0fae2e5e751ab598f8f9886) with Folia region ownership. Independent regions can simulate concurrently. Nearby machines still share the same region, and actions across regions do not share a global tick order.

Build 16 is its first [download](https://castled.codes/sugarcane/downloads#canvas), a test version. Use a copy of your world and keep production servers on the [Paper builds](https://castled.codes/sugarcane/downloads). Minecraft 26.4.1 uses protocol 779 and world data version 5141. Keep an untouched 26.4 backup before testing the upgrade. See the [version matrix and checks](docs/release-lines.md). Read the [latest changes and known problems](docs/release-notes/canvas-26.4.1.md).

## Build

Use a full Git checkout, JDK 25 and the included Gradle wrapper. Run the two invocations separately so Gradle loads the generated module scripts.

```sh
./gradlew applyAllPatches
./gradlew :canvas-server:sugarcaneJar :canvas-server:test --tests org.bukkit.support.suite.SugarcaneTestSuite
```

The runnable Paperclip jar is `build/libs/sugarcane-26.4.1-canvas-dev.jar`. The Canvas module names are intentional. The launcher and the patched server have different roles. Start the launcher in its own test directory and follow the Minecraft EULA prompts.

For a numbered local candidate, set `BUILD_NUMBER=16` on the second Gradle invocation. This embeds the numbered API and writes `build/libs/Sugarcane-26.4.1-canvas-16.jar`. It does not publish a release.

## Compatibility

- This branch tries eligible legacy Bukkit plugins automatically and logs a warning. Exact reviewed builds enable their Sugarcane adapters automatically by jar fingerprint; no per-plugin pins are needed. Use `admission.default=strict` in `config/sugarcane-legacy.properties` for opt-in testing. Read the [compatibility guide](dev/legacy/README.md) and [player tests](dev/compat/README.md#skript-and-invsee-on-264) before interpreting a green plugin list.
- Use an entity scheduler for an entity that can move, a region scheduler for a fixed block or chunk, and the global scheduler for global work. Preload asynchronously. Recheck ownership and session identity in callbacks. A teleport's submission result alone cannot establish arrival.
- [GlobalTimers](dev/region-tests/GlobalTimers.java) is a **test-only source adapter** for explicitly reviewed global tasks. It preserves cancellation handles and distinguishes plugin generations. It rejects `callSyncMethod`. It is independent of the runtime bridge.
- Cross-region synchronous reads, forced waits, global plugin reload, arbitrary Bukkit event replay, commands with unknown targets and unreviewed plugin binaries remain unsupported.

See the [patch map and attribution](docs/migration.md), [integration tests](dev/region-tests/README.md), [upstream Canvas documentation](CANVAS.md) and [license](LICENSE). Report issues with this branch to [Sugarcane](https://github.com/castledking/Sugarcane/issues). Include the commit, Java version, plugin versions and relevant owner-thread logs.
