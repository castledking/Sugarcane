# Experimental Bukkit compatibility on Sugarcane 26.3

The default is strict Folia admission. A green plugin list only describes plugins that made it through discovery. Inspect the startup log for rejected plugins and test real gameplay before updating a server.

## Select reviewed builds

On a disposable instance, put only the entries you need in `config/sugarcane-legacy.properties` and restart. Remove an entry and restart to return it to Folia's default policy. The server never edits plugin descriptors. An absent file admits no legacy jars.

```properties
tps-hud=reviewed
no-enderman-grief=reviewed
WorldEditHotKey=reviewed
```

| Exact build | What this covers | Boundary |
| --- | --- | --- |
| TPS HUD 2.0.0+26.2 | The repeating task reads completed global-region tick durations. The join handshake follows the player. The server registers both channels, copies each timing payload and schedules its delivery on the receiving player. | The value describes the global region. It is neither a world average nor the player's local MSPT. No generic packet proxy. |
| No Enderman Grief 1-v3.1.2 | The Paper bootstrapper discovers the bundled data pack. The empty `enderman_holdable` tag takes effect on a fresh world. | No timers or general approval for other pack shims. Existing worlds may have different pack precedence. |
| WorldEditHotKey 1.0.0 | Synchronous player event and command dispatch. | The test substitutes a command receiver for WorldEdit. It verifies swap cancellation and dispatch, not world editing. |

[LegacyProfiles](../../canvas-server/src/main/java/io/papermc/paper/sugarcane/compat/LegacyProfiles.java) pins the contents of each reviewed build, including descriptors, classes and resources. A repack with different entry order or an edited resource needs review. Check the exact loader input with `python3 dev/legacy/fingerprint.py path/to/plugin.jar`. The fingerprint is independent of ZIP timestamps and compression. It is distinct from a whole-file checksum.

For a locally audited Bukkit plugin such as the fixture, use its exact descriptor name and `owner-timers:<fingerprint>`. This profile excludes custom loaders and declared libraries. Review external dependencies, class loading, shared mutable state, all callback captures and direct world accesses first. A fingerprint confirms which code was reviewed. It cannot establish thread safety. All plugins still run with server privileges and can call unsafe third-party code. There is no sandbox or automatic conversion of an arbitrary plugin.

For independent background work, use `owner-and-async:<fingerprint>` instead of `owner-timers`. The opt-in adds immediate, delayed and repeating Bukkit async tasks from the same plugin within a bound call. They use Folia's async scheduler with 50 ms per tick on the wall clock. An async task can schedule another async task. Synchronous work submitted from the async callback is rejected because it has no region owner. Detached worker submissions stay blocked. Callbacks already running when a plugin is disabled cannot be interrupted.

## Execution model

[Paper feature 0004](../../canvas-server/paper-patches/features/) hooks the two provider paths, lifecycle, listener and command entry points, Bukkit scheduler and two HUD operations. The server-side [bridge](../../canvas-server/src/main/java/io/papermc/paper/sugarcane/compat/) binds context for the duration of one plugin invocation. It never waits on another owner or replays an event later.

- A timer created in `onEnable` uses the global region. Only use it for global-safe work. A supported player or entity event and an entity-sent Bukkit plugin command use that entity's scheduler. Tasks created from a task inherit its target. Retirement drops the pending callback.
- Inventory open, close, click and drag timers follow the acting player. This grants no ownership of a remote container or other viewers. An automated transfer has no implied player.
- A block or chunk event uses its world and chunk address. Execution rechecks ownership and skips a chunk that is no longer loaded. Region timers do not add a chunk ticket. They can wait while a region sleeps.
- Runnable, consumer and BukkitRunnable synchronous timers use Folia ticks with a minimum one-tick delay. A Bukkit sync handle means execution on the identified owner. Two regions can execute the same plugin concurrently. There is no global ordering guarantee. Cancel by handle, ID or plugin. Disable closes the enable session, revokes queued callbacks and fences deferred HUD deliveries. Cancellation cannot interrupt plugin code already executing.
- Unsupported synchronous timer contexts include unowned or asynchronous events, arbitrary worker threads, callbacks loaded by another plugin and unknown senders. `callSyncMethod` remains unsupported. Async Bukkit timers require the separate opt-in above. Use Folia's async scheduler for independent work. Use entity and region schedulers for mutations. Direct cross-owner reads, synchronous cross-region teleport, arbitrary shared state, NMS access, inventory transactions, hot classloader reloads and server `/reload` have no compatibility guarantee. Native plugins keep their original checks.

## Repeat the disposable tests

Supply the three original jars and matching Minecraft input. Each output directory must be new. Use JDK 25, Python 3.11+ and a previously accepted EULA. The harness uses only synthetic, whitelisted clients on loopback.

```sh
for mode in positive strict drift; do
  python3 -B dev/legacy/check.py build/libs/sugarcane-26.3-canvas-dev.jar \
    "$MOJANG" "$EULA" "$HUD" "$PACK" "$HOTKEY" "$WORK/$mode" --case "$mode" || exit 1
done
```

The positive test observes both client channels after a transfer of over 4,000 blocks, drops an early connection, exercises a fixed block and chunk, and checks cancellation, configuration reload, disable and diagnostics. The two controls must reject all five legacy plugins with the vanilla tag intact. One has no opt-in file. The other alters a resource in each copy after fingerprinting. See `result.json` and `console.log` per trial. Never install the lab fixtures in production.

## Concurrent AuraSkills menus

AuraSkills 2.4.2 declares Folia support. With two viewers in separate regions,
Slate could apply metadata to a shared filler while another region was using it.
The resulting menu exception could disconnect a viewer. For the tested archive,
opt in with this line in `config/sugarcane-legacy.properties` before startup.

```properties
bridge.auraskills-fill=c1fb8cd4c5bb74d10a856493abeb1f0b5f7877cccb845081f2f8c1aabadb7148
```

Sugarcane clones the item returned at each of the two template reads in
`FillData.placeInMenu`. The original JAR, plugin admission and schedulers stay
unchanged. Other builds skip the rewrite. Each trial used two non-operators
8,192 blocks apart, 18 opens per viewer on each of two boots and checks for
complete window contents, disconnects and errors.

The 26.3 trial included ItemJoin 6.1.9-b1154 with all 24 default items.
Both players retained the tagged sword. Other hotbar actions and animation
timers remain unverified. The fixture is `dev/compat/check_fill.py` on
`canvas/26.4.1` with the optional `--itemjoin` argument.

## OldCombatMechanics 2.8.1 on 26.3

The default updater and the join-time player store both request async tasks. For the reviewed build, set the following line in `config/sugarcane-legacy.properties` before starting the server.

```properties
OldCombatMechanics=owner-and-async:5e7614b4001ba851e7101e89209cd78ad29e78de3bbf95aa48ef845a7a2f0b7a
```

The two-player trial in `dev/compat/check_combat.py` on `canvas/26.4.1` uses protocol 777 and the unchanged 26.3 plugin. It measures damage from actual attack packets with the target guarding and after release. Update checks cannot reach remote services during these tests. This does not establish compatibility with the later packet and item components in Minecraft 26.4 or 26.4.1.
