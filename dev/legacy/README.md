# Experimental Bukkit compatibility on Sugarcane 26.4.1

> This branch targets Minecraft 26.4.1 and protocol 779. Use the matching Mojang JAR and extracted 26.4.1 libraries. Existing 26.4 results below describe earlier tests. See the [26.4.1 checks](../../docs/release-lines.md) for results on this branch.

This experimental branch automatically tries eligible Bukkit plugins using the owner-and-async profile. This includes Bukkit descriptors with `folia-supported: false`. Treat an explicit opt-out as a compatibility warning. Use strict mode to require individual review. A green plugin list only describes plugins that made it through discovery. Inspect the startup log for rejected plugins and test real gameplay before updating a server.

## Plugin loader lifetime

An open Paper plugin shares the global provider list. Registering its locking wrapper as another writer to that list allowed later dependencies to appear multiple times. A restricted reader could retain a copy after disable and hit a closed jar while resolving an unrelated class. Patch 0005 registers each provider once and uses a copy-on-write list for restricted groups. Existing access rules still apply.

The [four-plugin regression](check_loaders.py) needs an unused directory, an accepted EULA file and local 26.4.1 inputs. It creates all plugins from source. From the repository root on Linux, with the four paths exported, run

```sh
unshare -Urn -- sh -ec 'ip link set lo up
python3 -B dev/legacy/check_loaders.py "$SERVER" "$MOJANG" "$EULA" "$OUT"'
```

With the original Paper control and the earlier Sugarcane build, append `--expect-failure` to the Python invocation to require the specific closed-jar failure. The patched jar has to disable the dependency, resolve a missing class normally and find the surviving provider. The test covers lookups that start after disable. In-flight lookups, general plugin reload and safe cleanup of plugin-owned resources need separate tests.

## BetterTeams 5.1.9 on Canvas 26.4.1

The [two-player BetterTeams and ChatColor2 fixture](../compat/README.md#betterteams-and-chatcolor2-on-canvas-2641) documents a separate `BetterTeams=reviewed` option for one native build that also uses legacy Bukkit timers. Set `useTeams: false` in the BetterTeams config before starting it. The reviewed adapter rejects the unsupported scoreboard mode at startup. The generic async-only option does not install the BetterTeams adapter.

## Select reviewed builds

On a disposable instance, put only the entries you need in `config/sugarcane-legacy.properties` and restart. In strict mode, removing a legacy plugin's rule blocks it at the next start. Without the strict setting, removing a rule restores automatic admission for eligible Bukkit plugins. A per-plugin `deny` blocks a legacy build. The server never edits plugin descriptors.

```properties
admission.default=strict
tps-hud=reviewed
no-enderman-grief=reviewed
WorldEditHotKey=reviewed
mace-glitch-fix=reviewed
TradableClaimBlocks=reviewed
GPDupeFix=reviewed
ImageMOTD=reviewed
VoidWorld=reviewed
```

| Exact build | What this covers | Boundary |
| --- | --- | --- |
| TPS HUD 2.0.0+26.2 | The repeating task reads completed global-region tick durations. The join handshake follows the player. The server registers both channels, copies each timing payload and schedules its delivery on the receiving player. | The value describes the global region. It is neither a world average nor the player's local MSPT. No generic packet proxy. |
| No Enderman Grief 1-v3.1.2 | The Paper bootstrapper discovers the bundled data pack. The empty `enderman_holdable` tag takes effect on a fresh world. | No timers or general approval for other pack shims. Existing worlds may have different pack precedence. |
| VoidWorld 1.0.0 | [Void terrain, biome and block persistence on 26.4.1](../compat/README.md#voidworld-terrain-on-2641). | Exact Paper build only. No bootstrapper, loader or legacy scheduler bridge. |
| WorldEditHotKey 1.0.0 | Synchronous player event and command dispatch. | The test substitutes a command receiver for WorldEdit. It verifies swap cancellation and dispatch, not world editing. |
| mace-glitch-fix 1.3.1 | Checks the victim and player attacker before a melee callback. A delayed placement correction follows its player. | Tested with developer mode off. No approval for other combat plugins or general event replay. |
| ImageMOTD 1.1.0 | Server list ping on the network thread with a precomputed banner or text fallback. | No timers or world access. Banner generation, concurrent admin reloads and protocol translators are outside this test. |
| GPDupeFix 1.0.0 | One synchronous player interaction on the player owner. No timers. | [Tested with GriefPrevention 16.18.8](../compat/README.md#end-portal-claim-protection). GP3D 19.3.2 already checks the opening. Omit this addon with GP3D. |
| TradableClaimBlocks 1.0 | Synchronous player command and interaction on the player owner. | Tested with GriefPrevention3D 19.3.2. The claim plugin is a required operational dependency. No timers, cross-player transactions or promise of economic atomicity. |

The [SF lab](../sf/README.md) checks the three additional builds.

### VoidWorld on a fresh test world

The `VoidWorld=reviewed` rule verifies the generator archive, including its descriptor. Automatic Bukkit admission does not include this Paper plugin. For a new overworld named `world`, merge the following into `config/paper-global.yml` before the first start. Use `level-type=minecraft:normal` in `server.properties`.

```yaml
world-generators:
  world:
    generator: VoidWorld
```

Confirm the log shows `Admitted VoidWorld v1.0.0 using experimental GENERATOR_ONLY compatibility`. A missing or rejected generator can leave normal terrain in newly generated chunks. The patch does not erase existing chunks.

### Reviewed Paper datapacks

The [bundled review list](../../canvas-server/src/main/resources/io/papermc/paper/sugarcane/compat/reviewed-packs.properties) pins 19 exact Jodek builds, including the existing No Enderman Grief review. They share an empty plugin and a bootstrapper that registers the embedded pack at datapack discovery. Each JAR was checked separately for code and content. These builds contain no command functions. Keep the original JAR and descriptor. An exact reviewed build is admitted automatically by fingerprint; setting its name to `reviewed` in the local compatibility file is still accepted, and is required only under `admission.default=strict`. The server still compares the fingerprint of all loaded entries. A local digest does not authorize a Paper bootstrapper.

An enabled datapack can change recipes, loot tables, height rules and other world data. Use a disposable world first. On 26.4, both clients kept glass drops after mining by hand and retained the Elytra recipe through restart. Other additions have discovery and persistence evidence only. Existing worlds can have a different pack order. Automatic function dispatch remains disabled. Packs with command functions require their own review of triggers and ownership.

[LegacyProfiles](../../canvas-server/src/main/java/io/papermc/paper/sugarcane/compat/LegacyProfiles.java) pins the contents of each reviewed build, including descriptors, classes and resources. A repack with different entry order or an edited resource needs review. Check the exact loader input with `python3 dev/legacy/fingerprint.py path/to/plugin.jar`. The fingerprint is independent of ZIP timestamps and compression. It is distinct from a whole-file checksum.

For a locally audited Bukkit plugin such as the fixture, use its exact descriptor name and `owner-timers:<fingerprint>`. This profile excludes custom loaders and declared libraries. Review external dependencies, class loading, shared mutable state, all callback captures and direct world accesses first. A fingerprint confirms which code was reviewed. It cannot establish thread safety. All plugins still run with server privileges and can call unsafe third-party code. There is no sandbox or automatic conversion of an arbitrary plugin.

## Optional routing of Bukkit handlers by world

One audited, native Bukkit plugin can supply per-world exclusions. The operator opts in with `bridge.world-router=<descriptor-name>:<fingerprint>` in the same properties file, using the fingerprint from `dev/legacy/fingerprint.py`. The provider must declare Folia support and have no external loader or descriptor libraries. A missing or changed pin leaves the provider without this capability. Pinning grants control over other plugins' event delivery, so it is an administrative decision. The caller and loader checks guard against accidental use in a shared process. They do not isolate hostile plugins.

The experimental [WorldRouting](../../canvas-server/src/main/java/io/papermc/paper/sugarcane/compat/WorldRouting.java) entry point accepts the actual enabled provider, a map of plugin names to nonempty lists of exact world names or single prefix or suffix wildcards, and three booleans for blacklist mode, asynchronous denial and unknown-world denial. Use `prepare` on the provider's configuration worker. Validate and save before invoking its returned `Runnable` once. An empty table clears the rules. A stale publication fails after a second publication or provider close. The provider must serialize its writes and handle failures.

* Feature patch 0009 captures a single immutable table at the beginning of the Bukkit event listener loop. Updates never unregister listeners. An event already in progress can finish under its original table. The same decision applies to native and admitted legacy listeners before any compatibility dispatch.
* Synchronous player, entity, hanging, vehicle and inventory events use the subject's world on its owner. A foreign entity lookup fails with a diagnostic. Block, world and weather events use their world reference. Async events use the async flag without inspecting their subjects. Other events use the unknown-world flag.
* Player commands passing through the Bukkit Brigadier node use the command's plugin identity or its defining plugin loader. An alias or namespaced label resolves to the same owner. Native Brigadier commands, direct executor calls, console commands, timers, services and arbitrary world mutations fall outside this scope.

This filter cannot suspend a plugin, revoke work already running or make hot reload safe. Closing the provider detaches the table. The default configuration has no provider. Only the private 26.4 rehearsal has tested the paired provider so far.

## Optional player teleport veto

With `bridge.player-teleport-veto=true` in the same properties file, a Bukkit API player `teleportAsync` request first passes the Canvas `EntityTeleportAsyncEvent` listeners. If they allow it, Sugarcane calls `PlayerTeleportEvent` once on the source owner. Either veto uses the native cancellation path and completes the API request with `false`. A Bukkit destination edit also fails closed because the new target would bypass the earlier native checks. Cancel and request a separate transfer for redirects. Canvas still performs normal validation before moving the player.

This opt-in changes listener behavior server-wide. Review **all** installed teleport listeners, including native plugins that already handle Canvas events. A listener can use the source player and destination coordinates. It cannot synchronously read destination blocks on a remote owner. No support for arbitrary event replay, portals, respawns or non-player teleports is implied. The flag defaults to off.

### Destination materials for a reviewed listener

This experimental option is off by default. Use it only after reviewing the listener and testing the exact build. It applies to a Folia-declaring Bukkit plugin with no external libraries in its descriptor. Strict admission, scheduler settings and anti-cheat settings stay in force. Obtain the ordered entry digest with `python3 dev/legacy/fingerprint.py plugin.jar`. Combine these settings in `config/sugarcane-legacy.properties`, replacing the example name and digest.

```properties
bridge.player-teleport-veto=true
```

When a matching listener is enabled, a player API transfer to a different region can asynchronously load or generate up to four destination chunks **before** Canvas or Bukkit listeners veto the transfer. The destination region must own the complete area. It copies 36 materials, one block in each horizontal direction, from one below the target through two above. Temporary chunk tickets last through sampling, including failure or timeout. No region waits for another. The source player scheduler rechecks the player, world and reader set before starting the normal Canvas path. Competing requests during preparation, a changed target block, an expired observation or a failed pinned listener can deny the transfer. Check the returned future.

Only direct `Block.getType()` calls from an admitted plugin's class loader inside that veto listener can read the copied materials. Other listeners including nested events, block data, inventory access, unrelated coordinates and writes still take the normal checked paths. The observation is historical and cannot guarantee a safe landing or detect a later block change. It expires after one second, and the load and copy have a ten-second timeout. No observation is cached across events. A mismatched digest leaves native admission unchanged and logs that the option was denied. Use `-Dsugarcane.traceTeleportMaterials=true` in an isolated test to count reads. These logs describe listener dispatch. Verify the final destination separately.

Run the [transfer tests](../compat/README.md#teleport-material-tests) before considering an opt-in. There is no bundled production pin.

## Execution model

- Native Bukkit plugins keep their normal Folia event and command dispatch. An exact, optional [async-only profile](../compat/README.md#scheduler-profile) enables asynchronous Bukkit tasks in a tracked plugin callback. It never infers an owner for synchronous timers. It confers no region access, no shared-state protection and no permission to submit from arbitrary background threads. The owner of any game state must still handle the work.

[Paper feature 0004](../../canvas-server/paper-patches/features/) hooks the two provider paths, lifecycle, listener and command entry points, Bukkit scheduler and two HUD operations. The server-side [bridge](../../canvas-server/src/main/java/io/papermc/paper/sugarcane/compat/) binds context for the duration of one plugin invocation. It never waits on another owner or replays an event later.

- A timer created in `onEnable` uses the global region. Only use it for global-safe work. A supported player or entity event and an entity-sent Bukkit plugin command use that entity's scheduler. Tasks created from a task inherit its target. Retirement drops the pending callback.
- A command that a bridged plugin adds straight to the command map, as shaded command frameworks do, follows its sender like one declared in `plugin.yml`. The class loader of the command object names the plugin. A `PluginIdentifiableCommand` claim is never used. Commands from native plugins keep their original dispatch. [This check](../compat/README.md#commands-added-straight-to-the-command-map) covers each kind of sender.
- A player or other entity sender uses its own scheduler. A block sender uses its chunk. Console, RCON and forwarded senders use the global tick, where the server already runs them. Any other sender has no known owner, so its command runs but cannot schedule synchronous work.
- Synchronous inventory open, close and interaction events (including clicks and drags) with a player actor follow that player. A delayed task must recheck the current view, item and permissions before editing them. The original container may have closed, moved or unloaded. This routing gives no ownership of a remote container or another viewer. Automated transfers such as `InventoryMoveItemEvent` have no implicit player owner.
- A block or chunk event uses its world and chunk address. Execution rechecks ownership and skips a chunk that is no longer loaded. Region timers do not add a chunk ticket. They can wait while a region sleeps.
- Runnable, consumer and BukkitRunnable synchronous timers use Folia ticks with a minimum one-tick delay. A Bukkit sync handle means execution on the identified owner. Two regions can execute the same plugin concurrently. There is no global ordering guarantee. Cancel by handle, ID or plugin. Disable closes the enable session, revokes queued callbacks and fences deferred HUD deliveries. Cancellation cannot interrupt plugin code already executing.
- The experimental `owner-and-async:<fingerprint>` profile adds Bukkit asynchronous immediate, delayed and repeating callbacks on Folia's async scheduler. Delays use 50 ms per requested tick. A callback needs a live invocation of that same plugin and the same classloader. The handle reports `isSync() == false`. A nested async timer is allowed. No world, region or entity ownership follows an async callback. Disable cancels queued tasks. Work already executing may finish and must handle cancellation. The older `owner-timers` and built-in reviews retain their original restrictions. See [the isolated tests](../compat/README.md).
- With `owner-and-async`, a one-shot background task remembers its origin: the player, entity, block or chunk whose event, command or task started it. Synchronous work it submits goes to that owner's scheduler, never to the global tick. Holding an origin gives no ownership, so the server still checks every access. The result is dropped if the player has left. Exact reviewed handoffs are matched first.
- Callbacks that a plugin passes to a `CompletableFuture` or `CompletionStage` keep the context they were registered from, whichever thread completes the future. The plugin's own executor and `getMainThreadExecutor` keep it too. Callbacks that belong to another plugin or a library never borrow it.
- A long-lived worker keeps the origin of whoever started it. If it was started for one player and later handles another player's request, its result goes to the first player's region. The server then refuses access to the second player. Start one task per request, or use that player's scheduler.
- A bridged plugin may dispatch a command for the console from a region, or for an entity from a region that does not own it. The command moves to the global tick or to that entity's region and runs about one tick later. The call returns whether the command exists. Dispatch from a background thread stays refused, and native plugins keep the original checks.
- The separate `owner-and-async-worker:<fingerprint>` profile also accepts an immediate, one-shot asynchronous Bukkit task from a detached plugin worker. The exact plugin instance must be enabled, the caller and callback must share its classloader, and the caller must be off the tick threads. For `BukkitRunnable.runTaskAsynchronously(plugin)` the check looks one frame past that exact API method. A foreign plugin invoking a borrowed runnable still fails. An active frame for a different plugin is always refused. Without a frame, synchronous operations, delays and repeating submissions stay blocked. The task enters the same cancellation and disable tracking as the other async tasks. No tick ownership is assigned. A plugin still controls synchronization of its own database, caches and shutdown.
- With `owner-and-async`, a listener handling an asynchronous Bukkit `AsyncPlayerChatEvent` may enqueue an immediate, non-repeating synchronous reply. It follows the chatting player on the next available entity tick. The chat listener itself remains asynchronous. Explicit delays, repeating timers, detached jobs and other asynchronous events cannot inherit that target. Plugins must still check ownership of anything else the reply accesses.
- Other synchronous submissions without an owner fail with a diagnostic that says why. That covers background work started from the global tick, asynchronous events, repeating background timers, arbitrary worker threads, callbacks loaded by another plugin and unknown senders. `callSyncMethod` also remains unavailable. Use entity and region schedulers for mutations. Direct cross-owner reads, synchronous cross-region teleport, arbitrary shared state, NMS access, inventory transactions, hot classloader reloads and server `/reload` have no compatibility guarantee. Native plugins keep their original checks.

## Loader and ownership limits

The loader fingerprint covers at most 32,768 unique non-directory entries
and 128 MiB of expanded data. The offline verifier uses the same bounds.
ServerCtrl 4.1.3 contains 17,388 files. Reject duplicate entries, unknown
lengths and size mismatches even for a reviewed name.

For an admitted owner-and-async plugin, Paper command registration can submit
global work during startup or on the global tick. This does not assign an
owner to detached worker callbacks. A synchronous inventory open still needs
the viewer's owning region.

The world bridge refuses to wait for a remote region during startup, on a
tick thread or while stopping. Off-thread requests for the supported chunk,
material, biome and height reads may wait for the region. Use native
asynchronous calls when possible. A queued global setter or legacy teleport
can return before the change takes effect. Do not use that return value to
settle transactions. The reviewed immediate EssentialsX teleport adapter
uses the actual transfer future.

## Repeat the disposable tests

Supply the three original jars and matching Minecraft input. Each output directory must be new. Use JDK 25, Python 3.11+ and a previously accepted EULA. The harness uses only synthetic, whitelisted clients on loopback.

```sh
for mode in positive strict drift; do
  python3 -B dev/legacy/check.py build/libs/sugarcane-26.4.1-canvas-dev.jar \
    "$MOJANG" "$EULA" "$HUD" "$PACK" "$HOTKEY" "$WORK/$mode" --case "$mode" || exit 1
done
```

The positive test observes both client channels after a transfer of over 4,000 blocks, drops an early connection, exercises a fixed block and chunk, and checks cancellation, configuration reload, disable and diagnostics. The two controls must reject all four legacy plugins with the vanilla tag intact. One sets only `admission.default=strict` and names no plugin. The other alters a resource in each copy after fingerprinting. See `result.json` and `console.log` per trial. Never install the lab fixtures in production.

## Respawn destinations

Patch 0019 adds the experimental [PlayerRespawnRequestEvent](../../canvas-api/src/main/java/io/papermc/paper/sugarcane/event/PlayerRespawnRequestEvent.java) for plugins ported to this fork. Standard Bukkit `PlayerRespawnEvent` listeners still need a port. There is no safe point to invoke arbitrary Bukkit handlers between Canvas removing the player and the new region taking ownership.

1. Read player state during the request on its original owner. A listener may propose fixed coordinates, eligible vanilla spawn kinds and destination worlds to defer to. All inputs are copied. The event closes after dispatch. Avoid teleporting, respawning recursively, accessing foreign chunks or retaining the player for remote work.
2. For a death, `proposeIf` can attach a check already running on the destination owner. Return immediately. Never join or block. Only a true result from an enabled plugin is eligible when the request is finalized. Submit a fallback first. Failed checks and checks still pending after 60 owner ticks are skipped. A duplicate client request during the wait does not start a second respawn. A disconnected or replaced session cannot transfer its pending decision to the next player.
3. The server freezes the proposals on the source owner. After vanilla determines whether a bed or anchor is valid, it applies matching proposals in registration order. Each exclusion refers to the destination selected so far. A missing or unloading world is skipped. Fixed coordinates have finite-value and world-height checks. Their safety, permissions and continued suitability are the proposing plugin's responsibility.
4. Canvas `PlayerRespawnAsyncEvent` still has the final say. Treat the player as unavailable here. Use `PlayerPostRespawnAsyncEvent` for owner-local actions at the selected destination. Bed, anchor and missing-block flags describe vanilla's determination before overrides. A redirect away from the anchor landing position leaves its charge alone.

A true safety check describes the observed blocks at check time. A later block change, native redirect or moderation update can still alter the outcome. Recheck authoritative state after placement and keep movement restrictions active during any correction. Pending validation does not support End credits. Test each adapter with real player transfers before use.
