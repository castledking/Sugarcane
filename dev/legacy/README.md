# Experimental Bukkit compatibility on Sugarcane 26.4

The default is strict Folia admission. A green plugin list only describes plugins that made it through discovery. Inspect the startup log for rejected plugins and test real gameplay before updating a server.

## Plugin loader lifetime

An open Paper plugin shares the global provider list. Registering its locking wrapper as another writer to that list allowed later dependencies to appear multiple times. A restricted reader could retain a copy after disable and hit a closed jar while resolving an unrelated class. Patch 0005 registers each provider once and uses a copy-on-write list for restricted groups. Existing access rules still apply.

The [four-plugin regression](check_loaders.py) needs an unused directory, an accepted EULA file and local 26.4 inputs. It creates all plugins from source. From the repository root on Linux, with the four paths exported, run

```sh
unshare -Urn -- sh -ec 'ip link set lo up
python3 -B dev/legacy/check_loaders.py "$SERVER" "$MOJANG" "$EULA" "$OUT"'
```

With the original Paper control and the earlier Sugarcane build, append `--expect-failure` to the Python invocation to require the specific closed-jar failure. The patched jar has to disable the dependency, resolve a missing class normally and find the surviving provider. The test covers lookups that start after disable. In-flight lookups, general plugin reload and safe cleanup of plugin-owned resources need separate tests.

## Select reviewed builds

On a disposable instance, put only the entries you need in `config/sugarcane-legacy.properties` and restart. Remove an entry and restart to return it to Folia's default policy. The server never edits plugin descriptors. An absent file admits no legacy jars.

```properties
tps-hud=reviewed
no-enderman-grief=reviewed
WorldEditHotKey=reviewed
mace-glitch-fix=reviewed
TradableClaimBlocks=reviewed
ImageMOTD=reviewed
```

| Exact build | What this covers | Boundary |
| --- | --- | --- |
| TPS HUD 2.0.0+26.2 | The repeating task reads completed global-region tick durations. The join handshake follows the player. The server registers both channels, copies each timing payload and schedules its delivery on the receiving player. | The value describes the global region. It is neither a world average nor the player's local MSPT. No generic packet proxy. |
| No Enderman Grief 1-v3.1.2 | The Paper bootstrapper discovers the bundled data pack. The empty `enderman_holdable` tag takes effect on a fresh world. | No timers or general approval for other pack shims. Existing worlds may have different pack precedence. |
| WorldEditHotKey 1.0.0 | Synchronous player event and command dispatch. | The test substitutes a command receiver for WorldEdit. It verifies swap cancellation and dispatch, not world editing. |
| mace-glitch-fix 1.3.1 | Checks the victim and player attacker before a melee callback. A delayed placement correction follows its player. | Tested with developer mode off. No approval for other combat plugins or general event replay. |
| ImageMOTD 1.1.0 | Server list ping on the network thread with a precomputed banner or text fallback. | No timers or world access. Banner generation, concurrent admin reloads and protocol translators are outside this test. |
| TradableClaimBlocks 1.0 | Synchronous player command and interaction on the player owner. | Tested with GriefPrevention3D 19.3.2. The claim plugin is a required operational dependency. No timers, cross-player transactions or promise of economic atomicity. |

The [SF lab](../sf/README.md) checks the three additional builds.

### Reviewed Paper datapacks

The [bundled review list](../../canvas-server/src/main/resources/io/papermc/paper/sugarcane/compat/reviewed-packs.properties) pins 19 exact Jodek builds, including the existing No Enderman Grief review. They share an empty plugin and a bootstrapper that registers the embedded pack at datapack discovery. Each JAR was checked separately for code and content. These builds contain no command functions. Keep the original JAR and descriptor. To try an individual build, set its name to `reviewed` in the local compatibility file, for example `craft-elytras=reviewed`. The server still compares the fingerprint of all loaded entries. A local digest does not authorize a Paper bootstrapper.

An enabled datapack can change recipes, loot tables, height rules and other world data. Use a disposable world first. On 26.4, both clients kept glass drops after mining by hand and retained the Elytra recipe through restart. Other additions have discovery and persistence evidence only. Existing worlds can have a different pack order. Automatic function dispatch remains disabled. Packs with command functions require their own review of triggers and ownership.

[LegacyProfiles](../../canvas-server/src/main/java/io/papermc/paper/sugarcane/compat/LegacyProfiles.java) pins the contents of each reviewed build, including descriptors, classes and resources. A repack with different entry order or an edited resource needs review. Check the exact loader input with `python3 dev/legacy/fingerprint.py path/to/plugin.jar`. The fingerprint is independent of ZIP timestamps and compression. It is distinct from a whole-file checksum.

For a locally audited Bukkit plugin such as the fixture, use its exact descriptor name and `owner-timers:<fingerprint>`. This profile excludes custom loaders and declared libraries. Review external dependencies, class loading, shared mutable state, all callback captures and direct world accesses first. A fingerprint confirms which code was reviewed. It cannot establish thread safety. All plugins still run with server privileges and can call unsafe third-party code. There is no sandbox or automatic conversion of an arbitrary plugin.

## Optional player teleport veto

With `bridge.player-teleport-veto=true` in the same properties file, a Bukkit API player `teleportAsync` request first passes the Canvas `EntityTeleportAsyncEvent` listeners. If they allow it, Sugarcane calls `PlayerTeleportEvent` once on the source owner. Either veto uses the native cancellation path and completes the API request with `false`. A Bukkit destination edit also fails closed because the new target would bypass the earlier native checks. Cancel and request a separate transfer for redirects. Canvas still performs normal validation before moving the player.

This opt-in changes listener behavior server-wide. Review **all** installed teleport listeners, including native plugins that already handle Canvas events. A listener can use the source player and destination coordinates. It cannot synchronously read destination blocks on a remote owner. No support for arbitrary event replay, portals, respawns or non-player teleports is implied. The flag defaults to off.

### Destination materials for a reviewed listener

This experimental option is off by default. Use it only after reviewing the listener and testing the exact build. It applies to a Folia-declaring Bukkit plugin with no external libraries in its descriptor. Strict admission, scheduler settings and anti-cheat settings stay in force. Obtain the ordered entry digest with `python3 dev/legacy/fingerprint.py plugin.jar`. Combine these settings in `config/sugarcane-legacy.properties`, replacing the example name and digest.

```properties
bridge.player-teleport-veto=true
bridge.teleport-materials.ExamplePlugin=<64 lowercase hexadecimal digits>
```

When a matching listener is enabled, a player API transfer to a different region can asynchronously load or generate up to four destination chunks **before** Canvas or Bukkit listeners veto the transfer. The destination region must own the complete area. It copies 36 materials, one block in each horizontal direction, from one below the target through two above. Temporary chunk tickets last through sampling, including failure or timeout. No region waits for another. The source player scheduler rechecks the player, world and reader set before starting the normal Canvas path. Competing requests during preparation, a changed target block, an expired observation or a failed pinned listener can deny the transfer. Check the returned future.

Only direct `Block.getType()` calls from the pinned plugin's class loader inside that veto listener can read the copied materials. Other listeners including nested events, block data, inventory access, unrelated coordinates and writes still take the normal checked paths. The observation is historical and cannot guarantee a safe landing or detect a later block change. It expires after one second, and the load and copy have a ten-second timeout. No observation is cached across events. A mismatched digest leaves native admission unchanged and logs that the option was denied. Use `-Dsugarcane.traceTeleportMaterials=true` in an isolated test to count reads. These logs describe listener dispatch. Verify the final destination separately.

Run the [transfer tests](../compat/README.md#teleport-material-tests) before considering an opt-in. There is no bundled production pin.

## Execution model

- Native Bukkit plugins keep their normal Folia event and command dispatch. An exact, optional [async-only profile](../compat/README.md#scheduler-profile) enables asynchronous Bukkit tasks in a tracked plugin callback. It never infers an owner for synchronous timers. It confers no region access, no shared-state protection and no permission to submit from arbitrary background threads. The owner of any game state must still handle the work.

[Paper feature 0004](../../canvas-server/paper-patches/features/) hooks the two provider paths, lifecycle, listener and command entry points, Bukkit scheduler and two HUD operations. The server-side [bridge](../../canvas-server/src/main/java/io/papermc/paper/sugarcane/compat/) binds context for the duration of one plugin invocation. It never waits on another owner or replays an event later.

- A timer created in `onEnable` uses the global region. Only use it for global-safe work. A supported player or entity event and an entity-sent Bukkit plugin command use that entity's scheduler. Tasks created from a task inherit its target. Retirement drops the pending callback.
- Synchronous inventory open, close and interaction events (including clicks and drags) with a player actor follow that player. A delayed task must recheck the current view, item and permissions before editing them. The original container may have closed, moved or unloaded. This routing gives no ownership of a remote container or another viewer. Automated transfers such as `InventoryMoveItemEvent` have no implicit player owner.
- A block or chunk event uses its world and chunk address. Execution rechecks ownership and skips a chunk that is no longer loaded. Region timers do not add a chunk ticket. They can wait while a region sleeps.
- Runnable, consumer and BukkitRunnable synchronous timers use Folia ticks with a minimum one-tick delay. A Bukkit sync handle means execution on the identified owner. Two regions can execute the same plugin concurrently. There is no global ordering guarantee. Cancel by handle, ID or plugin. Disable closes the enable session, revokes queued callbacks and fences deferred HUD deliveries. Cancellation cannot interrupt plugin code already executing.
- The experimental `owner-and-async:<fingerprint>` profile adds Bukkit asynchronous immediate, delayed and repeating callbacks on Folia's async scheduler. Delays use 50 ms per requested tick. A callback needs a live invocation of that same plugin and the same classloader. The handle reports `isSync() == false`. A nested async timer is allowed. No world, region or entity ownership follows an async callback. Disable cancels queued tasks. Work already executing may finish and must handle cancellation. The older `owner-timers` and built-in reviews retain their original restrictions. See [the isolated tests](../compat/README.md).
- The separate `owner-and-async-worker:<fingerprint>` profile also accepts an immediate, one-shot asynchronous Bukkit task from a detached plugin worker. The exact plugin instance must be enabled, the caller and callback must share its classloader, and the caller must be off the tick threads. For `BukkitRunnable.runTaskAsynchronously(plugin)` the check looks one frame past that exact API method. A foreign plugin invoking a borrowed runnable still fails. An active frame for a different plugin is always refused. Without a frame, synchronous operations, delays and repeating submissions stay blocked. The task enters the same cancellation and disable tracking as the other async tasks. No tick ownership is assigned. A plugin still controls synchronization of its own database, caches and shutdown.
- With `owner-and-async`, a listener handling an asynchronous Bukkit `AsyncPlayerChatEvent` may enqueue an immediate, non-repeating synchronous reply. It follows the chatting player on the next available entity tick. The chat listener itself remains asynchronous. Explicit delays, repeating timers, detached jobs and other asynchronous events cannot inherit that target. Plugins must still check ownership of anything else the reply accesses.
- Other synchronous submissions without an owner, arbitrary worker threads, callbacks loaded by another plugin and unknown senders fail with a diagnostic. `callSyncMethod` also remains unavailable. Use entity and region schedulers for mutations. Direct cross-owner reads, synchronous cross-region teleport, arbitrary shared state, NMS access, inventory transactions, hot classloader reloads and server `/reload` have no compatibility guarantee. Native plugins keep their original checks.

## Repeat the disposable tests

Supply the three original jars and matching Minecraft input. Each output directory must be new. Use JDK 25, Python 3.11+ and a previously accepted EULA. The harness uses only synthetic, whitelisted clients on loopback.

```sh
for mode in positive strict drift; do
  python3 -B dev/legacy/check.py build/libs/sugarcane-26.4-canvas-dev.jar \
    "$MOJANG" "$EULA" "$HUD" "$PACK" "$HOTKEY" "$WORK/$mode" --case "$mode" || exit 1
done
```

The positive test observes both client channels after a transfer of over 4,000 blocks, drops an early connection, exercises a fixed block and chunk, and checks cancellation, configuration reload, disable and diagnostics. The two controls must reject all four legacy plugins with the vanilla tag intact. One has no opt-in file. The other alters a resource in each copy after fingerprinting. See `result.json` and `console.log` per trial. Never install the lab fixtures in production.

## Respawn destinations

Patch 0019 adds the experimental [PlayerRespawnRequestEvent](../../canvas-api/src/main/java/io/papermc/paper/sugarcane/event/PlayerRespawnRequestEvent.java) for plugins ported to this fork. Standard Bukkit `PlayerRespawnEvent` listeners still need a port. There is no safe point to invoke arbitrary Bukkit handlers between Canvas removing the player and the new region taking ownership.

1. Read player state during the request on its original owner. A listener may propose fixed coordinates, eligible vanilla spawn kinds and destination worlds to defer to. All inputs are copied. The event closes after dispatch. Avoid teleporting, respawning recursively, accessing foreign chunks or retaining the player for remote work.
2. For a death, `proposeIf` can attach a check already running on the destination owner. Return immediately. Never join or block. Only a true result from an enabled plugin is eligible when the request is finalized. Submit a fallback first. Failed checks and checks still pending after 60 owner ticks are skipped. A duplicate client request during the wait does not start a second respawn. A disconnected or replaced session cannot transfer its pending decision to the next player.
3. The server freezes the proposals on the source owner. After vanilla determines whether a bed or anchor is valid, it applies matching proposals in registration order. Each exclusion refers to the destination selected so far. A missing or unloading world is skipped. Fixed coordinates have finite-value and world-height checks. Their safety, permissions and continued suitability are the proposing plugin's responsibility.
4. Canvas `PlayerRespawnAsyncEvent` still has the final say. Treat the player as unavailable here. Use `PlayerPostRespawnAsyncEvent` for owner-local actions at the selected destination. Bed, anchor and missing-block flags describe vanilla's determination before overrides. A redirect away from the anchor landing position leaves its charge alone.

A true safety check describes the observed blocks at check time. A later block change, native redirect or moderation update can still alter the outcome. Recheck authoritative state after placement and keep movement restrictions active during any correction. Pending validation does not support End credits. Test each adapter with real player transfers before use.
