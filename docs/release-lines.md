# Sugarcane release lines

The repository keeps each Minecraft version on its own branch. The Paper line runs traditional Paper simulation. The Canvas line uses region threading and Sugarcane's legacy compatibility layer. The default branch tracks Canvas 26.4.1. Builds from 16 on are released here. The older [Paper fork](https://github.com/castledking/Sugarcane-paper) keeps builds 3 to 15.

| Minecraft | Paper source today | Canvas source today | Port status |
| --- | --- | --- | --- |
| 26.4.1 | `paper/26.4.1` | `canvas/26.4.1` | Both editions released as [build 17](#build-17) |
| 26.4 | `paper/26.4` at `dd4d70c472` | `canvas/26.4` | Ends with build 14. Keep the last 26.4 revisions separate from 26.4.1 |
| 26.3 | `paper/26.3` | `canvas/26.3` | Earlier owner-aware timers. Later adapters still need backporting |
| 26.2 | `paper/26.2` | [Canvas a631d9d](https://github.com/CraftCanvasMC/Canvas/tree/a631d9d7f16e2ea127cb731a31775206877038be) | Feasibility review only |
| 26.1.2 | `paper/26.1.2` | [Canvas abd7a65](https://github.com/CraftCanvasMC/Canvas/tree/abd7a65bc838bdb26e8b1146c3a48f0e0104416d) | Feasibility review only |
| 1.21.11 | `paper/1.21.11` | [Canvas f67ba08](https://github.com/CraftCanvasMC/Canvas/tree/f67ba0858e89da80ae773c8d813c8f786d5c46a9) | Feasibility review only |

## Packaging

The versioned branch names are `paper/<version>` and `canvas/<version>`. Include the flavor in every new asset name. A single release tag can contain assets from multiple branches. Record the exact commit and SHA-256 for each asset separately because the tag itself points at only one commit. Keep existing release URLs and checksums intact wherever possible.

Build both launchers with the same positive `BUILD_NUMBER`. Use `:paper-server:createPaperclipJar` on Paper and `:canvas-server:sugarcaneJar` on Canvas after applying the corresponding patches. Stage a 26.x pair in a fresh directory from this branch with Python 3.11 or newer.

```sh
python3 -B dev/release/stage_pair.py 26.4.1 17 "$PAPER" "$CANVAS" "$STAGING"
(cd "$STAGING" && sha256sum -c SHA256SUMS)
```

This checks server type, version, numbered API coordinate, bundled API bytes and matching Mojang pins. It preserves each input byte for byte. It creates no tags or GitHub releases. Publish only after testing those same files. The previous 1.21.11 Paper API uses an unnumbered snapshot coordinate. That version needs a separate build provenance check before adding it to this tool. The historical Paper release workflow does not collect the two flavors automatically.

## Backport plan

1. Bring the later scheduler fixes and adapters to 26.3 first. Start with the existing region branch. Compare each vanilla restoration against the matching Paper branch and keep individual patch attribution. Run the ownership and machine tests before plugin tests.
2. On 26.2, start with the existing upstream Canvas Java 25 and Paper-based patch layout. Reapply the Minecraft and Paper feature patches in order and review every failed hunk against the generated sources. Retest simulation distance, teleports, unload, tick ownership and disable handling on that protocol.
3. On 26.1.2, Canvas uses its own Folia upstream rather than the later Paper layout. Rebase the scheduler, event and world hooks onto that generated tree. Audit which changes Folia already supplies before copying any patch.
4. On 1.21.11, Canvas uses Folia and targets Java 21. Seven Sugarcane compatibility classes currently use `ScopedValue`. An ordinary Java 21 deployment requires an alternative such as nested thread-local scopes with strict restoration and removal in a finally block. Test reentrancy, exceptions and worker reuse. Review mapped game classes, plugin adapters and protocol fixtures independently. Disable any adapter whose precise targets or ownership contract cannot be verified.

The current Canvas branch changes 29 feature patches and the server build patch relative to upstream. The older branches have not been built in this review. No plugin pass on one version implies the same result on another.

## Build 17

Download from [castled.codes](https://castled.codes/sugarcane/downloads) or [GitHub](https://github.com/castledking/Sugarcane/releases/tag/build-17). The tag points to Paper 26.4.1. Canvas 26.4.1 remains a [test version](release-notes/canvas-26.4.1.md).

All six builds support the [optional visibility filters](visibility.md). The [performance comparison](https://castled.codes/sugarcane/benchmarks#visibility) measures two Canvas development builds with the same settings. Each released JAR passed 18 visibility checks with two connected clients. Across the six server test suites, 58,860 tests passed, 132 were skipped and none failed.

| File | Edition | Commit | SHA-256 |
| --- | --- | --- | --- |
| `sugarcane-1.21.11-17.jar` | Paper | [b290dac431](https://github.com/castledking/Sugarcane/commit/b290dac431f24d1429988292de3321f1e3240511) | `9b2843fb2067b812027afd15712cbdd8697c0406e80d156e96893c3722a1313a` |
| `sugarcane-26.1.2-17.jar` | Paper | [64fe60b652](https://github.com/castledking/Sugarcane/commit/64fe60b6526a3d55fe8de76fffb9811e410fe625) | `ec3ce33678ddde4e1f6fac08cf087920f89c478151d2154977fffbab5902716c` |
| `sugarcane-26.2-17.jar` | Paper | [59dc632dac](https://github.com/castledking/Sugarcane/commit/59dc632dac2639f119e7cd7941fa264687250112) | `0a5d7801bd1f4cbe1a6690f9c033e377d9f914cef94717d02751b17b65ef63a4` |
| `sugarcane-26.3-17.jar` | Paper | [583915fe4a](https://github.com/castledking/Sugarcane/commit/583915fe4af239e0491bf4509e6148ea1905466a) | `ce4e46ee5d09c167b22ebc503e76bcb603fc19091d7f6dd81aaa7a1d83deca83` |
| `sugarcane-26.4.1-17.jar` | Paper | [2941434660](https://github.com/castledking/Sugarcane/commit/2941434660607c1e88e1aaa05f2d459225c82434) | `86a1f57620812e9f003a7fdd06e7a2eb4186ebf9004c84a6ba51dea4e9273cd0` |
| `sugarcane-26.4.1-canvas-17.jar` | Canvas | [e10fbafaff](https://github.com/castledking/Sugarcane/commit/e10fbafaff1e8f79c2d9e98b052c6ec0ad723ac3) | `2c0bdece26f303ed8a9a894c60069af9d694708b3f1ba17f6995b505aee75dd5` |

## Build 16

Released on [GitHub](https://github.com/castledking/Sugarcane/releases/tag/build-16) and on [castled.codes](https://castled.codes/sugarcane/downloads). The tag points at the Paper 26.4.1 commit. The Canvas jar is a test version. Its [release notes](release-notes/canvas-26.4.1.md) list the fixes, their limits and the known problems.

| File | Edition | Commit | SHA-256 |
| --- | --- | --- | --- |
| `sugarcane-1.21.11-16.jar` | Paper | [b8c8b5f9a9](https://github.com/castledking/Sugarcane/commit/b8c8b5f9a9) | `7c407a8d0a9e393eaca1dc67e1e2a9c464758033ad366dd45623bcdb6d32b2d7` |
| `sugarcane-26.1.2-16.jar` | Paper | [13f01843a8](https://github.com/castledking/Sugarcane/commit/13f01843a8) | `411b0e5859bf9ab1ec3576ca1fe0491b6417405f8d3d8cc06bc5634e74b5e5cd` |
| `sugarcane-26.2-16.jar` | Paper | [061028db1c](https://github.com/castledking/Sugarcane/commit/061028db1c) | `0f13c58a6c5b29f71c2b8d64e5be5f656238344e04f4d7bd813668b6713155db` |
| `sugarcane-26.3-16.jar` | Paper | [fbccdcff80](https://github.com/castledking/Sugarcane/commit/fbccdcff80) | `b36f3b14eb3e5fc960c2db2924e64d70fd98c68ee40aa088f1a98b6dedb80bd9` |
| `sugarcane-26.4.1-16.jar` | Paper | [aa29342128](https://github.com/castledking/Sugarcane/commit/aa29342128) | `bbb5120758033da589427bff54e0543cc776391686d3fb81e78d2a5df6b817f7` |
| `sugarcane-26.4.1-canvas-16.jar` | Canvas | [b26cf91e8b](https://github.com/castledking/Sugarcane/commit/b26cf91e8b) | `3f3f2569cf230305bb83d0e16628119231c6503f224c43f722138f63717ef976` |

BetterTeams and Multiverse-Core have not been tested on the Canvas jar.

## 26.4.1 candidates from 2026-12-20

These launchers were never released. They used Java 25. The Paper source was `586c4a62ea` with `BUILD_NUMBER=16`. The Canvas runtime was built from `55b2aae859`. The hashes below identify the tested launchers. A later build from the branch can differ, even when the filename is identical.

| Launcher | SHA-256 |
| --- | --- |
| `Sugarcane-26.4.1-paper-16.jar` | `184aa78295069aa9e92a52d77a1a38b6d42bf0065c3c5d09693b125087f84781` |
| `Sugarcane-26.4.1-canvas-16.jar` | `8b69aa3a980123e920a6a099446dcd930c2a9beacccebfc097730868f9c06d20` |

### Acceptance tests

All server samples used disposable, network-isolated worlds. The player checks used synthetic loopback clients. These measurements cover the named actions only. The 26.4 plugin inventory remains a separate dataset.

- [Machine and ownership checks](../dev/region-tests/README.md) passed on Canvas with four region workers. The furnace stayed loaded at BORDER with unchanged fuel, resumed at ENTITY_TICKING, and the distant pearl recovered. Arrow and villager checks passed.
- [Scheduler tests](../dev/compat/check_async.py) initially caught an ownerless synchronous submission from nested and worker async callbacks. The revised tests verify immediate, delayed and repeating refusal, cancellation, disable, sender ownership for chat replies and denial of detached chat continuations. The negative admission cases intentionally reject a plugin. Some probes disable themselves.
- [Travel checks](../dev/compat/check_travel.py) used a disposable nine-plugin 26.4 fixture upgraded to 26.4.1. EssentialsX 2.22.0 and Multiverse-Core 5.9.0 passed End arrival, cancelled summon with no charge, successful summon within one block, permission denial and persistent flat world creation. Essentials still logs an unsupported server version. The pinned Essentials backup timer registered during player configuration without an event exception. These tests did not execute external backup commands.
- [BetonQuest](../dev/compat/check_quest.py) matched on both flavors. The first player gained two emeralds exactly once. The other player's pending objective survived restart and paid out once. The test verified SQLite state as well as inventories.
- [TradePro 2.4](../dev/compat/check_trade.py) passed a same-region two-player exchange, restart persistence and cancellation with item counts intact.
- [DeluxeMenus 1.14.1-Release](../dev/compat/check_deluxe.py) passed personalized menu opens, refresh and navigation across both starts. PlaceholderAPI 2.12.3 logged a failed hash-list download in the isolated network. Its external checks remain unverified.
- [FastAsyncWorldEdit 2.16.4-SNAPSHOT+947c8c5](../dev/compat/check_edits.py) passed the experimental bridge sample with two players, block counts, barrel data, light changes and serialized history. This required the explicit bridge option. Broader editing operations remain unverified.

### Ownership scope

An async callback does not acquire a region or the global tick merely by calling a synchronous Bukkit timer. The four reviewed global exceptions here are TradePro's enable-time configuration worker, the pinned Essentials `Backup` repeating timer with matching whole-minute delay and period, immediate one-shot callbacks from five reviewed classes in the pinned ResourcePackManager 2.4.6 jar, and immediate one-shot callbacks from two reviewed classes in the pinned AdvancedBan 2.3.0 jar. All retain plugin session, classloader and disable checks. The change can expose other plugins relying on implicit global scheduling. Review the individual callbacks before widening support.
