# Patch map for Minecraft 26.4

This SF candidate merges [Canvas b8fb1e95](https://github.com/CraftCanvasMC/Canvas/tree/b8fb1e954efd2537cee1b20b6176db09465d1872) with the Sugarcane 26.3 region port. Canvas pins [Paper b7147929](https://github.com/PaperMC/Paper/tree/b7147929abeedb8609c44bfef76cdb0ea24cfe39). Its next upstream commits move to 26.4.1. Keeping 26.4 separates region-threading tests from a Minecraft upgrade.

## Maintained changes

The numbers below refer to [Minecraft features](../canvas-server/minecraft-patches/features) and [Paper features](../canvas-server/paper-patches/features) in this branch. Canvas owns the first five Minecraft features and the first Paper feature. Sugarcane's 26.3 commit IDs and previous patch numbers are listed alongside their replacements.

| Feature | Origin in Sugarcane 26.3 | Behavior on Canvas |
| --- | --- | --- |
| Paper 0002 and build scripts | `17d95bec94`, `74b2cb3051`, `7dd0eeacf5` | Sugarcane brand and local build time from Git, classic Bukkit version, Canvas/Folia/Paper compatibility IDs. Fork builds skip Canvas update comparisons. |
| Paper 0003 | `17d95bec94`, `1b0d08ff2d`, `02537ddda0`, `adc12902df` | World and global defaults, including settings moved from Spigot into Paper, including piston duplication, headless pistons and permanent block breaking. Retain Folia's movement restriction for unloaded chunks. |
| Paper 0004 | Original Sugarcane work | [Exact-build admission, owner-scoped timers and plugin profiles](../dev/legacy/README.md). Native Folia guards remain active. |
| Paper 0005 | Original Sugarcane fix in Paper's classloader storage | [Plugin disable regression](../dev/legacy/README.md#plugin-loader-lifetime). Register the global provider list once. Each open plugin keeps its own lookup lock and restricted plugins keep their dependency checks. |
| Paper 0006 | Original Sugarcane changes in Paper's Bukkit scheduler and the existing compatibility bridge | [Experimental async profile](../dev/compat/README.md). Dispatch explicit Bukkit async tasks through Folia, with plugin lifetime checks and no inferred region owner. Strict admission stays enabled by default. |
| Paper 0007 | Original Sugarcane work | Recognize a separately pinned async-only scheduler for native Bukkit plugins. Async chat can pass one immediate task to its sender under the owner-and-async profile. |
| Paper 0008 | Original Sugarcane work using Moonrise chunk tickets and Folia scheduling | [Read-only destination materials](../dev/legacy/README.md#destination-materials-for-a-reviewed-listener) in a separately pinned native teleport listener. All live access stays on the owner. |
| 0006 | Moonrise delta 0003, `dcb787919a`, `75fa4caaf6`, `02537ddda0` | Tick-range and view-range tickets expire independently. The receiving world's ticket manager samples the delay when inserting the ticket. No mutable process-wide timeout. |
| 0007 | `1b1d6c415b`, `1b0d08ff2d` | Preserve motion when an arrow is found embedded in a block. Through-block margin hits are opt-in and can affect PvP. |
| 0008 | 0027, `08093b3fcf`, `bf5930acd0` | Shuffle only the current region's eligible spawn list with thread-local randomness. Check the destination owner before an attached hopper searches. |
| 0009 | `f14e93b2c2`, `1b0d08ff2d`, Taiyou06 / Leaf 0170 | Restrict the bulk writer to writable array storage. Direct and composite buffers use Netty writes. A detached NIO view can silently discard the payload. |
| 0010 | 0038, `adc12902df`, `bf5930acd0` | Apply the original behavior-rate keys to declarative AcquirePoi and ValidateNearbyPoi factories. |
| 0011, 0017 | 0039, `adc12902df`, `a5bdc1872a` | Bounded POI queue and Purpur search options. Cap the world radius by the goal's range and 48 blocks. Preserve Canvas load policy and defer an unowned search. |
| 0012 | 0040, `adc12902df`, Purpur | Optional stuck-villager AI reduction and golem limit. Missing or foreign blocks cannot establish confinement. Skip an unowned golem search and cap the radius at 128. |
| 0013 | 0041, `a70497c2a5` | Ordered per-brain behavior groups, reusable running-task arrays, GateBehavior and ShufflingList changes. Keep Canvas/Leaf maps and Lithium invalidation. Check active groups as they run. |
| 0014, 0017 | 0042, `a70497c2a5`, `a5bdc1872a` | Stable entity distance order, one-search POI column cache, cached job-site slot and frozen-tick write avoidance. Keep Canvas's equivalent loop rewrites, local player lists, per-column ownership checks and dimension checks. Recheck any remembered competitor before reading its brain. |
| 0018 | Original Sugarcane work | Optional [Bukkit veto for API player transfers](../dev/legacy/README.md#optional-player-teleport-veto) after native Canvas checks. No owner bypass. |
| 0019 | Original Sugarcane work, extending Canvas respawn and Folia's entity scheduler | [Owner-side respawn proposals](../dev/legacy/README.md#respawn-destinations). Keep the existing player on its owner during bounded death checks, preserve the final native redirect and report the selected position after placement. Only consume an anchor for its original landing coordinates. |
| 0015 | 0043, `c42edf6b89`, Taiyou06 / Leaf `fde840e` | Share detached Moonrise light snapshots only. Copy other readers and preserve the vanilla packet format. |
| 0016 | `1b1d6c415b` | Recover duplicate pearl UUIDs at both imported player NBT and Canvas save-store entry points. Check identity before decoding and on add, issue tickets on the pearl owner, then recheck the login and live UUID before tracking on the player owner. Retired or replaced entities can lose the callback. |
| 0020 | Sugarcane fix for the upstream Pufferfish shortcut | Use greedy matching only for simple, single-item ingredients. Delegate overlapping choices, exact items, custom predicates and Bukkit recipes to Paper. |

The [helper classes](../canvas-server/src/main/java/io/papermc/paper/sugarcane) and [tests](../canvas-server/src/test/java/io/papermc/paper/sugarcane) live in the tracked server source set. Run `./gradlew :canvas-server:rebuildAllServerFeaturePatches` after committing feature edits inside the generated Minecraft and Paper repositories. Review the regenerated patches in the outer repository before reapplying. The generated sources themselves are disposable.

## Changes from the 26.3 region port

- Minecraft replaced the per-vein ore mask with column bounds. Old features 0010 and 0017 and their unused bitset cache were removed. The 26.4 generator runs directly.
- The 26.4 console creates its command source when consuming queued input. Old feature 0019 is redundant. The early-stop integration test still exercises that path.
- The POI trigger keeps Canvas's reused trigger and the Sugarcane tick-rate key. Frozen-tick write avoidance preserves the new Freezing effect. Miscellaneous activation, hopper chunk loading and TNT limits moved to Paper's world configuration. Existing world settings still take precedence.
- The 26.4 packet fixture uses the protocol 778 report and the matching Mojang digest. The 26.3 Folia control remains a separate test.

## Behavior and limits

Fresh worlds default to `chunks.delay-chunk-unloads-by: 0s` and `chunks.delay-view-distance-unloads-by: 10s`. A zero delay expires on the next ticket pass. Other ticket sources can still keep a machine active. Existing explicit values take precedence. Check migrated worlds for inherited long simulation delays.

The 26.4 defaults include miscellaneous activation range 128, hopper chunk loading, per-player mob spawns off, a TNT cap of 10,000, recipe spam limit 1,000, recipe packet limit 500 per four seconds and no player chunk-load rate cap. These settings need load testing. Region-local limits can add up across a world. Spawning fairness, cross-boundary redstone, hopper chains, double inventories, high-density AI, unload races and deterministic generation need separate verification.

The old `sugarcane.spawning.localMobcap` fields had no 26.3 code reading them, so this fork does not expose those controls. Its spawning path uses the upstream cap calculator. Anti-Xray 0024 contained only patch metadata drift. The old SurfaceRules and Beardifier ports had already left Sugarcane 26.3. The simulated Folia flag, metadata overrides and scheduler bypasses remain on the Paper line. The build counter, release workflows and deployment scripts also stay there. Nothing in the local launcher task publishes a build.

## Credits and redistribution

Keep the [GPLv3 license](../LICENSE), original author headers, and [bundled notices](../canvas-server/src/main/resources/META-INF/licenses) with the corresponding source. See also the [Sugarcane/Paper license and contributor exceptions](https://github.com/castledking/Sugarcane/blob/890ea900f39e5d252098f0c73ded4828b23f9f7e/LICENSE.md). Canvas carries the Folia and Paper work, including Moonrise by Spottedleaf. The port retains castledking's Sugarcane work.

The Purpur villager changes retain their MIT notices. The C2ME mask port remains in the 26.3 history. [Leaf at dde98e91](https://github.com/Winds-Studio/Leaf/tree/dde98e918ab9338fde5c14467c7e0522e4bd9dae) is a comparison reference. Sugarcane 0042 credits Leaf, including work corresponding to HaHaWTH's 0122–0124, Taiyou06's 0127, 0130, 0131 and 0177 and hayanesuru's 0252. Preserve Leaf's patch-specific licenses and any upstream exceptions. `Leaf-MIT.txt` applies only to MIT-designated code. The additional Leaf 0264 and 0295 proposals are outside this port. No third-party plugin code or server binary is vendored by the tests.
