# Compatibility checks on isolated copies

> This branch targets Minecraft 26.4.1 and protocol 779. Use the matching Mojang JAR and extracted 26.4.1 libraries. Existing 26.4 results below describe earlier tests. See the [26.4.1 checks](../../docs/release-lines.md) for results on this branch.

`boot.py` runs two boots of a fresh world. It keeps the same world for the second boot and verifies the plugin files before each start. It uses Linux Bubblewrap with a separate network namespace, a minimal filesystem, a clean environment and disposable server data. Do not mount a running server or copy credentials into the lab. Use Python 3.11+, PyYAML, OpenJDK 25 and an already accepted EULA. The local Java paths in `BOX` match the Arch Linux lab. Adjust the runtime paths for other distributions. The four region workers are checked for each Canvas run.

## DecentHolograms 2.10.1 text and clicks on 26.4.1

The stock plugin disables itself on 26.4.1. For the reviewed build only, put this
line in `config/sugarcane-legacy.properties` on a test copy. Automatic admission
does not activate the adapter.

```properties
DecentHolograms=owner-and-async:a764e6a72428674311afa1712c2a6668ebe11917713948850d804bc7b6687593
```

[DecentViewers](../../canvas-server/src/main/java/io/papermc/paper/sugarcane/compat/DecentViewers.java)
adds 26.4.1 to the plugin's own v26_2 lookup in memory. The server still reports
its real version. The plugin's asynchronous visibility and animation scans hand
per-viewer callbacks to the player's scheduler. A retired player or disabled
session drops queued work. Join and quit cleanup run in the event itself so a
late quit cannot clear a new connection's page. Synchronous range queries and
direct line updates with remote viewers are refused.

[DecentClicks](../../canvas-server/src/main/java/io/papermc/paper/sugarcane/compat/DecentClicks.java)
uses Paper's unknown-entity event on the viewer's region in place of the Netty
interceptor. Main-hand interactions pass through the plugin's own ID, visibility,
range and cooldown checks. The plugin click event now reports the actual thread
context. Its horizontal range check does not enforce a vertical reach limit.
Keep privileged commands and rewards out of these actions.

```sh
python3 -B dev/compat/check_holograms.py "$CANVAS" "$MOJANG" "$EULA" "$TEMP/holograms" "$DECENT_HOLOGRAMS"
```

On each boot, two non-operators see personalized text 8,192 blocks apart,
leave range, exchange locations and click the separate invisible hitboxes.
One reconnects with the same UUID while the other stays online. The check
requires both left and right messages, no replies to remote or stale IDs, and
removal of the text and hitbox. It verifies the original plugin SHA-256 and
requires four region workers. Run `python3 -B -m unittest test_holograms`
from this directory for the verifier's negative controls.

This covers static text and message clicks. The bundled NBT-API warned it could
not load. Custom item data, the display module, simultaneous page changes,
command and teleport actions, placeholders from other plugins, shift clicks,
editor workflows and behavior under high load remain unverified.

The adapter targets [d0by's GPLv3 plugin](https://github.com/DecentSoftware-eu/DecentHolograms/tree/2.10.1).
Upstream commits [8f00c78d](https://github.com/DecentSoftware-eu/DecentHolograms/commit/8f00c78d6fd34d9325ed4807d7f4342acf013bb2)
and [627ff7d6](https://github.com/DecentSoftware-eu/DecentHolograms/commit/627ff7d60b48f6c9833bc005f7cdcd9378b2b37b)
reuse that version adapter for 26.3 and 26.4. Sugarcane supplies the 26.4.1
mapping and owner routing. No plugin source or JAR is bundled.

## Inventory ownership

Paper feature 0010 checks the viewer's tick owner on entry to both synchronous `openInventory` overloads. On 26.4, an off-owner call from DonutOrders 1.0.3 reached `initMenu` after the client had received a window, two other plugins had received an off-owner inventory event and the server had assigned the new container. The earlier check leaves the previous view in place. The [DonutOrders adapter](#donutorders-103-on-264) now schedules two specific menu callbacks on the viewer. The server cannot promise the synchronous return value of a deferred open.

[The isolated probe](check_menus.py) opens a nine-slot chest on the owner and attempts both overloads from the global thread and a region 8,192 blocks away. It checks the original view, open and close event counts, and the two real windows received by the viewer. The second window uses the next container ID. The remote client must receive none. The four specific thread refusals per boot are deliberate. Any additional ownership diagnostic fails the test. Never install the [probe](MenuProbe.java) on a live server.

```sh
python3 -B dev/compat/check_menus.py "$CANVAS" "$MOJANG" "$EULA" "$LIBRARIES" "$TEMP/menus"
```

## Scheduler profile

The [chat test](ChatProbe.java) opens two protocol 779 clients 8,192 blocks apart in a disposable world. It checks the owner of each immediate reply on first boot and restart. It also requires refusal of delayed and repeating replies, attempts to inherit a sender through a detached async job and the same forwarding attempts under the other profiles. The test runs as part of `check_async.py`.

Paper feature 0007 adds an optional bridge for a Bukkit plugin that already declares `folia-supported: true` but still calls asynchronous Bukkit timers. Set `PluginName=async-only:<fingerprint>` in `config/sugarcane-legacy.properties` on a disposable copy. Use the exact plugin name and the output of `dev/legacy/fingerprint.py`. This is a separate opt-in from the profiles for unmarked plugins. External library lists and custom loaders are excluded. A stale pin leaves normal native admission intact and grants no bridge.

The [probe](check_async.py) checks a native plugin with and without an exact pin. It verifies startup, nested asynchronous scheduling, refusal of synchronous scheduling, cleanup on disable and restart. A third boot deliberately supplies a mismatched native pin and an exact async-only pin for an unmarked plugin. The first remains native and the second must fail admission.

Paper feature 0006 extends Sugarcane's existing Bukkit scheduler hook. The [execution model](../legacy/README.md#execution-model) explains the boundaries. Unconfigured legacy Bukkit jars are auto-admitted under bridged `owner-and-async` routing with a warning that prints the jar fingerprint. Pin `Name=owner-and-async:<fingerprint>` to review an exact build, use `Name=deny` to block one, or set `admission.default=strict` for opt-in-only admission (this harness does that for its strict columns). Paper plugins, custom loaders and external library lists are never auto-admitted. The opt-in test rules pin the ordered, uncompressed loader contents. The JSON evidence also records the whole-file SHA-256 for artifact comparisons. Never use a passing boot as an automatic admission rule.

```sh
python3 -B dev/compat/check_async.py "$CANVAS" "$MOJANG" "$EULA" "$LIBRARIES" "$TEMP/async"
```

Use the extracted server library tree for `LIBRARIES`. The test covers nested and repeated async callbacks, cancellation by ID and consumer, cleanup on disable, refusal of cross-plugin callbacks, refusal of implicit sync work from an async task, `callSyncMethod` and the existing synchronous profile. A separate native observer disables both the legacy and pinned native probes. Each queues a delayed callback in its own disable event, so slow startup cannot let the timer expire before the test begins. The observer checks for leftover tasks after the deadline. The test fails on a missing marker, even if Java exited cleanly.

### Commands added straight to the command map

Shaded command frameworks register their own `Command` subclass and never touch `plugin.yml`. [This check](check_direct.py) gives four small plugins such commands. Two players 8,192 blocks apart run them, along with the console, RCON and a forwarded sender.

```sh
python3 -B dev/compat/check_direct.py "$CANVAS" "$MOJANG" "$EULA" "$LIBRARIES" "$TEMP/direct"
```

- Immediate and delayed work stays with the player who ran the command, including after a teleport into another region. Console, RCON and forwarded commands stay on the global tick.
- A command dispatched inside another plugin's command gets its own context. The outer command gets its context back afterwards. Neither plugin can schedule the other's callback.
- When a player disconnects, their delayed and repeating tasks are cancelled. Rejoining does not revive them.
- Command work does not reach other players. Changing a player in another region fails with the server's thread check, which logs one expected error. The probe then succeeds through that player's own scheduler.
- Canvas never runs command blocks, even with `enable-command-block=true`. The check confirms that, then hands the same block sender to the dispatcher on the block's region. Its work stays on that chunk.
- Native plugins keep the original refusal.

### Background results and commands sent from other regions

Many plugins load data in the background and publish it with `runTask`. That worker belongs to no region, so the publishing step used to be refused. Sugarcane now remembers which player, entity, block or chunk started a one-shot background task and sends the result back to that owner. Callbacks on a `CompletableFuture` keep the owner they were registered from. A command that a plugin dispatches for the console or for another player moves to the thread that owns that sender. The [execution model](../legacy/README.md#execution-model) lists the exact rules.

```sh
python3 -B dev/compat/check_routing.py "$CANVAS" "$MOJANG" "$EULA" "$LIBRARIES" "$TEMP/routing"
```

[RoutingProbe](RoutingProbe.java) runs with two players 8,192 blocks apart, on two boots.

- Results from tasks, nested tasks, futures, the plugin's own executor and `getMainThreadExecutor` come back to the player who asked. A future shared by both players keeps them apart.
- A result follows a player who teleports to another region. It is dropped when the player leaves.
- Work started at startup or from the console stays refused, along with repeating background timers, plain threads and `callSyncMethod`. The message says which of these it was.
- Commands for the console run on the global tick, and commands for another player run in that player's region. A dispatch from a background thread stays refused.
- Native plugins see no change.

### ResourcePackManager

ResourcePackManager 2.4.6 prepares its pack on async tasks and publishes each result with `runTask`. The [reviewed handoff](../../canvas-server/src/main/java/io/papermc/paper/sugarcane/compat/PackManagerHandoffs.java) sends those callbacks to the global tick for fingerprint `37c1ae7cb2a3f518cacee9c865e956745a640b4df47535772c8c9071539cd3f4` only. It covers the plugin's own startup, its progress bar, pack broadcasts, export notices and the `/logify` result. Its updater and plugin hot swap stay refused.

The changelog notice also stays refused because it writes a plain map and a YAML tree that player regions also write. The plugin prints the refusal once per start or reload and carries on. For that one callback in this exact build, the text says the notice is off and packs are unaffected. The warning is not hidden, and any other refusal keeps its usual diagnostic. Other versions, including 2.4.15 and 2.4.16, need their own review.

```sh
python3 -B dev/compat/check_rspm.py "$CANVAS" "$MOJANG" "$EULA" "$TEMP/rspm" ResourcePackManager.jar
```

Two clients 8,192 blocks apart download the pack from the plugin's own HTTP server and compare its SHA-1. The check covers joins, reloads from the console and from a player, a failed download, a rejoin and a restart. A reload sends the pack twice, as stock 2.4.6 does on Paper. The boot runner prints `failed-or-disabled` here because a reload logs the plugin's own shutdown banner. Use the final `PASS` line. Remote hosting, Geyser and integrations with other plugins remain unverified.

### Asynchronous submissions from a plugin worker

The 26.4.1 probe checks that worker submissions fail during `onLoad`, that `cancelTasks(plugin)` clears an enabled plugin’s queued work, and that a separate plugin thread can then submit a one-shot async task. The opt-in worker profile must run it on Folia's async scheduler. The older profile must refuse the same request. The worker exercises both a direct scheduler call and `BukkitRunnable.runTaskAsynchronously`. The observer tries to reuse both kinds of callback from the other plugin. It must be refused even though the callback classloader matches. Delayed, repeating and synchronous worker requests fail. Disabling the plugin must remove its queued tasks. See [the profile rules](../legacy/README.md#execution-model).

### Datapack discovery

Use one line per exact [reviewed pack](../legacy/README.md#reviewed-paper-datapacks) in a separate test file. For example, to check two previously reviewed jars on 26.4, run the following from the fork root with private paths and an unused work directory.

```sh
printf '%s\n' craft-elytras=reviewed mine-glass-without-silk-touch=reviewed > "$TEMP/packs.properties"
python3 -B dev/compat/boot.py "$CANVAS" "$MOJANG" "$EULA" "$TEMP/packs-strict" \
  --region "$ELYTRA" "$GLASS"
python3 -B dev/compat/boot.py "$CANVAS" "$MOJANG" "$EULA" "$TEMP/packs-review" \
  --region --profiles "$TEMP/packs.properties" "$ELYTRA" "$GLASS"
```

Compare the two starts and the enabled pack IDs in the stopped world's `level.dat`. Check for parser errors independently of plugin startup. The separate player exercise grants and removes `craft_elytra:elytra` across a restart and compares bare-hand glass drops with both strict mode and the Paper control. Tests use fresh worlds. The helper does not install anything on a live server.

## Stock GriefPrevention and EssentialsX

Supply [GriefPrevention 16.18.8](https://github.com/GriefPrevention/GriefPrevention/releases/tag/16.18.8) and [EssentialsX 2.22.0](https://github.com/EssentialsX/Essentials/releases/tag/2.22.0). `upstream-core.properties` is for these two lab inputs only. Use ordinary Paper-based Sugarcane and the 26.4 Canvas build with the same 26.4 Mojang input. New output directories are required.

```sh
python3 -B dev/compat/boot.py "$CANVAS" "$MOJANG" "$EULA" "$TEMP/strict" "$GP" "$ESS" --region
python3 -B dev/compat/boot.py "$PAPER" "$MOJANG" "$EULA" "$TEMP/control" "$GP" "$ESS" --players
python3 -B dev/compat/boot.py "$CANVAS" "$MOJANG" "$EULA" "$TEMP/profile" "$GP" "$ESS" \
  --region --profiles dev/compat/upstream-core.properties --players
python3 -B dev/compat/check_stock.py "$TEMP/control" "$TEMP/profile"
```

The last check returns 0 with complete parity on both starts. Two protocol 779 clients verify a 121-block claim, a successful break outside it, a denied break and restored block inside it, a saved balance of 37 and arrival after `/home` across 8,192 blocks. Feature patch 0011 limits synchronous remote chunk, material, biome and height reads to off-thread callers. Time and weather changes can be queued to the global owner. Feature 0012 handles the reviewed EssentialsX teleport paths. The scenario also verifies `/tpr` arrival and `/day`. Ownerless synchronous timers scheduled from async callbacks (such as the Essentials backup timer during connection configuration) run on the global tick. Both servers logged the EssentialsX unsupported-version diagnostic.

Run the four Essentials add-ons separately from the core comparison. AntiBuild blocks the unprivileged visitor even outside the claim on both servers. EssentialsSpawn requested work against another plugin's session during join on Canvas. No reload, combat or arbitrary integrations are certified.

## End portal claim protection

Sugarcane 26.4 accepts the reviewed GPDupeFix 1.0.0 build only when explicitly enabled. Its Bukkit descriptor has no Folia declaration. With the upstream GriefPrevention 16.18.8 pair, use the two entries below in `config/sugarcane-legacy.properties`. The existing GP profile remains experimental. Skip both entries and the addon when using the native GP3D 19.3.2 build tested here.

```properties
GriefPrevention=owner-and-async:60ed1a49a6afeae4531f56d7462f2417f62fda624a260ea0f6c4a2b5664b6df8
GPDupeFix=reviewed
```

The addon registered a synchronous interaction listener. It scans nearby frames and calls GP's build check on the player owner. `EVENT_ONLY` grants no timers. The server rejected both an unlisted addon and a private copy with an extra resource on first start and restart. The descriptor stayed unchanged.

[The two-client test](check_portals.py) creates a real claim with the appropriate command for each GP provider. A non-operator guest uses a real Eye of Ender. The [fixture](PortalProbe.java) prepares a ring and inspects the world four ticks after the interaction. Each of these outcomes held on the Paper-based control and the four-worker fork with the unchanged GP and addon pair. The private GP3D build also matched without the addon. Each server ran the same checks after a cold restart.

| Guest action | Eyes remaining from two | Portal blocks | Protected test block |
| --- | ---: | ---: | --- |
| Attempt final eye without build trust | 2 | 0 | Preserved |
| Add an eye to an incomplete ring | 1 | 0 | Preserved |
| Complete a wilderness ring | 1 | 9 | Replaced |
| Complete the ring with build trust | 1 | 9 | Replaced |
| Attempt again after revocation | 2 | 0 | Preserved |

The scope is one loaded ring orientation per setup and these exact artifacts. Unloaded borders, unusual claim shapes, concurrent edits and other GP versions remain unverified. Profile selection leaves Folia's ownership checks intact.

```sh
python3 -B dev/compat/check_portals.py "$PAPER" "$MOJANG" "$EULA" "$LIBRARIES" "$TEMP/paper" "$GP" --addon "$ADDON"
python3 -B dev/compat/check_portals.py "$CANVAS" "$MOJANG" "$EULA" "$LIBRARIES" "$TEMP/fork" "$GP" --region --addon "$ADDON"
python3 -B dev/compat/check_portals.py "$CANVAS" "$MOJANG" "$EULA" "$LIBRARIES" "$TEMP/native" "$GP3D" --region
```

## AdvancedBan 2.3.0

**Passes the scoped ban check with four region workers, with a pinned profile and with automatic admission.** The console and a player in another region each ban an online player. Both bans disconnect the target at once. The target is refused on retry and after restart, then allowed back after unban. The other player stays connected.

AdvancedBan runs each command on an async task and hands the result to `runTask`. The [reviewed handoff](../../canvas-server/src/main/java/io/papermc/paper/sugarcane/compat/BanHandoffs.java) sends those callbacks to the global tick for fingerprint `3843ceb7da94f5805f86d4e0d9eb68d32cf850e4586be41b48acdaec6c0ac7aa` only. It covers the kick, the console commands set under `WarnActions`, and the plugin's own punishment events. Without it, a console ban is saved but the player stays online. Builds from `883b84110f` up to this change had that bug. Another plugin that listens to those events runs on the global tick and must schedule its own player or world changes. Other versions need their own review.

**Original failure.** The unmodified release bundle fails strict admission. Both the offline 26.4 Paper control and the fork with a per-build profile enabled the plugin on a fresh world and after restart. Running a real moderation command exposed a failure those lifecycle checks missed.

The console banned one of two unprivileged, whitelisted test guests using the plugin's namespaced command. Paper disconnected the target with the test reason. On the fork the player stayed connected for the entire eight-second observation window and had to disconnect voluntarily. Both servers refused the retry before and after restart and allowed a new session following unban. The other guest stayed online throughout each boot.

On the fork, creation and revocation both tried to use `BukkitMethods.runSync` from an asynchronous callback with no known owner. Revocation reached `callRevokePunishmentEvent` even though login enforcement had already changed. A database write or a successful next login cannot establish that all moderation events ran. Keep the scheduler refusal and test the target's actual connection before approving any adapter. This trial does not exercise authenticated logins, proxy bans, third-party listeners or an external database.

Use an accepted EULA, a fresh output directory per run and a temporary profile file outside the server. Both runs must pass. A failed check exits nonzero after saving the sessions in `result.json`.

```sh
echo 'AdvancedBan=owner-and-async:3843ceb7da94f5805f86d4e0d9eb68d32cf850e4586be41b48acdaec6c0ac7aa' > "$TEMP/ban.properties"
python3 -B dev/compat/check_ban.py "$PAPER" "$MOJANG" "$EULA" "$TEMP/ban-paper" "$ADVANCEDBAN"
python3 -B dev/compat/check_ban.py "$CANVAS" "$MOJANG" "$EULA" "$TEMP/ban-fork" "$ADVANCEDBAN" --region --profiles "$TEMP/ban.properties"
```

## DeluxeMenus 1.14.1 on 26.4

The [two-player menu test](check_deluxe.py) uses DeluxeMenus 1.14.1-Release and PlaceholderAPI 2.12.3. Automatic admission alone does not install the menu adapter. For this build the runner writes the following profile to the isolated server's `config/sugarcane-legacy.properties`.

```properties
admission.default=strict
DeluxeMenus=owner-and-async:3533de2484f77ba23db05f4ff3a53b227cc916ec8f2be36dc0045a3266d067b9
```

Before the change, the global inventory guard rejected both opens. The adapter moves item construction, refreshes and repeating placeholder updates to the viewing player's scheduler. Nested Bukkit tasks inherit that owner. A menu must start on the viewer's owner and cannot use a different player as placeholder context. The viewer set supports concurrent traversal and the last-menu table allows null values under synchronization. Reloading the plugin while players are using menus remains untested.

The adapter maps this build's item tag provider to the 26.4 custom data component and reapplies DeluxeMenus' configured marker on explicit refresh. The [probe](DeluxeProbe.java) records the actual stacks at open and click, including the plugin's persistent item marker, typed string, byte, short and integer fields and a changing viewer placeholder. Both stock Paper and the original fork lacked the reflective NMS hook. The Paper control also dropped the marker after refresh. No item escape was observed. The checker records those control differences and requires the tags and marker on the fork.

Two non-operators 8,192 blocks apart attempt a denied command, open personalized menus, refresh different pages, navigate, close, reopen and disconnect with updates active. Both clients repeat the sequence after restart. The checker requires cancelled clicks, empty cursors and no menu materials in their inventories at quit. PlaceholderAPI cannot download its hash list in isolation. The test retains that error and only uses an internal test expansion. External expansions, economy side effects, arbitrary console commands, linked inventories and paid purchases are outside this sample. Expensive placeholder logic now costs viewer tick time.

```sh
python3 -B dev/compat/check_deluxe.py "$CANVAS" "$MOJANG" "$EULA" "$LIBRARIES" "$TEMP/dm" "$DELUXEMENUS" "$PLACEHOLDERAPI"
python3 -B dev/compat/check_deluxe.py "$PAPER" "$MOJANG" "$EULA" "$LIBRARIES" "$TEMP/dm-paper" "$DELUXEMENUS" "$PLACEHOLDERAPI" --paper
```

## BetonQuest 3.4 on 26.4

[The quest regression](check_quest.py) uses 3.4.0-DEV-59 with the existing scheduler profile. No plugin-specific server adapter is needed for this scenario. Both players receive the same command objective. One player finishes it and retries before shutdown. The other completes it after restart while the first tries again. The test checks a single completion message, two emeralds counted by Minecraft, seven points and a completion tag per player. It reads SQLite after each shutdown and requires the unfinished objective to persist for only its owner. Both players also open their backpacks. The isolated runs cannot fetch updates. This does not cover NPCs, combat objectives, external databases or token integrations.

```properties
BetonQuest=owner-and-async:002adca8404e2dc27dba1b0368c8315f61543319cfbebfff68b506b956ebdb59
```

```sh
python3 -B dev/compat/check_quest.py "$CANVAS" "$MOJANG" "$EULA" "$TEMP/quest" "$BETONQUEST"
python3 -B dev/compat/check_quest.py "$PAPER" "$MOJANG" "$EULA" "$TEMP/quest-paper" "$BETONQUEST" --paper
```

## WorldEdit and FastAsyncWorldEdit on 26.4 and 26.4.1

### Startup with a failed editor on 26.4.1

FAWE 2.16.3+44adc13 selected its 1.21.11 adapter, failed on the missing
`Registries.CONFIGURED_FEATURE` field and left a command factory behind.
Building help triggered a second exception and aborted server startup.
Sugarcane now excludes commands owned by disabled plugins from automatic
topics, aliases and plugin indexes. The Brigadier wrapper also checks for a
disabled owner before permission checks, execution and completion. This keeps a
closed editor loader from aborting the client command tree on login or a change
of operator status. Enabled plugin factories still run normally.

Multiverse-Portals 5.3.0 also tried to link WorldEdit classes after the provider
had disabled. That failure left a closed loader in Multiverse-Core's destination
registry. For the reviewed Portals fingerprint under owner-and-async routing,
the listener constructor now checks `PluginManager.isPluginEnabled("WorldEdit")`.
Other plugin lookups and subsequent lifecycle events are unchanged.
This lets Portals start without the optional editor. The original 2.16.3 editor
remains disabled. No registry entries or Minecraft versions are fabricated.

### Experimental edit coverage

[The two-player test](check_edits.py) runs unmodified editors separately with four Sugarcane workers or on Paper. Both WorldEdit 7.4.6-beta-02+2c90a77a1 and 7.4.7-beta-01+113916974 declare Folia support. They use no legacy adapter. The older build warns about the Minecraft version on both servers.

**FAWE is experimental and disabled by default.** Automatic admission alone still leaves the missing MinecraftServer.currentTick field. Only the 2.16.4-SNAPSHOT+947c8c5 archive with SHA-256 `7a15d6e1890ad4d28e76cd1dcdd4879ee8b042f31baea334a2e46b740d84f169` was tested. Use a disposable server. The runner installs these settings in config/sugarcane-legacy.properties for the bridged trial.

```properties
admission.default=strict
FastAsyncWorldEdit=owner-and-async-worker:f080c2426a4f45b25a6907483958c4fb90c00e8cc9a17e5d853be06d08c69bae
bridge.fawe=true
```

Use the same FAWE configuration on both sides with `--serial-history`. The bridge requires preloading off. The runner sets the queue worker count independently of the server's region workers.

```yaml
queue:
  preload-chunk-count: 0
  parallel-threads: 1
history:
  send-before-history: false
```

The in-memory adapter uses FAWE's timer, runs its queue pump on the global scheduler, snapshots sections and resolves lazy block entity tags on the owner. It routes queued writes, ticket additions, lighting and chunk refreshes by chunk. A snapshot request releases the section lock before asking the owner. A worker can wait for the snapshot. A tick thread must already own the chunk. Writes recheck the loaded chunk identity before starting. A request that expires before starting cannot run later. No missing server tick field is recreated.

The test gives two synthetic operators selections 8,192 blocks apart. Each selection crosses one local chunk boundary. Both use `//pos1`, `//pos2`, `//set`, `//count`, `//replace` and `//undo`. [EditProbe](EditProbe.java) checks four target cells, four untouched neighbors and two block light values. It samples again after a delay and before any edits on restart. The second boot repeats the count, replacement and undo. With `--barrels`, each selection has a neighboring barrel with seven emeralds that must survive every observation, including restart.

```sh
python3 -B dev/compat/check_edits.py "$CANVAS" "$MOJANG" "$EULA" "$LIBRARIES" "$TEMP/we" "$WORLDEDIT"
python3 -B dev/compat/check_edits.py "$PAPER" "$MOJANG" "$EULA" "$LIBRARIES" "$TEMP/we-paper" "$WORLDEDIT" --paper
python3 -B dev/compat/check_edits.py "$CANVAS" "$MOJANG" "$EULA" "$LIBRARIES" "$TEMP/fawe" "$FAWE" --fawe-bridge --serial-history --barrels
python3 -B dev/compat/check_edits.py "$PAPER" "$MOJANG" "$EULA" "$LIBRARIES" "$TEMP/fawe-paper" "$FAWE" --paper --serial-history --barrels
```

Use Java 25, matching cached libraries including the Bukkit API, an accepted EULA and new output paths. The runner uses an isolated network namespace. For a negative control omit `--fawe-bridge` on Sugarcane. To try the parallel history defaults, replace `--serial-history` with `--no-preload`. On Paper one such attempt reported undo while two of four cells stayed glowstone through restart. The cause remains uncertain.

The 26.4.1 run used FAWE 2.16.4-SNAPSHOT+947c8c5 with the v26_4 adapter,
serial history and adjacent barrels. Do not use tree, structure or feature
generation with this build. Those paths still reference removed registry fields.

This covers small, disjoint edits to loaded blocks. It does not establish atomicity across chunks, a single operation across distant regions, protection hooks, concurrent edits to the same cells, block entity edits, entity or biome changes, large pastes, unload races, shutdown mid-edit or crash recovery. A rejected chunk can leave a partial edit. Keep the bridge out of production.

## DonutOrders 1.0.3 on 26.4

[The menu test](check_orders.py) uses the original DonutOrders 1.0.3, Vault 1.7.3-b131 and EssentialsX 2.22.0 archives. On both servers EssentialsX logs an unsupported server version. The test preserves this error and requires the Vault economy hook and SQLite initialization. It does not certify the economy provider.

The reviewed adapter wraps the two list callbacks that render the public and personal boards. The query stays with DonutOrders. Its result follows the original viewer through the entity scheduler. Filter settings use a concurrent per-UUID table. The patch leaves the synchronous inventory API and its owner checks intact. It does not redirect the transaction, collection or delivery callbacks.

The fixture pins the three normalized fingerprints in the disposable copy.

```properties
admission.default=strict
DonutOrders=owner-and-async:39a3c9f7c4dad17d24052bd5ff9cb38b6bfba696b23b030bb635e1dd82872a42
Vault=owner-and-async:8fd07124d2aa312ef69b82af673ccd0a1ac6d72fbf86aaa5dcb4a2384aafc9f7
Essentials=owner-and-async:b5ae41f3172db314213bc5ebfece3d1a93aeb9cc8a4693175d76c2cd4f3caefe
```

```sh
python3 -B dev/compat/check_orders.py "$CANVAS" "$MOJANG" "$EULA" "$TEMP/boards" "$ORDERS" "$VAULT" "$ESSENTIALS"
python3 -B dev/compat/check_orders.py --paper "$PAPER" "$MOJANG" "$EULA" "$TEMP/boards-paper" "$ORDERS" "$VAULT" "$ESSENTIALS"
```

Two non-operators start 8,192 blocks apart and use `/orders` at the same time. One changes sorting twice and the other changes the item filter twice. Both visit personal orders, return to the board, close it and run `/orders yours`. The test verifies the selected labels in each player's packets, repeats after restart and checks for an intact empty database. No purchase, payout, delivery, cancellation or refund was exercised. Menus containing existing orders and custom layouts remain untested.

## InventoryRollbackPlus on 26.4 and 26.4.1

On 26.4.1 the reviewed JAR's `MCVersion.fromMcVersion` tried to resolve a missing
enum constant. Its parser alone now maps the exact input `26.4.1` to `26.4`
and selects the existing `v26_R6` adapter. Other releases, pre-releases and
server version queries are untouched.

The adapter matches InventoryRollbackPlus 1.8.6 by normalized fingerprint under an owner-and-async profile. It transforms the reviewed classes during loading. The archived JAR and its descriptor stay unchanged. The isolated fixture uses the following entries in `config/sugarcane-legacy.properties`.

```properties
admission.default=strict
InventoryRollbackPlus=owner-and-async:58dbab0962c48730241fe7bd2d235a296cc41fa0fdb99f0249cb1fe1d0f7bc85
```

* The plugin checks command permissions and arguments. Forced snapshots follow the target player. The all-player command schedules each snapshot individually and uses per-player feedback. The backup message still means that the plugin requested a save. Only a subsequent read confirms persistence.
* Backup reads stay on a worker. The menu follows the staff player. The main preview renders in one owner tick and delayed slot updates skip closed menus. Item decoding in the continuation can cost owner time on large inventories.
* Main and Ender Chest restores run on the original online target's scheduler. Ender Chest feedback and sound follow the write. The adapter only resolves the plugin's selected synchronous calls while on the required owner. Arbitrary worker calls to `callSyncMethod` remain unsupported.

[The two-client test](check_rollback.py) starts the players 8,192 blocks apart. Staff force a backup of the second player. The fixture empties the inventory, checks counts, shuts down, restarts and clicks through the stock menus. It checks both clients' feedback and saved slots, including the previous empty save. The main case expects seven diamonds in slot zero and an equipped iron helmet. The Ender Chest case places a chest and deposits seven diamonds, takes the backup, withdraws and clears them, then verifies that the restore only affects the chest. Disconnect cases remove the target after preview and before the last click. They require an offline refusal, zero restored items and no success message.

```sh
python3 -B dev/compat/check_rollback.py "$CANVAS" "$MOJANG" "$EULA" "$TEMP/irp-main" "$IRP"
python3 -B dev/compat/check_rollback.py --disconnect "$CANVAS" "$MOJANG" "$EULA" "$TEMP/irp-left" "$IRP"
python3 -B dev/compat/check_rollback.py --ender "$CANVAS" "$MOJANG" "$EULA" "$TEMP/irp-ender" "$IRP"
python3 -B dev/compat/check_rollback.py --ender --disconnect "$CANVAS" "$MOJANG" "$EULA" "$TEMP/irp-ender-left" "$IRP"
```

For each control, add `--paper`, use the Paper 26.4 server archive and provide a fresh output directory. The tests use default YAML storage. They do not establish behavior for MySQL, disconnects during a write, mass backups, other restore buttons, shulker delivery, teleports or simultaneous restores to one target.

## PlayerKits2 and Codex on 26.4

[The paired test](check_ajneb.py) uses unmodified PlayerKits2 1.25.2 and Codex 2.13.2 with generated YAML data. The server matches each JAR separately. Under an owner-and-async profile, the adapter moves the local-file join callback and first-join setup to the original player's scheduler. It coordinates overlapping additions, lookups and removals in the menu list. The kit timer schedules a refresh for each viewer and checks that the window is still tracked on arrival.

Codex ships the action `console_command: xp give %player% 50`. Without an additional command provider, Paper 26.4 rejects this syntax. The region server also refuses console commands from the player's tick thread. In `config/sugarcane-legacy.properties`, the optional `bridge.codex-xp=true` setting gives 50 experience points directly to the online player on their owner for that exact template and expansion. It bypasses console command handlers for this action, including any custom XP provider. Leave it off if such a provider should handle the reward. All other templates and amounts retain their original dispatch checks. There is no replay of previously missed awards.

The fixture writes these settings only to the disposable copy. The two plugin lines below are the normalized plugin fingerprints used by the server.

```properties
admission.default=strict
PlayerKits2=owner-and-async:bd8e2dbafa1bcc340bae7b331525ab57d582b5fb6343676d670c29a2e5265a22
Codex=owner-and-async:ebf5dcb73a5af39300f7aa8a31999b822f916174612371793abaa1ac900cf78a
bridge.codex-xp=true
```

```sh
python3 -B dev/compat/check_ajneb.py "$CANVAS" "$MOJANG" "$EULA" "$TEMP/menus-pair" "$KITS" "$CODEX"
python3 -B dev/compat/check_ajneb.py --stock-reward "$CANVAS" "$MOJANG" "$EULA" "$TEMP/menus-off" "$KITS" "$CODEX"
python3 -B dev/compat/check_ajneb.py --paper "$PAPER" "$MOJANG" "$EULA" "$TEMP/menus-paper" "$KITS" "$CODEX"
```

The two controls require the expected command failure and zero saved XP. On the positive run, two players start 8,192 blocks apart. Both claim the food kit through slot 24 without operator rights, retry it, browse history and close menus simultaneously. The test grants temporary operator rights for self-targeted discovery unlocks and removes them afterward. It checks the exact food quantities, cooldown, discovery record and saved XP total again after restart. It does not cover purchases, arbitrary rewards, MySQL, other-player unlocks, third-party hooks or data saves under load.

## BetterRTP player comparison

The [position probe](rtp_players.py) requires the exact BetterRTP 3.4.2-1 archive alone. Use `RTP` for that JAR and `CONFIG` for its unmodified `plugins/BetterRTP/config.yml` generated in a warmed, isolated Paper copy. The runner verifies both hashes and creates an empty data directory in a new disposable world. The test pins the plugin privately. The adapter only applies to this fingerprint under an owner-and-async profile. The plugin's embedded PaperLib falls back to synchronous chunk reads on this server. Sugarcane changes the three call paths in memory without editing the supplied JAR. It loads chunks asynchronously, runs terrain and dependency checks on the candidate region, and follows the player for retry, preload completion and teleport feedback. A false teleport result clears the pending flag without running the success handler. The adapter serializes the pending map operations used by this build.

```sh
printf '%s\n' 'BetterRTP=owner-and-async:8323e439394c4f6d086fd00feeef42d135d2c401ac2c7bb7ddaa0449a981c22a' > "$TEMP/rtp.properties"
python3 -B dev/compat/boot.py --rtp-config "$CONFIG" \
  "$PAPER" "$MOJANG" "$EULA" "$TEMP/rtp-paper" "$RTP"
python3 -B dev/compat/boot.py --region --profiles "$TEMP/rtp.properties" \
  --rtp-config "$CONFIG" --rtp-no-queue "$CANVAS" "$MOJANG" "$EULA" "$TEMP/rtp-review" "$RTP"
python3 -B -m unittest discover -s dev/compat -p 'test_boot.py'
```

The basic commands record actual operator positions in `first.rtp` and `restart.rtp` in `result.json`. They deliberately preserve failed arrivals. For a pass/fail check, use [check_rtp.py](check_rtp.py) with a warmed Canvas library directory. Run both queue configurations in different directories.

```sh
python3 -B dev/compat/check_rtp.py "$CANVAS" "$MOJANG" "$EULA" "$LIBRARIES" \
  "$TEMP/rtp.properties" "$RTP" "$CONFIG" "$TEMP/rtp-queue"
python3 -B dev/compat/check_rtp.py --rtp-no-queue "$CANVAS" "$MOJANG" "$EULA" "$LIBRARIES" \
  "$TEMP/rtp.properties" "$RTP" "$CONFIG" "$TEMP/rtp-no-queue"
```

Two creative operators start 8,192 blocks apart. A native [observer](RtpProbe.java) vetoes the first transfer. FieldTest must stay put and then retry alongside RidgeTest. Each player must receive exactly one BetterRTP post event on their owner at the requested coordinates with solid support and clear, dry feet and head space. The checker compares both client positions with the next login, then requires another veto and two successful transfers after restart.

This covers free self-service `/betterrtp:rtp` in the normal overworld. Fees, refunds, non-operator permissions, cooldowns, third-party protection hooks, mid-transfer disconnects, queue uniqueness and behavior under sustained load are unverified. The plugin may choose the same queued location for both players. An economy integration can charge before transfer completion. Keep paid use out of this profile's tested scope. Other builds, including 3.6.13 with a Folia declaration, use different code paths.

The [log tests](test_boot.py) cover numbered Bukkit tasks, unnumbered Folia tasks and command exceptions. Attribute a failure only to the named plugin. A grouped run can include both working and failing plugins.

## Command rewards and menus on 26.4

[check_rewards.py](check_rewards.py) uses two [non-operator clients](reward_players.py) 8,192 blocks apart. It repeats each reward twice per boot and reads both saved inventories after each shutdown. Each server gets a fresh world and one restart. Install Python `nbtlib` in the test environment.

Prepare a private `INPUTS` directory with the following files. Keep all licensed builds and caches outside this repository.

- Under `plugins/`, provide the pinned AdvancedKits 1.25.20, DailyRewardsPlus 1.4.8 and EcoSkills 2026.50 builds. Include Vault, ProtocolLib, PacketEvents, PlaceholderAPI, EssentialsX, LuckPerms, a 26.4-compatible eco and EcoEnchants. The original experiment used a private eco port. Compare the helper digests in both result files.
- Include unedited generated defaults at `plugins/AdvancedKits/kits.yml` and `plugins/DailyRewardsPlus/Rewards.yml`. The script verifies their hashes before adding a one-snowball console reward with a one-hour cooldown and a day-one diamond in slot zero.
- Stage the dependency caches under `plugins/AdvancedKits/libraries`, `plugins/LuckPerms/libs` and `libraries`. Include eco's Maven POMs and transitive JARs. Use reviewed `owner-and-async` fingerprints for DailyRewardsPlus and Essentials in the fork's private profile file.

```sh
python3 -B dev/compat/check_rewards.py "$PAPER" "$MOJANG" "$EULA" "$INPUTS" "$TEMP/paper-rewards"
python3 -B dev/compat/check_rewards.py "$CANVAS" "$MOJANG" "$EULA" "$INPUTS" "$TEMP/fork-rewards" --profiles "$PROFILES"
```

Inspect `first.rewards` and `restart.rewards` in each `result.json`. A successful run requires exactly one kit use, a saved cooldown, one snowball, one diamond, both daily clicks and a populated skills screen on each start. The original fork run exited 1 after both boots. The kit consumed a use before console dispatch failed, and unowned callbacks prevented the daily menu from opening. Paper retained both items exactly once. The skills screen opened on both servers. Skill progression, kit item files and the wider helper feature set are outside this test.

## Reading the results

An enable line plus a disable line during normal shutdown is evidence of lifecycle progress. A jar can still have failed initialization, a missing service or a command error. Review both logs and run behavior checks. The comparison input in `flamemc.tsv` is the supplied advertised list. Keep the category repeats visible, compare version pins separately and keep adapted builds distinct. No third-party jars or server data are distributed here.

If a plugin explicitly logs its own `Name | Status: Disabled` banner before shutdown, the assessor records `reported_disabled` and counts the service as failed even if Bukkit retained the plugin container.

## McGit 1.1.0

The [McGit harness](check_mcgit.py) runs the exact native-Folia JAR alone on 26.4. Use fresh directories. The server only sees a temporary file remote inside the same isolated namespace. No real credentials, player files, existing repositories or external pushes are used.

```sh
for mode in offline push missing; do
    python3 -B dev/compat/check_mcgit.py "$CANVAS" "$MOJANG" "$EULA" "$TEMP/mcgit-fork-$mode" "$MCGIT" --region --mode "$mode"
    python3 -B dev/compat/check_mcgit.py "$PAPER" "$MOJANG" "$EULA" "$TEMP/mcgit-paper-$mode" "$MCGIT" --mode "$mode"
done
```

The generic two-boot test on defaults reached shutdown twice per server but final backup failed every time with no repository URL. With a disposable file URL, both servers committed a synthetic configuration manually and on shutdown twice each. The first tag restored to a separate folder, the active file stayed unchanged and the sample password was masked. Reload and doctor ran on both starts. The `offline` case disables auto-push. The `push` case supplies a dummy token for the local file remote. The `missing` case expects the local commits to succeed and push to fail with the remote still empty. The checks do not cover GitHub, online authentication, player actions, update checks or network coordination.

## Teleport material tests

Use Java 25 and fresh output directories. The [snapshot option](../legacy/README.md#destination-materials-for-a-reviewed-listener) uses the digest of the exact native listener. The first command compiles two small native plugins and runs a synthetic visitor on a disposable flat world twice. Its error log **intentionally** includes one failing pinned event and refused remote actions. The harness checks the outcome of each rejection, a changed destination block, player retirement and actual client arrival.

```sh
python3 -B dev/compat/check_teleport.py "$CANVAS" "$MOJANG" "$EULA" "$LIBRARIES" "$TEMP/transfer"
for mode in off mismatch on; do
    python3 -B dev/compat/check_reader.py "$mode" "$CANVAS" "$MOJANG" "$EULA" "$LIBRARIES" "$TEMP/reader-$mode" "$PLUGIN" "$DEPENDENCY"
done
```

The second command tests one supplied native Bukkit listener with optional dependencies in isolated copies. The `off` and `mismatch` runs are negative controls. Inspect `first.transfer` and `restart.transfer` in each `run/result.json`. Require client and server arrival, the intended listener enabled, positive material reads and zero ownership or listener errors before crediting that listener path. A zero-read transfer does not exercise the snapshot. The script records failures without relaxing any server checks. It does not certify unrelated plugin features.

### Multiverse first import on 26.4

A first import of a world without a configured spawn triggers a synchronous
terrain check during Multiverse-Core enable. The region scheduler starts after
that enable returns. Waiting on a region task there prevents the server from
ever reaching the console. Sugarcane rejects compatibility reads that would
enqueue a chunk wait during bootstrap. This does not weaken Folia ownership
checks or make arbitrary synchronous cross-region calls safe.

The first-import adapter in feature 0012 targets the admitted owner-and-async Multiverse-Core 5.9.0
fingerprint in `MultiverseSpawn`. It changes the initial spawn lookup in
memory, leaving the plugin file and descriptor intact. New imports start with
the world's saved spawn. The region owner runs Multiverse's terrain search,
then the global scheduler saves a correction only if the world, Multiverse
entry and spawn are still current. Existing configured spawns are left alone.
A search beyond the owned region is refused with a diagnostic. This test
covers boot and restart, not portal travel or inventory isolation.

Run the existing isolated harness with the stock Core 5.9.0, Inventories 5.3.7
and Portals 5.3.0 jars, a fresh output directory and an accepted EULA. Use a
private profile file containing the following lines.

```properties
admission.default=auto
Multiverse-Core=owner-and-async:07a092b12b3ddf77e34324604105692e9dfecbe878676b9860636562b044afdd
```

```sh
python3 dev/compat/boot.py --region --profiles "$profiles" --delay 6 \
  "$server" "$mojang" "$eula" "$out" "$core" "$inventories" "$portals"
python3 dev/compat/check_multiverse.py "$out"
```

### Player world commands on 26.4

Feature 0012 also adapts two command paths in memory for admitted
`owner-and-async` builds. The stock JARs stay unchanged. See `LegacyTravel`
for the call sites and `check_travel.py` for the exact input hashes.

* For EssentialsX 2.22.0, the immediate teleport path snapshots a player
  destination on its owner, runs the pre-event on the mover, checks terrain
  on the destination region and completes from native teleportAsync. An
  immediate charge follows arrival. Off-owner terrain checks use the ordinary
  safe-ground search instead of reading or changing flight state. A search
  that would wait on a different region can fail with a diagnostic.
* For Multiverse-Core 5.9.0, the plugin checks the sender and parses options.
  Only the prepared create operation runs on the global scheduler. Player
  feedback runs on the sender's owner. This does not grant extra permissions.

Use a sanitized, stopped, disposable 26.4 fixture with an accepted EULA,
cached server dependencies and API, the stock plugins, English messages,
default world names, zero teleport delay, empty ops and no prior test players
or worlds named `test` or `forbidden`. Choose a spawn near End island terrain.
The test copies the fixture and runs both boots in an isolated network.
Never install the invulnerable test listener or launch the output on a public
server. It is deliberately offline with synthetic players.

```sh
python3 dev/compat/check_travel.py "$fixture" "$server" "$fresh_output"
```

The probe checks actual positions for `/world world_the_end` and `/s RidgeTest`,
owner context, pre-event cancellation, non-op denial, player feedback for
`/mv create test normal -t flat` and the flat world's type after restart.
The test does not certify timed teleports, nonzero economy transactions,
disconnect races, inventory isolation or other plugin releases. Essentials
can still print its unsupported server version warning at startup.

### Skript and InvSee++ on 26.4

Paper patch 0013 and Minecraft patch 0021 let Paper parse standalone item
literals using the registry when no command context is bound. The ordinary
dispatcher still supplies its own context. Paper patch 0014 identifies
legacy plugins registering commands after enable so that their callbacks
can submit global work. Patch 0012 applies these additional, fingerprinted
class adaptations in memory through `LegacyClasses`.

* Skript 2.16.2 and 2.17.2 normally use one repeating task to refresh all
  player inventories. Coalesce requests per player and use one tick on that
  player's scheduler. A retired player drops the pending update.
* InvSee++ 0.31.25 normally requests a zero-tick initial delay for its global
  permission refresh. Use one tick and retain the 1,200-tick period. After
  the plugin's save event, persist an online inventory only when the backing
  object still belongs to the same connected player on the executing region.
  Refuse detached or offline saves. Never load a fake player's data into a
  live session.
* EssentialsX 2.22.0 can initialize a random teleport center from the first
  world's border. The player command samples its height on the center region.
  Destination chunk loading and the height search follow the destination,
  and the completion handler follows the target player.

Use each original Skript JAR separately, plus matching InvSee++, Clear and
Give 0.31.25 JARs. The fixture uses automatic admission for the explicitly
non-Folia InvSee++ build, an exact Skript profile and two native add-ons.

```sh
python3 -B dev/compat/check_commands.py "$server" "$mojang" "$eula" "$fresh_output" \
  "$skript" "$invsee" "$clear" "$give"
```

Two loopback clients stand 8,192 blocks apart. Both run a script, receive
its message and get two diamonds. The test counts the remote grant and
clear, checks the two viewer windows and verifies the cleared item stays
absent while unrelated emeralds survive restart. Ender chest commands have
feedback checks only. Dragging, trading, simultaneous edits, offline player
files, arbitrary scripts and plugin reloads remain outside this result.

### TradePro 2.4 on 26.4

The exact TradePro build in `check_trade.py` posts its initial configuration
chain on a private worker. The in-memory adapter carries the enabling session
into that worker without granting it a world owner. The subsequent Bukkit
sync callback uses a cancellable global task. Other TaskChain workers do not
gain a global fallback. Trade construction checks that both players are online
on the caller's region before reading either location. The inventory setup
step stays on that same thread. No Folia thread checks are removed.

Run the original plugin alone in a new output directory. Append `--paper` for
the Paper control, with its own server JAR and output directory.

```sh
python3 -B dev/compat/check_trade.py "$server" "$mojang" "$eula" "$out" "$tradepro"
```

Two non-operators two blocks apart open the trade menus. The test counts
diamonds and emeralds on both players after acceptance and again before any
inventory changes on restart. A second exchange closes without accepting and
must return both items to their original owners. This covers ordinary
same-region item trades. Moving to another region during an open trade,
disconnect during settlement, currency extras, spectators, database logging
and the web panel remain unverified. Cross-region trade construction is
unsupported.

### EssentialsSpawn 2.22.0 and PlayerPoints 3.3.5 on 26.4

Use the original EssentialsX core and Spawn JARs with the PlayerPoints build
pinned in `check_spawn.py`. Provide a Maven-layout cache for PlayerPoints'
declared libraries, including mysql-connector-j 9.1.0 and sqlite-jdbc
3.46.0.0 and their transitive dependencies. The test copies library files
into the isolated server. It needs no network access during either boot.

```sh
python3 -B dev/compat/check_spawn.py "$server" "$mojang" "$eula" "$out" \
  "$library_cache" "$essentials" "$spawn" "$points"
```

Both Essentials plugins use separate strict pins. The Spawn join listener's
four submissions follow the joining player under the add-on session. The
core session must also be live. This grants no general ability to submit
another plugin's tasks. The observed Essentials version warning stays in
the ledger. The test checks the absence of join errors, actual arrival at a
saved spawn 8,192 blocks away on each boot, and a payment of 5 from 17 points
that must leave 12 and 5 after restart. It uses operators and the default
join settings. It does not cover respawn groups, kits, random spawns or
non-operator permissions. Append `--paper` to run the same control on Paper.

## Parties and service checks on 26.4.1

[PartiesAdapter](../../canvas-server/src/main/java/io/papermc/paper/sugarcane/compat/PartiesAdapter.java) recognizes a single Parties 3.2.9 fingerprint under an owner-and-async profile. Its private command worker normally schedules a synchronous event and waits on a latch. The adapter dispatches only the party pre-create, pre-invite, pre-join and pre-chat events on the global tick. The worker waits up to five seconds for the real listener decision. An exception or timeout aborts the command. Pending callbacks check the original session before delivery. An event already executing cannot be rolled back on timeout. This grants no world or player ownership to listeners. Plugins that use player or block APIs directly in these events need their own owner-aware code.

Run both commands with JDK 25 and Bubblewrap. Use local copies of the exact six unmodified plugin builds in [services.json](services.json). Supply the extracted server libraries for probe compilation. The separate cache directory mirrors the manifest's relative file paths. Supply dependency files only, never server data or credentials. Maven paths are relative to Maven Central, except FoliaLib on JitPack. Plan flattens its Maven paths. The English language asset comes from the nightcore-spigot checkout at `270a47f09c2670b34d97fa495cba7d9eaa790114`, file `assets/en.yml`. The manifest records hashes and contains no third-party binaries.

```sh
python3 -B dev/compat/check_services.py "$CANVAS" "$MOJANG" "$EULA" "$LIBRARIES" "$CACHE" "$TEMP/services" \
  "$PARTIES" "$PAPI" "$ROCKET" "$PLAN" "$NIGHTCORE" "$CRATES"
python3 -B dev/compat/check_services.py "$PAPER" "$MOJANG" "$EULA" "$LIBRARIES" "$CACHE" "$TEMP/services-paper" \
  "$PARTIES" "$PAPI" "$ROCKET" "$PLAN" "$NIGHTCORE" "$CRATES" --paper
```

The [observer](ServiceProbe.java) denies one creation, records event context, and grants limited Parties permissions to two synthetic users. One guest has operator status. The clients exercise creation, invitation, acceptance, two-way party chat, membership after restart, permission-dependent placeholder text and the crate editor window. The verifier checks two Plan SQLite sessions per player across a restart. Crate payouts, holograms, analytics web access and arbitrary event listeners are outside this sample. Plan geolocation and update notifications and the Parties update check are off. PlaceholderAPI's hash-list download remains enabled and fails in the offline namespace. The verifier permits only that specific PlaceholderAPI error.

The [Multiverse checks](check_multiverse.py) and [travel exercise](check_travel.py) now accept the exact 5.8.1 build as well as 5.9.0. Use only one core per fixture. Both builds use the same initial spawn read signature and identical create command class. On 5.8.1, the cold import saved a region-checked Nether spawn. The restart retained it. The travel fixture separately verified world creation and permissions, arrival and cancellation with EssentialsX. Its unsupported server warning remains.

## VoidWorld terrain on 26.4.1

Use a fresh output directory for each run. The [fixture](check_void.py) pins the original [VoidWorld 1.0.0](https://cdn.modrinth.com/data/lwUJ9CF0/versions/AhbiFdlx/VoidWorld-1.0.0.jar) archive. It configures a normal overworld with the plugin as its generator in `config/paper-global.yml`. A flat preset would bypass the noise generator that reproduced the regression.

```sh
python3 -B dev/compat/check_void.py "$CANVAS" "$MOJANG" "$EULA" "$LIBRARIES" "$TEMP/void" "$VOIDWORLD"
python3 -B dev/compat/check_void.py "$PAPER" "$MOJANG" "$EULA" "$LIBRARIES" "$TEMP/void-paper" "$VOIDWORLD" --paper
```

Two spectator clients travel 8,192 blocks apart. Each triggers the [test command](VoidProbe.java) on its own region. The observer checks the generator class and ownership, scans each block and biome in the arrival chunk, then writes one gold block. On restart the same chunks must still have the void biome and contain only those two markers, one per chunk. The checker requires both clients to remain connected at the destinations.

The Paper 26.4.1 build 16 control and an admission-only Canvas pilot both selected the correct generator and biome but produced 32,475 and 32,512 non-air blocks. The Paper command above should fail on that control. Minecraft patch 0022 skips the combined terrain pass when a generator declines vanilla noise, surface and cave generation together. It leaves the Bukkit callbacks in place. Mixed opt-outs and existing terrain are outside this check.

### CoinsEngine 2.7.0 on Canvas 26.4.1

Only the exact unmarked Paper build is eligible with `CoinsEngine=reviewed` in `config/sugarcane-legacy.properties`. The profile grants no Bukkit timers and rejects a custom loader or bootstrapper. The tested dependency pair was **nightcore 2.15.1 and VaultUnlocked 2.21.0**. CoinsEngine and nightcore warn that this Minecraft version is newer than 26.2. This result covers the specified operations only.

The Paper control failed without Vault. With Vault, nightcore 2.16.6 expected a different return type from `ExcellentEconomyAPI.currencyRegistry()`. The older compatible nightcore build looked up the exact NMS ItemStack overload of `CraftItemStack.asBukkitCopy`. Sugarcane patch 0016 forwards that overload to the current ItemInstance implementation. Do not infer that the separate nightcore 2.16.6 test passed with this plugin.

```sh
python3 -B dev/compat/check_coins.py "$CANVAS" "$MOJANG" "$EULA" "$CACHE" "$ASSETS_EN" "$TEMP/coins" \
    "$NIGHTCORE_2151" "$VAULT_UNLOCKED" "$COINSENGINE"
```

Use a local dependency cache with a `libraries` subdirectory containing the Canvas API and the pinned libraries from [services.json](services.json). Supply the matching nightcore `lang/assets_en.yml` separately. The two isolated players are non-operators, 8,192 blocks apart. A lab-only attachment gives them `coinsengine.command.currency.balance` and `coinsengine.command.currency.send`. Without grants, the controls could not use these commands. A Bukkit permissions file alone did not resolve this on the test stack.

The console funded 75 coins. An attempted payment of 1,000 left both balances unchanged. The recipient received 19 and returned 7 after restart. Both clients’ confirmations and the two offline SQLite snapshots agreed on balances of 56 and 19, then 63 and 12. Operator controls also passed. External permissions providers, database backends, disconnects during payment and concurrent spending remain untested.

### Stock GriefPrevention and GPAccruals on Canvas 26.4.1

```sh
python3 -B dev/compat/check_accrual.py "$CANVAS" "$MOJANG" "$EULA" "$LIBRARIES" "$TEMP/accrual" \
    "$GRIEFPREVENTION" "$GPACCRUALS"
```

Use the stock 16.18.8 and 1.1 builds and the two exact profiles in [check_accrual.py](check_accrual.py). The original global award timer submitted a per-player task that read blocks on the global thread. The adapter recognizes only the reviewed GP build, its repeating 12,000-tick parent and its one-shot child. It follows the child’s player on the entity scheduler. All checks for the submitting session, plugin and callback loader still apply. No other GP jobs receive this routing.

Two non-operators on distant regions exercised active and idle accrual, permission priority, a cap, cancelled grants and saved balances. The lab invokes the registered global task early three times per boot. It verifies all twelve owner-checked awards across two boots. The ten-minute interval, disconnects during delivery and third-party storage are outside the sample.

### Negative controls

NotBounties 1.22.8 declares Folia support but requires a removed Spigot config accessor (`Server.Spigot` in the 26.4.1 API carries no `getSpigotConfig()`, and `org.spigotmc.SpigotConfig` is gone with spigot.yml — so this build fails the same way on stock Paper 26.4.1, independent of Sugarcane). A local experiment restoring just that read allowed both boots. A 12-diamond bounty then debited the payer before global recipe discovery failed. No bounty existed after restart. The experiment was discarded. Support requires owner-safe payment, recipe and notification handling plus consistent commit and refund behavior. **Release blocker for this plugin:** do not ship or document NotBounties as compatible until a build exists that starts without restored-API experiments and passes a debit/commit/refund sample across restart; an economy loss with no bounty is disqualifying even if startup is coaxed through.

## Skript placeholders, block protection and combat on 26.4.1

Use the eight original builds in [hooks.json](hooks.json). The [CombatLogX 11.4.0.0.1156 archive](https://github.com/SirBlobman/CombatLogX/releases/tag/v11.4.0.0.1156) includes BlueSlimeCore 2.9.2.364. Use the two top-level JARs without expansions. The test also uses [skript-placeholders 1.7.1](https://github.com/APickledWalrus/skript-placeholders/releases/tag/1.7.1) and [WorldGuardExtraFlagsPlus 4.4.7](https://hangar.papermc.io/tins/WorldGuardExtraFlagsPlus/versions/4.4.7). The fixture pins both legacy Skript plugins and leaves the six native declarations intact.

```sh
python3 -B dev/compat/check_hooks.py "$CANVAS" "$MOJANG" "$EULA" "$LIBRARIES" "$TEMP/hooks" \
  "$WORLDEDIT" "$WORLDGUARD" "$EXTRAFLAGS" "$COMBATLOGX" "$BLUESLIMECORE" "$SKRIPT" "$ADDON" "$PAPI"
```

For the Paper control, change the launcher and output directory and append `--paper`. Both starts must pass the following checks.

- Two clients 8,192 blocks apart resolve their own names via the [Skript command](identity.sk) and each other's names via PlaceholderAPI. This exercises player identity only. It gives no permission to read remote inventories or locations.
- The [probe](HookProbe.java) asks each player to break stone and dirt on the owning region. The first start sets the global `deny-block-break` flag for stone. The second must retain it without another flag command. Verify both the return values and the block types.
- The players meet. The probe applies one point of player-sourced damage after checking ownership of both players. CombatLogX must tag both and subsequently expire both tags. This tests its core timer. CombatLogX selects a fallback EntityHandler and warns that 26.4.1 is unsupported. Logout penalties, commands, expansions and other combat types remain unverified. BlueSlimeCore 2.9.10.Beta-543 caused a Metrics constructor linkage error with this CombatLogX build.

PlaceholderAPI fails its remote hash-list fetch in the isolated network. The checker allows this specific error and does not award a clean PlaceholderAPI result. The original Paper 16 candidate failed while parsing Skript item aliases with no command context. The local Paper control with the standalone item parser and terrain opt-out patches passed these checks and the VoidWorld probe. The original candidate remains unchanged.

## Minepacks on 26.3

Use the 26.3 Canvas launcher, its extracted libraries, the matching Mojang input and [Minepacks 2.5.9.1 Standalone](https://github.com/GeorgH93/Minepacks/releases/tag/v2.5.9.1).

```sh
python3 -B dev/compat/check_packs.py "$CANVAS_263" "$MOJANG_263" "$EULA" "$LIBRARIES_263" "$TEMP/packs" "$MINEPACKS"
```

The protocol 777 fixture disables automatic updates on a disposable copy. Two clients open private nine-slot packs and use inventory clicks to deposit different items. The [probe](PackProbe.java) checks each exact stack, other slots, cursor and player inventory on initial deposit, reopen and restart. Directly setting a slot in the open menu missed the plugin's change tracking in an earlier probe. Minepacks warns that Paper support is experimental. The same JAR explicitly disabled itself on 26.4.1, so the 26.3 test does not count toward the 26.4 comparison.

## AuthMe and WorldGuard proxy settings on 26.4.1

AuthMe 6.0.1-b2770 requested shutdown during startup because `Server.Spigot.getConfig()` was missing. The same issue reproduced on a 26.4.1 Paper development build. The WorldGuard 7.0.19+2400-f395a16 server report also uses the old `getPaperConfig()` method.

[SpigotProxyConfig](../../canvas-server/src/main/java/io/papermc/paper/sugarcane/compat/SpigotProxyConfig.java) recognizes the loader fingerprints of these two Folia-declared builds. It maps just three methods to detached snapshots of the individual BungeeCord and Velocity flags. The snapshots contain no proxy secret. Other readers keep their own fallback logic. No admission, authentication or scheduler policy changes are required.

Use the four original plugin archives and offline Maven cache entries pinned in [auth.json](auth.json). Supply the server's extracted libraries for compiling the probe and a separate cache rooted at the directory containing the Maven group paths. Each invocation needs a fresh output directory.

```sh
python3 -B dev/compat/check_auth.py "$CANVAS" "$MOJANG" "$EULA" "$LIBRARIES" "$CACHE" "$TEMP/forms" \
    "$AUTHME" "$WORLDEDIT" "$WORLDGUARD" "$PACKETEVENTS"
python3 -B dev/compat/check_auth.py "$CANVAS" "$MOJANG" "$EULA" "$LIBRARIES" "$CACHE" "$TEMP/explicit" \
    "$AUTHME" "$WORLDEDIT" "$WORLDGUARD" "$PACKETEVENTS" --explicit
python3 -B dev/compat/check_auth.py "$CANVAS" "$MOJANG" "$EULA" "$LIBRARIES" "$CACHE" "$TEMP/flags" \
    "$AUTHME" "$WORLDEDIT" "$WORLDGUARD" "$PACKETEVENTS" --flags
```

**Default registration passed on the reviewed build after the [registration cache fix](AuthRegistration.md).** The earlier proxy-only build signed in one of three newly registered members automatically. A cached missing account could outlive the insert. The new test checks for the unknown-account response, access decisions on both clients and the protected handler’s execution log.

The `--explicit` run sets `settings.registration.forceLoginAfterRegister` in the disposable copy. It requires the new account to remain signed out until a separate sign-in after restart. The `--flags` run uses no clients and tests BungeeCord alone, then Velocity alone. The player tests have both flags off. WorldGuard reported all three combinations correctly. These checks exclude real proxy traffic, premium accounts, GeoIP, permissions providers, inventory protection and production authentication. PacketEvents 2.15.1 was present. Keep the disposable output private.

## ServerManager and Allium development reloads on Canvas 26.4.1

This check replaces a **single development JAR** using `/sm pm reload Allium`. The global server reload and datapack reload guards stay in place. Minecraft patch 0023 takes a snapshot of the suggestion root and rejects stale command packets. Paper patch 0015 coordinates the corresponding root writes. Permission checks and plugin events run outside the snapshot lock.

Use the standalone ServerManager 1.0.3 with the regional Allium reload path and Allium 1.0.6 with the disabled-host chat cleanup guard. Use an empty test server without addons or service consumers. The manager schedules inventory preparation on player owners, runs the swap on the global scheduler and sends command refreshes back to each player. This is a development convenience. It cannot guarantee that arbitrary plugin workers, listeners, custom GUI state or retained service references are safe across a reload.

Build a normal `Allium.jar` first. For the second build, add a command named `sugarhotprobe` under `commands` in the test copy of plugin.yml, and add this handler at the end of `AlliumBootstrap.onEnable` after successful startup. Keep this build out of production.

```java
getCommand("sugarhotprobe").setExecutor((sender, command, label, args) -> {
    sender.sendMessage("AlliumRevisionB-" + sender.getName());
    getLogger().info("HOTPROBE " + sender.getName());
    return true;
});
```

```sh
python3 -B dev/compat/check_swaps.py hotswap "$CANVAS" "$MOJANG" "$EULA" "$TEMP/swap" \
    "$MANAGER" "$ALLIUM" --replacement "$SECOND_ALLIUM"
python3 -B dev/compat/check_swaps.py reload "$CANVAS" "$MOJANG" "$EULA" "$TEMP/scripts" "$SKRIPT"
```

The test uses two synthetic players 8,192 blocks apart. It checks the original, replacement and restored builds in order, first from the operator's command and then from the console on a second boot. It checks command packet contents, one execution per player, both connections and the restored JAR digest. The ordinary boot summary flags the two planned disables. The dedicated verifier requires those transitions and rejects lifecycle errors. The separate script check uses Skript 2.17.2 and reloads a named script twice per boot, checking both players' identities after each edit.

## Legacy recipe and GUI materials on Canvas 26.4.1

```sh
python3 -B dev/compat/check_swaps.py material "$CANVAS" "$MOJANG" "$EULA" "$TEMP/items" \
    "$TOME" "$BARS" "$MENDING" --libraries "$LIBRARIES"
```

The unmodified archives are pinned in [check_swaps.py](check_swaps.py). ExperienceTome 1.2.0 documents AIR as an empty recipe slot. Its adapter translates those keys into spaces while preserving surrounding ingredients. PurpurBars 4.0.0 deliberately omits its API version. Only its two GUI icon methods get modern material references. Other recipe and class conversions keep normal Bukkit rules.

On two fresh accounts, the fixture checks a rejected occupied corner, a valid recipe through Bukkit's crafting API, real sneak/use and use packets, and exact stored and player XP through restart. It also checks the two PurpurBars menu icons and matching boss bar add/remove IDs. It checks MendingBeGone 1.3.2 on a pickaxe and enchanted book in a disposable inventory, including retention of Efficiency II. No villager trades, transfer between players, or boss bar metric accuracy were tested.

## BetterTeams and ChatColor2 on Canvas 26.4.1

[check_teams.py](check_teams.py) pins three original JARs by SHA-256. It uses the [BetterTeams 5.1.9 master build](https://github.com/booksaw/BetterTeams/actions/runs/40216597571) at tag commit `6e97d837dc69419c1c589eccd099f722b92dc641`, [ChatColor2 1.14.2](https://modrinth.com/plugin/chatcolor/version/njAeUh5h) and PlaceholderAPI 2.12.3. Run in a new directory with Java 25, an accepted EULA and the 26.4.1 Mojang JAR.

```sh
python3 -B dev/compat/check_teams.py "$CANVAS" "$MOJANG" "$EULA" "$TEMP/teams" "$BETTER_TEAMS" "$CHAT_COLOR" "$PAPI"
```

Use these settings in `config/sugarcane-legacy.properties` for a private test copy.

```properties
admission.default=strict
BetterTeams=reviewed
ChatColor2=owner-and-async:249db8eff268d41072608412e4e190a3a362596b8d1978815f1a6f0171c69c10
```

Set **useTeams to false** in `plugins/BetterTeams/config.yml` before enabling BetterTeams. The reviewed adapter refuses startup if this is missing or true, before enabling the plugin. This setting disables vanilla scoreboard integration. Its default name tag implementation tries to create scoreboard teams on a player's region and can leave partially created teams. Test with fresh data. The fixture also sets `checkUpdates: false` for isolation and `invite: 4` for a four-second expiry test. It retains the default delayed extension startup with no external extensions installed.

BetterTeams declares Folia support. The exact reviewed profile uses async task tracking for its custom command class. Two synchronous sites are adapted during loading. Global ticks handle extension startup and invitation deadlines. Online expiry notifications execute on the current recipient's entity scheduler. A disconnected recipient loses the expired entry in the team's copy-on-write invitation list. These changes do not authorize arbitrary synchronous Bukkit timers. No scoreboard guard is relaxed.

ChatColor2 is a legacy Bukkit plugin. Its pinned adapter prepares the YAML player directory after enable and handles the 26.4.1 version check for RGB. The test selects RGB and named colors, then inspects both clients' chat packets on both boots. It checks membership and player colors through remote placeholders, refusal after online and disconnected invite expiry, re-invitation, persistence, leaving and removal of the team prefix. Two synthetic operators run 8,192 blocks apart. The offline PlaceholderAPI hash-list fetch is an explicit recorded error. External expansions, SQL, ordinary player permissions, third-party extensions, combat, raids and high concurrency are outside this sample.

## Concurrent sales, chat, loot and protocol checks

These fixtures use Java 25, four region workers, an isolated network namespace and two non-operator loopback players. Every output path must be new. Use a local copy of the server EULA file and the matching cached Mojang server. The test harness never downloads plugins. Supply the exact builds pinned in the check scripts. The 26.3 and 26.4.1 scenarios use different launchers and library trees.

### PrimeSeller-Fork 2.1.2 with CoinsEngine

The [manual and automatic sale tests](check_prime.py) use the same cache, nightcore language asset, VaultUnlocked 2.21.0, CoinsEngine 2.7.0 and nightcore 2.15.1 as the payment fixture. Supply [PrimeSeller-Fork 2.1.2](https://modrinth.com/plugin/primeseller-fork/version/kHi2RLsR) separately. This is a different plugin from the original PrimeSeller listing.

```sh
python3 check_prime.py "$SERVER" "$MOJANG" "$EULA" "$CACHE" "$ASSETS" "$OUT/manual" "$NIGHTCORE" "$VAULT" "$COINS" "$SELLER"
python3 check_prime.py "$SERVER" "$MOJANG" "$EULA" "$CACHE" "$ASSETS" "$OUT/automatic" "$NIGHTCORE" "$VAULT" "$COINS" "$SELLER" --auto
```

The test builds an offline translation file from the matching game's English language data. It uses unlimited fixed-price items with price reduction off. Both players open the seller at once, click sell inventory, retry with no sellable items, and swap locations after restart. The verifier compares the actual quantities, each client's raw price text, the unsold sticks and SQLite balances after shutdown. The second run assigns emeralds and gold ingots to different players and checks removal and payment without another click. Both clients close together. Their distinct saved settings must survive restart. The vendor samples up to an extra 1e-9 per item even at equal price bounds. We check a narrow tolerance for that discrepancy in the database and require exact displayed prices.

The test writes these settings in its disposable world.

```properties
admission.default=strict
PrimeSeller-Fork=owner-and-async:e90b54f3b50336e48f687865e378ed22336eb6dd57a5bdd233e70c267d7bc8ff
CoinsEngine=reviewed
bridge.nightcore-format=edc8e5ad677f6208412859b5099ea4a0995b73ed9221743f954cc2ea266ee592
```

The reviewed seller build requires `understating-price.enable=false` in config.yml, with `limited.enable=false` and `unlimited.enable=true` in items.yml. Enable and the admin reload command check these values. Sugarcane leaves the operator’s prices untouched. Three concurrent UUID maps replace the shared player indexes. Load and save serialize access to the plugin’s single YAML file. Its synchronous disk writes can delay another join or quit. Its repeating global timer schedules the original per-player sale on the player's owner. The session cancels pending work on disable and the entity scheduler retires it on disconnect. The nightcore option is independent and off by default. It clones the configured DecimalFormat for each call to UniFormatter.format(double), keeping symbols and rounding without sharing scratch buffers between regions. It grants no scheduler permissions. No input JAR is rewritten on disk.

Scope is limited to the tested setup. Limited stock, price reduction, simultaneous settings edits, shop refreshes, in-flight disconnects and failed payments need separate work. The test does not certify transaction atomicity or recovery after a crash.

### Original PrimeSeller 3.0.1 on 26.4.1

This profile is for a local build of the [original upstream revision](https://github.com/destroydevs/primeseller/tree/e38de220640e4a6c05477095da4a728d896e0613). The original descriptor has no Folia declaration. A marketplace build with different bytecode needs its own review. Use the [source archive](https://codeload.github.com/destroydevs/primeseller/tar.gz/e38de220640e4a6c05477095da4a728d896e0613) and JDK 25. The fixture builder checks the archive and both output JARs. It uses javac with the Java 21 target for the plugin and expands the three properties in plugin.yml from the original project.

The plugin compile path contains CoinsEngine 2.5.0, Paper API 1.21.8, PlaceholderAPI 2.11.6, VaultAPI 1.7, Adventure API, Key and MiniMessage 4.24.0, Examination API and String 1.3.0, SnakeYAML 2.3, Gson 2.11.0, JetBrains annotations 26.0.2, bungeecord-chat 1.21-R0.2-deprecated+build.21 and Guava 33.3.1-jre. Compile the observer against the runtime CoinsEngine and nightcore builds from the PrimeSeller-Fork test plus the 26.4.1 server libraries.

```sh
python3 -B build_prime.py "$ARCHIVE" "$FIXTURES" "$COMPILE_PATH" "$OBSERVER_PATH"
python3 -B check_prime.py "$SERVER" "$MOJANG" "$EULA" "$CACHE" "$ASSETS" "$OUT/original" \
    "$NIGHTCORE" "$VAULT" "$COINS" "$FIXTURES/PrimeSeller-3.0.1.jar" "$FIXTURES/PrimeOwner.jar" --original --auto
```

Use the same strict, economy and formatter settings as the fork fixture. Replace its seller line with the original's pin.

```properties
PrimeSeller=owner-and-async:77584874de0261771f27befeb1fffd584312a07165be7c1c410cfe6fab560b1e
```

The same three pricing flags apply. The automatic sale runs on the player's scheduler. The adapter also isolates the original plugin's shared indexes, locks its number formatter during use and serializes its YAML load and save methods. The catalog stays fixed until restart. Sugarcane rejects admin edits and reloads, and cancels the scheduled rotation on its first attempt. An empty-player check alone would race a new join. The test forces a five-second rotation, requests a reload before join and an update during play, and requires all three refusals on both boots.

The passive [lab observer](PrimeOwner.java) checks CoinsEngine balance events from the seller. An earlier control paid the right amounts while all four automatic sales ran on the global thread. Each boot must produce two manual payments, two empty attempts with zero change and two automatic payments, all on the corresponding player owner. The final balances must be $58 and $104. Claims extend only to this fixed-price Vault setup. The original seller removes items before submitting the deposit and ignores a failed response. Provider failures, interrupted transactions and recovery remain unsafe to assume.

### OldCombatMechanics 2.8.1 on 26.3

```sh
python3 -B check_combat.py "$SERVER_263" "$MOJANG_263" "$EULA" "$OUT/combat" "$OCM"
```

Use [2.8.1](https://hangar.papermc.io/kernitus/OldCombatMechanics/versions/2.8.1) and the 26.3 launcher. The fixture writes a strict profile with the following exception.

```properties
OldCombatMechanics=owner-and-async:5e7614b4001ba851e7101e89209cd78ad29e78de3bbf95aa48ef845a7a2f0b7a
```

Owner-only scheduling refused the plugin's asynchronous save on join. Two protocol 777 clients now exercise a diamond sword against a raised and then released sword before and after restart. The test requires attack speed 37.6, 4.5 damage while blocking, 8 after release, the blocking component and no substituted shield. PacketEvents must load. Remote update checks cannot complete in this isolated environment. This result covers the tested combat behavior on 26.3 only.

### ShopGUIPlus 1.115.0 on 26.4.1

Run `python3 -B check_shop.py SERVER MOJANG EULA CACHE NIGHTCORE_ASSETS NEW_DIR NIGHTCORE VAULT COINSENGINE LUCKPERMS SHOPGUIPLUS` with the private original builds. Use the CoinsEngine test cache plus the LuckPerms 5.5.96 dependency JARs under `plugins/LuckPerms/libs`. The checker records hashes of those libraries. The five plugin builds are pinned. The fixture uses strict admission, the reviewed CoinsEngine 2.7.0 profile, the nightcore 2.15.1 formatter bridge, Vault 2.21.0, and unmodified ShopGUIPlus and LuckPerms. ShopGUIPlus declares Folia support. The test includes no HeadDatabase.

Two non-operators 8,192 blocks apart open `/shop ores`. The default group receives `shopguiplus.shops.ores` once. On each boot, both players click the diamond offer and confirm, then right-click the same offer to sell and confirm. FieldTest buys eight diamonds for $1,000 and sells them for $100. The checker compares the menu screens, chat responses, item counts, transaction log and saved SQLite balances. FieldTest starts at $2,000 and finishes the two runs at $1,100 and $200. RidgeTest starts at $0, receives insufficient funds and missing item messages, and retains no diamonds or money. The first shutdown must preserve the balance and permission for restart.

The result covers the default diamond trade only. It does not establish support for custom items, HeadDatabase integration or other economy providers. The original grouped run with a failed HeadDatabase dependency remains a known failure. CoinsEngine reports that the platform is newer than its stated 26.2 range.

### Two-player regressions

```sh
python3 check_spawn_guard.py "$SERVER" "$MOJANG" "$EULA" "$LIBRARIES" "$OUT/spawns"
python3 check_loot.py "$SERVER" "$MOJANG" "$EULA" "$LIBRARIES" "$SQLITE_REPO" "$OUT/drops" "$ROSE"
python3 check_chat_pair.py "$SERVER" "$MOJANG" "$EULA" "$OUT/chat" "$CHATCONTROL" "$PROTOCOLLIB"
```

- [SpawnGuardProbe](SpawnGuardProbe.java) is a synthetic legacy Bukkit plugin. A global task and a player on a distant region must both be refused before the spawn consumer runs. Owner-local text displays must spawn and be removed. CraftWorld also checks pending passengers before adding any part of the tree. This guard only applies inside a legacy frame. It cannot repair ChatBubbles' global spawn or its later cleanup of an absent armor stand.
- [RoseLoot 1.4.4 snapshot](https://repo.rosewooddev.io/repository/public/dev/rosewood/roseloot/1.4.4-SNAPSHOT/roseloot-1.4.4-20261004.225018-1.jar) needs the SQLite JDBC 3.42.0.0 JAR and POM under `org/xerial/sqlite-jdbc/3.42.0.0` in the supplied Maven cache. Only [the grass table](loot-grass.yml) is enabled. Each grass break must give three emeralds plus dirt, while plain dirt gives only dirt. The roles reverse after restart. RoseLoot 1.4.3 failed converting vanilla creeper drops. The snapshot generated an example but omitted the skeleton condition. Leave those examples disabled.
- [ChatControl Free 5.9.6](https://modrinth.com/plugin/chatcontrol/version/d7GcbicX) runs alongside ProtocolLib 5.5.0-SNAPSHOT. A second world repeats the chat sequence with ProtocolLib alone. Verify the sender, body, capitalization, punctuation, duplicate rejection and movement requirement after login. ProtocolLib reports this game version as untested. The legacy login listener disables reconfiguration APIs. Signed chat, optional packet rules and ChatControl 12.3.0 are outside the pass.

### Protocol and player registration checks

```sh
python3 check_wire.py via "$SERVER" "$MOJANG" "$EULA" "$LIBRARIES" "$OUT/via" "$VIA" "$BACKWARDS"
python3 check_wire.py packet "$SERVER" "$MOJANG" "$EULA" "$LIBRARIES" "$OUT/packet" "$PACKETEVENTS"
python3 check_wire.py grim "$SERVER_263" "$MOJANG_263" "$EULA" "$LIBRARIES_263" "$OUT/grim" "$GRIM"
```

| Server | ViaVersion and ViaBackwards | PacketEvents | GrimAC |
| --- | --- | --- | --- |
| 26.3 | 5.12.3-SNAPSHOT and 5.12.3, client protocols 776 and 777 | 2.14.0 | 2.3.74 |
| 26.4.1 | 5.13.2 and 5.13.2, client protocols 777 and 779 | 2.15.2+4c03c4a6-SNAPSHOT | Untested here |

The Via test checks the protocol reported by the plugin and two direct replies per player on each boot. ViaBackwards 4.2.0 failed initialization against ViaVersion 5.12.3-SNAPSHOT with a missing `Config(File)` constructor: that pairing mixes Via generations (ViaVersion 5.x `util.Config` only offers `Config(File, Logger)`, verified by `javap` on 5.13.1), so it fails identically on any server and is a version-pairing incompatibility, not a Sugarcane defect. Matched generations (5.13.2 + 5.13.2 on 26.4.1) pass with players; no compatibility shim for the removed Via API will be added. PacketEvents must match each incoming unsigned command to its sender and handler exactly once and unregister the listener with no unmatched packets. Version 2.15.1 reported protocol 778 on native 779 connections. GrimAC uses its own bundled PacketEvents. Only the update lookup is off. The probe checks the registered player UUID, name, world and presence of checks. It makes no claim about detection accuracy.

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

Run [check_fill.py](check_fill.py) with Java 25 and a local library cache
containing AuraSkills' Adventure dependencies, their parent POMs and annotations.
The optional 26.3 pair also requires sqlite-jdbc 3.42.0.0.

```sh
python3 -B dev/compat/check_fill.py "$CANVAS" "$MOJANG" "$EULA" "$LIBRARIES" "$TEMP/fill" "$AURASKILLS"
python3 -B dev/compat/check_fill.py "$CANVAS_263" "$MOJANG_263" "$EULA" "$LIBRARIES" "$TEMP/pair" "$AURASKILLS" --itemjoin "$ITEMJOIN"
```

The 26.3 run used ItemJoin 6.1.9-b1154 with all 24 defaults. Both players
kept the tagged sword before and after the menu tests. The 26.4 and 26.4.1
runs used AuraSkills alone. This does not validate ItemJoin's animation
tasks or newer server versions.

## VexBot tick callbacks on 26.4.1

Automatic admission skips the observed VexBot 3.3.37+paper-mc26.4 archive
(SHA-256 `017ce7f3ca56b77e075e6d9c0cc095864bc0031401963af93cf7b56cc3942264`).
The panel calls an unsupported global tick getter from per-region tick events.
Its subsequent scan would access worlds and entities outside the current region.
Do not force a profile for this build. The check applies only to that fingerprint
and leaves server tick counters and thread checks intact.

## HMCCosmetics 2.9.3 on Canvas 26.3

The [26.3 adapter](https://github.com/castledking/Sugarcane/blob/9ddbb3c5d3a8fbe201970f56d26a76ef10a6aea2/dev/legacy/README.md#hmccosmetics-293-on-263)
targets one local assembly of the [published common module](https://repo.hibiscusmc.com/releases/com/hibiscusmc/HMCCosmetics/2.9.3/).
The module lacks a plugin descriptor. The lab used the descriptor settings
and Triumph GUI relocation from [upstream at 4bfdc527](https://github.com/HibiscusMC/HMCCosmetics/tree/4bfdc5277e2cfe38bbbacbfb0f2c3a07cfae76bd)
([license](https://github.com/HibiscusMC/HMCCosmetics/blob/4bfdc5277e2cfe38bbbacbfb0f2c3a07cfae76bd/license.md)).
The same JAR was used on the control and the candidate. A separately packaged
release needs its own fingerprint review and tests.

Use the pinned assembly, HibiscusCommons 0.9.4, Minecraft 26.3 and an offline
Maven cache with dependency POMs and Commons Lang 3.17.0. The fixture configures
strict admission and writes the exact owner-and-async pin in each disposable copy.
Use a fresh output directory for each run.

```sh
python3 -B dev/compat/check_hmc.py "$SERVER263" "$TEMP/hats" "$MOJANG263" "$EULA" "$HMC293" "$HIBISCUS094" "$HIBCACHE"
python3 -B dev/compat/check_hmc.py "$SERVER263" "$TEMP/online" "$MOJANG263" "$EULA" "$HMC293" "$HIBISCUS094" "$HIBCACHE" --case granted --stop-online
python3 -B dev/compat/check_hmc.py "$SERVER263" "$TEMP/rejoin" "$MOJANG263" "$EULA" "$HMC293" "$HIBISCUS094" "$HIBCACHE" --case rejoin
python3 -B dev/compat/check_hmc.py "$CONTROL263" "$TEMP/control" "$MOJANG263" "$EULA" "$HMC293" "$HIBISCUS094" "$HIBCACHE" --control
```

Append `--verify-only` to the same command to recheck saved evidence. Each
case uses two non-operators 8,192 blocks apart on protocol 777 and two boots.

- The default run checks direct hat grants and a separate parent permission
  fixture that leaves both hats locked. The first pair equips baseball and
  frog hats, restores them after restart and removes them. The second pair
  sees denials on both boots. Both checks inspect menu and equipment packets,
  real inventories and SQLite values by UUID.
- `--stop-online` stops with both players connected and their menus open.
  The hats must survive the first stop and remain removed after the second.
- `--case rejoin` delays the first player's load with an exclusive SQLite
  lock. The player disconnects and reconnects while the lock is held. Only
  the replacement session may initialize. Database triggers check for exactly
  one insert per player per boot, including after removal and re-equipping.
- `--control` requires the observed failure on 25ac5aa49c. The four joins
  failed to schedule initialization and all eight menu requests returned
  `Invalid Player!` despite clean startup and shutdown.

This covers self-service hats with SQLite and default Bukkit viewer search.
Viewers outside the current owner are filtered. Network-thread packet hooks
pass through, so vanilla resyncs may temporarily hide cosmetics. Cross-region
viewers, resource packs, wardrobes, backpacks, hidden-state persistence,
hot reload and database failure recovery remain outside this result.

## CombatLogX 11.7 on Canvas 26.4.1

Use the two top-level JARs from [Jenkins build 1357](https://jenkins.sirblobman.xyz/job/SirBlobman/job/CombatLogX/job/main/1357/) without expansions. The ZIP SHA-256 is `9c9f577dbc52c4ccffd398ce977dafbd1d5d47812c4f514c220561a8d2790b9e`. The bundled BlueSlimeCore is byte-identical to [2.9.10.Beta-544 on Hangar](https://hangar.papermc.io/SirBlobman/BlueSlimeCore/versions/2.9.10.Beta-544). Both JARs declare Folia support in their Paper descriptors.

```sh
python3 -B dev/compat/check_logout.py "$CANVAS" "$MOJANG" "$EULA" "$LIBRARIES" "$TEMP/logout" \
    "$COMBATLOGX" "$BLUESLIMECORE"
```

Two non-operators receive only the timer command grant from the probe. Both clients see the countdown after a protocol 779 attack and the expired reply after the default ten-second timeout. The defender reconnects safely after expiry. A second hit followed by a tagged disconnect produces one punishment and death, clears the opponent’s tag, and requires a respawn on reconnect. The clients swap roles after restart. The first punishment must persist, and the final saved count must be one per player.

The handler is `EntityHandler_26_1_R1`, which BlueSlimeCore selects explicitly for 26.4.1. The update checker cannot reach Hangar inside the isolated lab. Expiry events run on the global scheduler. The probe records cached identities for these events and reads player state on the owning region. No expansion, third-party listener, kick or ranged damage behavior was tested. The earlier 11.4.0.0.1156 pair still has its own fallback warning.

## LifeStealZ 2.21.1 on Canvas 26.4.1

The following three server adapters check the admitted plugin's name, version,
legacy declaration and full content fingerprint. They run in the class loader
under owner-and-async admission and leave the input files unchanged. The trials
use explicit pins and strict admission. Automatic admission of the same content
can select these adapters too. The trials below cover the pinned path.

```properties
LifeStealZ=owner-and-async:b484c2d6f448ae900f8f4bacbd064f2cf5b6617c3e39a145c601de3c3d06f130
```

```sh
python3 -B dev/compat/check_hearts.py "$SERVER" "$MOJANG" "$EULA" "$TEMP/hearts" "$LIFESTEALZ"
```

LifeStealZ 2.21.1 shares one SQLite connection between simultaneous callers.
Its storage methods close their checkouts with try-with-resources. On e06d00163b,
withdrawal and reuse in different regions closed another player's connection
or statement on both boots. Subsequent saves could hide the failure. The server
now gives each checkout a separate connection to the plugin's original URL.
The plugin still does synchronous database work. A slow disk or competing
writer can still delay an operation.

Two non-operators on distinct loopback addresses withdraw a heart concurrently
8,192 blocks apart and consume it. The fixture compares the actual heart item,
the two `/hearts` replies, max health and the UUIDs and values in SQLite at
each step. It brings the players together for a lethal attack and requires a
respawn, a transfer of one heart and matching health after restart. The players
switch roles on the second boot. Append `--verify-only` to recheck the evidence.
This does not test ranged kills across regions, elimination, revives, third-party
hooks or other database providers. The update service is unreachable in the lab.

## PotionStacker 1.0.0 on Canvas 26.4.1

The [original 1.0.0 JAR](https://cdn.modrinth.com/data/zpoqD4CV/versions/iCl5bnaf/PotionStacker.jar)
has SHA-256 `b5aedd1bd0765d6657968d9ee7c3b09923af9d00fdafebcfc4e829cedd2e8230`.
The test writes `admission.default=strict` and the following pin.

```properties
PotionStacker=owner-and-async:ec52147b84b958cb07b59566721d60b48824628629f41a803b777cf9cea23d7e
```

```sh
python3 -B dev/compat/check_potions.py "$CANVAS" "$MOJANG" "$EULA" "$LIBRARIES" "$TEMP/potions" "$POTIONSTACKER"
python3 -B dev/compat/check_potions.py "$CONTROL" "$MOJANG" "$EULA" "$LIBRARIES" "$TEMP/blocked" "$POTIONSTACKER" --control
```

Use e06d00163 for the blocked-use control. Two non-operators in survival,
8,192 blocks apart, pick up water and awkward potions as item entities and
repeat the actions after restart. The original listener changes the stack
size correctly, but sets the cooldown in the interaction event. Vanilla then
sees an active cooldown before it can use the potion. On that control the
clients still receive cooldown packets, yet no launch or consumption occurs.

The exact-build adapter keeps the existing cancellation branch and applies
a one-second vanilla use-cooldown component during the plugin's stack
normalization. Successful launches and completed drinks start the cooldown.
The probe vetoes each player's first splash launch on each boot. The test
checks that the veto costs nothing, each allowed throw delivers exactly one
matching projectile, early retries fail, an interrupted drink costs nothing,
a full drink adds one glass bottle, and an off-hand lingering potion works.
After restart, two new pickups refill the saved 14-stack to 16 without
altering the extra potion. Vanilla stone remains unchanged.

The component persists on items after shutdown, including if the plugin is
later removed. A stack with different components may stay separate until
normalized. Existing custom cooldowns are retained. This trial covers player
inventory, pickups, drinking and throws. It does not cover brewing stations,
container automation, custom potion effects, pack clients or arbitrary
cross-plugin use rules.

## LPC and EasyCommandBlocker on Canvas 26.4.1

Use the original LPC 3.7.2, EasyCommandBlocker 1.20.1 and LuckPerms 5.5.96 JARs.
Point `LP_LIBS` at a private copy of `plugins/LuckPerms/libs`. Each case needs a new output folder.
The fixture sets strict admission and verifies the plugin inputs before each start.

```sh
python3 -B dev/compat/check_lpc.py "$SERVER" "$MOJANG" "$EULA" "$LP_LIBS" "$TEMP/lpc" "$LPC" "$ECB" "$LP"
python3 -B dev/compat/check_lpc.py "$SERVER" "$MOJANG" "$EULA" "$LP_LIBS" "$TEMP/custom" "$LPC" "$ECB" "$LP" --case custom
python3 -B dev/compat/check_lpc.py "$CONTROL" "$MOJANG" "$EULA" "$LP_LIBS" "$TEMP/control" "$LPC" "$ECB" "$LP" --case control
```

Append `--verify-only` to compare a saved run with its logs and client packets. Two non-operators
8,192 blocks apart get different LuckPerms prefixes and colors. Each sends one unsigned
chat message per boot. Both players must receive each formatted message exactly once.
Both may run `/list` and hold Bukkit plugin-list and version permissions. Only RidgeTest
gets `easycommandblocker.bypass.commands`. The ordinary player must receive a denial for
`/plugins` and `/bukkit:pl` while RidgeTest sees all three plugins. All grants happen on
the first boot, so the second boot tests persistence.

On e06d00163b the stock `/ver` action tried to dispatch a console command from the
player's region before cancelling the original event. The control requires both the
dispatch failure and the version leak on each boot. The reviewed build cancels the
blocked command before its actions and applies the bundled kick to the original
player on their owner via the plugin API. This bypasses console command processing
and uses the PLUGIN kick cause. The test requires the exact disconnect message.
A separate custom-action run substitutes a harmless console message. It must leave
the command blocked and report the unsupported action without logging or sending
its contents. Arbitrary console actions, signed chat, tab-completion filtering and
external listener overrides are outside this check. The update check cannot reach
its upstream site inside the isolated network.

```properties
LPC=owner-and-async:339efd4656aee7890ecac9bf9e45baa7071a17feb56135df4e460841bf9a1581
EasyCommandBlocker=owner-and-async:b5bc554701f4a5ec4637b0ba24d9582d9f6acfa29472b3fa5c50c8789a5667bb
```

LPC needs no plugin-specific transformation in this test. The EasyCommandBlocker
adapter recognizes only the exact bundled kick template. A changed console action
stays blocked and produces one diagnostic per plugin instance.

## OpenInv 5.3.5 on Canvas 26.3

Use Java 25, a fresh output path, the 26.3 server libraries and the unmodified
[OpenInv 5.3.5 release](https://github.com/Jikoo/OpenInv/releases/tag/5.3.5).
The SQLite directory contains both `sqlite-jdbc-3.49.1.0.jar` and its matching
`.pom`. The runner verifies the input hashes and uses the isolated boot harness.

```sh
python3 -B dev/compat/check_openinv.py "$SERVER263" "$MOJANG263" "$EULA" \
  "$LIBRARIES263" "$TEMP/openinv" "$OPENINV" "$SQLITE"
```

OpenInv declares Folia support and runs with strict admission. The test helper
grants inventory access to just one of two non-operators. Both clients use
protocol 777 and stand two blocks apart. The observer requires both players
to belong to the current region at every command and inventory click. The
unauthorized player must see an unknown command and no window. The viewer
takes three emeralds, then returns the same stack after restart. The test
checks the server inventories, both clients' slot updates and both shutdowns.

This checks a shared region owner only. The observer does not protect a live
inventory shared across owners. Moving targets, remote or offline inventory
edits and cross-world transfers remain untested. The previous 26.4 trial
reported an unsupported server version. This result covers only 26.3.

## OkTreasures 1.0.2-beta on Canvas 26.4.1

Keep this build off the passing list. In isolated trials, four searches failed
to return a location. An observer traced the beach search worker to a Bukkit
main-thread executor callback with no region owner. Across two boots ordinary
chests opened, but all four shipwreck map attempts stalled with the loot tables
intact. No treasure was saved. A fix needs to capture chunk data on its owner,
coordinate shared search state and place the distant chest on its own region.
Retest both the map and the destination chest before claiming success.

Bytecode audit of the pinned build (`ecbd4e7b…31a9`, Hangar) confirms the
mechanism: `management/TreasureLocator` chains `CompletableFuture` stages
through `Bukkit.getScheduler().getMainThreadExecutor(plugin)` and then reads
live chunk state (`Location.getChunk()`) for a *distant* target chunk inside
those callbacks, after fetching chunks with the proper Paper async APIs
(`World.getChunkAtAsyncUrgently`). The intended owner at callback time is
the target chunk's region, which no executor can infer from the callback
alone — the search originates with a player, but completes against a far
chunk, and the intermediate stages also touch live chunk objects from the
common pool. A safe generalized fix would need snapshot semantics for chunk
reads inside legacy main-executor callbacks (capture an immutable chunk
snapshot on its owner, serve reads from it), which is a measured compat
design step, not a routing tweak; silently running such callbacks on the
global region is the ownership bypass this project rejects. Until that
exists, OkTreasures remains excluded rather than adapted per-plugin.

## Vault 1.7.3-b131, LuckPerms 5.5.96 and EssentialsX 2.22.0

This 26.4.1 test uses **original Vault**. The other shop tests that use
VaultUnlocked 2.21.0 cannot establish this result. Supply the extracted
26.4.1 server libraries and the cached LuckPerms dependency directory.
Use Java 25, an accepted EULA and a fresh output path.

```sh
python3 -B dev/compat/check_vault.py "$SERVER" "$MOJANG" "$EULA" \
  "$LIBRARIES" "$LP_LIBS" "$TEMP/vault" "$VAULT" "$ESSENTIALSX" "$LUCKPERMS"
```

The runner pins both legacy JARs under strict admission and builds a test
consumer for a disposable, isolated world. **Keep VaultProbe out of live
plugin directories.** The fixture can change its two test accounts' balances.
It checks the caller's region before every command. Both players are online
non-operators, 8,192 blocks apart. Each acts on their own account.

LuckPerms supplies both permission and chat metadata through Vault. The
fixture uses a positive permission to decide who receives a five-unit bonus.
It checks plain prefix values, deposits and withdrawals using the EssentialsX
Economy provider. After each shutdown, the saved balances must match all
server and client observations. The second boot repeats the transactions
without reapplying the permissions or prefixes. Balances must progress from
0 to 30 to 60 and from 0 to 39 to 78.

EssentialsX logs its unsupported server version on both boots. The verifier
records the error and requires that exact exception to the clean startup
criteria. This test does not cover Vault's fallback providers, formatted chat,
failed withdrawals, offline accounts, simultaneous changes to one account or
payments across owners.

## PlayTimeManager 4.0.0 on Canvas 26.4.1

Supply the reviewed archive (`79ce2992…0a9bc`). It is admitted automatically
by exact fingerprint; set `LAB_AUTO=1` to run this check with no
compatibility config file at all.

```sh
python3 -B dev/compat/check_playtime.py "$CANVAS" "$MOJANG" "$EULA" \
  "$TEMP/playtime" "$PLAYTIMEMANAGER"
```

The join callback is rebound to the joining player's scheduler, quit saves
and the cached leaderboard publish run on the global tick, and the two
leaderboard queries read detached database rows instead of live users. The
offline database load completion also publishes on the global tick. Its
consumers (streak resets, cycle windows, future completion) only read the
detached row, so no region is inferred for them. Two players 8,192 blocks
apart accrue playtime across both boots, and the SQLite rows and journal
survive restart. The unpatched build records zero playtime and denies the
offline-load completions on restart. Lookups that find a live or cached user
still deliver through the stock synchronous task, so an async caller hitting
those two exits remains fail-closed and untested.

## PetTeleport_Improved 1.0.0 on Canvas 26.4.1

Supply the reviewed archive (`ad644349…23801`). The runner builds the
disposable PetLab fixture. The plugin is admitted automatically by exact
fingerprint; set `LAB_AUTO=1` to run with no compatibility config file.
**Keep PetLab out of live plugin directories.**

```sh
python3 -B dev/compat/check_pets.py "$CANVAS" "$MOJANG" "$EULA" \
  "$LIBRARIES" "$TEMP/pets" "$PET_TELEPORT"
```

The stock command and world-change callbacks scan every world and teleport
synchronously. The reviewed build replaces both scans with an index of
loaded tamed, sittable pets. Ownership, sitting state, validity and world
are rechecked on each pet's own thread before an asynchronous teleport, and
the result message is sent on the caller's thread. Canvas also fires
`PlayerChangedWorldEvent` once per player after an async world arrival
(minecraft feature 0024), which the stock world-change listener depends on.
The fixture separates the players by 8,192 blocks with a standing wolf, a
sitting wolf and another player's wolf. Only the caller's standing wolf
crosses, follows through both world changes on both boots, and no ownership
error is logged. Pets in unloaded chunks are not in the index and are not
recalled. The unpatched build logs ownership exceptions on both boots and
the wolf never arrives.

## LibsDisguises 26.12.15 on Canvas 26.4.1

Supply a reviewed archive (`945e69c2…68e5d2` free b1860, `3919e98e…2433ae`
free b1858 or `af746cfa…6b946` premium b1858) and its packetevents dependency.
All are admitted automatically by exact fingerprint with no compatibility
config file. The b1858 builds only name 26.4, so Sugarcane adds 26.4.1 to
their v26_R4 entry in memory, as upstream did in b1860.

```sh
python3 -B dev/compat/check_disguises.py "$CANVAS" "$MOJANG" "$EULA" \
  "$LIBRARIES" "$TEMP/disguises" "$LIBSDISGUISES" "$PACKETEVENTS"
```

These builds ship no `v26_R4_Folia` reflection manager, so stock Folia
startup fails before any disguise values load. The reviewed build loads its
v26_R4 manager instead, with the entity tracker using the ownership-checked
moonrise lookup the missing Folia class provided. The fixture disguises one
player as a cow through the vendor API, has a second player verify the
disguise type, then clears it, on both boots. Packet-level self-view after
long same-world teleports is not covered here.

## Empty block boxes on Canvas 26.4.1

`Block#getBoundingBox()` returns an empty box at 0, 0, 0 for air and other blocks without a shape. Placement plugins pass it to `getNearbyEntities` to ask whether anyone is in the way. Canvas refused that lookup unless the caller owned the region at the world's origin, so some custom blocks could only replace grass and similar plants. The lookup now returns an empty list from any region. A box with any size still needs its owner, and the owner of the origin gets the same answer as before.

```sh
python3 -B dev/compat/check_empty_box.py "$CANVAS" "$MOJANG" "$EULA" "$LIBRARIES" "$TEMP/empty-box"
```

## The locator bar on Canvas 26.4.1

```sh
python3 -B dev/compat/check_locator.py "$CANVAS" "$MOJANG" "$EULA" "$LIBRARIES" "$TEMP/locator"
```

[This check](check_locator.py) compares every dot that a client receives with where the other player really is. It also runs on 26.3 and 26.4: pass that server and the matching Mojang jar. It covers:

- A walk next to the watching player, one out of tracking range, one out of view, one past 332 blocks and one in another region. It also counts the packets: ten blocks next to somebody took 30, and now take 4.
- Sneaking, hiding with a plugin, the game rule, leaving, joining without moving, and an entity with a dot.
- Changing worlds. One player enters the Nether and leaves again after one to three ticks, 40 times, while six runners in other regions there keep sending updates. Before [Canvas #395](https://github.com/CraftCanvasMC/Canvas/pull/395), a runner's dot stayed on the bar in the Overworld within the first ten tries.

A dot of a player nearby may be up to three blocks behind in the packets. The game client then draws it at the player itself, so nothing is late on the screen. A plugin that shows a player as another entity can break that link, and the dot is then up to two blocks off until the player stops.

## Attributes on Canvas 26.4.1

```sh
python3 -B dev/compat/check_attributes.py "$CANVAS" "$MOJANG" "$EULA" "$LIBRARIES" "$TEMP/attributes"
```

Armor that loses durability takes its modifiers off and puts the same ones back on. Minecraft then sends all of them to everyone nearby after every hit. Sugarcane only sends viewers what differs from the last time.

[This check](check_attributes.py) collects what each client was sent about a player and a villager, and compares it with the real values on the server. It covers:

- Ten hits on worn armor. Viewers used to get ten packets and now get none. The player who is hit still gets them all.
- Putting armor on, taking it off, breaking it, and a speed effect that starts and ends.
- A value that changes and changes back before the next update, also when a player starts to see the entity in between. Without its own handling, that player would keep the wrong value.
- A player who joins later.

## Packets encoded once on Canvas 26.4.1

```sh
python3 -B dev/compat/check_shared.py "$CANVAS" "$MOJANG" "$EULA" "$LIBRARIES" "$TEMP/shared"
```

Everything an entity does in a tick is turned into bytes once, and every viewer gets a copy. Before, each viewer's connection did that work again for every packet. Block changes and sounds work the same way. The setting is `networking.encode-shared-packets-once` in `canvas-server.yml`. It is on by default and can be changed while the server runs.

Some packets still go out one by one:

- Everything for players whose packets a plugin looks at, for example with ProtocolLib, PacketEvents or ViaVersion. Those plugins usually look at every player, so a server with one of them [gains less](../crowd/README.md#the-network-2026-12-25).
- Packets with text in them, because plugins can translate it for each player.

[This check](check_shared.py) has three players watch a player, a villager and a minecart for three seconds while they move, fight, ride, change clothes, disappear and come back. One viewer's connection is hooked the way those plugins do it, and one viewer plays in German. After a restart the same happens with the setting off. It expects that:

- The normal and the hooked viewer were sent exactly the same bytes, in the same order.
- The German viewer got the German name and the others the English one. Everything else is the same.
- When a player is hidden and shown again in the middle of a tick, viewers first get what that player did before.

A server without the rules for text and order fails the last two.

With `--packet-plugins` it runs together with real packet plugins. Nobody then gets a copy, and everything else has to stay the same. This passed with compression on, with ViaVersion 5.13.3-SNAPSHOT alone, and with it, ViaBackwards 5.13.2, ProtocolLib and PacketEvents 2.15.2-SNAPSHOT together.

## Slow connections on Canvas 26.4.1

```sh
python3 -B dev/compat/check_shield.py "$CANVAS" "$MOJANG" "$EULA" "$LIBRARIES" "$TEMP/shield"
```

When a player's connection cannot keep up, everything used to wait in the server's memory in order. The player saw an ever older world and timed out in the end. The server now measures how long data waits for each player and sends less to those who are behind:

| Waits for | What changes for this player |
| --- | --- |
| About 0.1 seconds | Chunks wait until there is room for them |
| 0.25 seconds | Entities more than 8 blocks away move every 4 ticks. After each further half second this doubles, up to every 32 ticks, and closer entities then slow down as well. Equipment and the locator bar follow the same rhythm, and arm swings are left out |
| Still 0.25 seconds, half a second later | Sounds and particles from more than 8 blocks away are left out as well |
| 1 second | No moves until it is less |

What was skipped is replaced by the entity's exact position and its latest equipment. Inventories, chat, blocks, health, effects, names, music and everything a plugin sends to one player are never skipped. When the connection recovers, all of this goes back step by step, about 2 seconds each. The setting is `networking.lag-shield` in `canvas-server.yml`. It is on by default. `/sugarcane network` shows who gets fewer updates.

[This check](check_shield.py) has three players watch 100 villagers, some items and a minecart for 17 seconds while they move, change clothes, swap hands, ride and make noise. For half of that time, two of the players can only receive a part of it. One of these two is behind a proxy that takes everything from the server at once. All three work out where everything is, like a game client does. It expects that:

- Wherever a slow player sees something, it really was there at some time, with those items.
- In the end all three know exactly the same, and it is what the server knows.
- Blocks, inventories, names and records arrive complete and in order.
- Data waits less than 3 seconds for the slow player, although the connection breaks down from one moment to the next. All chunks arrive after a long teleport.
- The normal player gets everything at once.

After a restart the same happens with the setting off, and then the data has to pile up. Two servers with a mistake put in on purpose fail: one that continues with ordinary moves before the position was sent, and one that forgets about swapped hands. With `--packet-plugins` it runs together with real packet plugins. This passed with ViaVersion 5.13.3-SNAPSHOT, ViaBackwards 5.13.2, ProtocolLib and PacketEvents 2.15.2-SNAPSHOT together.

What it does not solve:

- **Behind a proxy or a tunnel, and on Windows, it reacts later.** There the server cannot see what is still waiting on the way. It only notices that the player takes more than 1.5 seconds to answer. By then a lot of chunks can already be on their way.
- A connection that is too slow for blocks, chat and inventories alone still times out.
- Changing the setting while the server runs only works fully for players who join afterwards.
- Nobody has looked at this in a real game client yet.

The [crowd fight](../crowd/README.md#slow-connections-2026-12-25) has numbers for 250 and 500 players.

## Chunks compressed by workers on Canvas 26.4.1

```sh
python3 -B dev/compat/check_chunks.py "$CANVAS" "$MOJANG" "$EULA" "$LIBRARIES" "$TEMP/chunks"
```

A chunk takes about 0.14 ms to compress, about as long as everything else a player needs in a tick. A few network threads serve all players, so when some of them flew around or joined, everybody's moves and hits waited. Packets of 8 KB and more, which are nearly always chunks, are now compressed by the server's worker threads:

- Whatever is sent to the same player after a chunk waits for it, so everything arrives in the same order as before.
- A chunk that is sent again without a change is not compressed again. That is common at a spawn, or when many players join at once. Up to 16 MB of finished chunks are kept for 5 minutes.
- When all workers are busy for 10 ms, the network thread does it itself.
- This happens behind everything that plugins put into a connection, so ProtocolLib, PacketEvents and ViaVersion do not notice it.

The setting is `networking.compress-on-workers` in `canvas-server.yml`, on by default. It can be changed while the server runs. **It does nothing where the server does not compress**, which is usual behind Velocity or BungeeCord (`network-compression-threshold=-1`). There the proxy compresses.

[This check](check_chunks.py) has three players travel back and forth between two places, and one of them has a hooked connection. The 18 chunks there have sections with 2 to 500 kinds of blocks, so that every way to store and send a section is used, as well as chests and signs. For 15 seconds, 7 blocks change in each of them in every tick. Every change is sent only once: a player who gets it before the chunk, or gets a chunk that is older than the change, stays wrong. The check applies everything that a player is told, in the same order, and expects that:

- No player hears about a block in a chunk that has not arrived yet.
- In the end all three see exactly the blocks that the server has.
- When nothing changes anymore, chunks are the same bytes as those that the game writes on its own, with the setting on and off.
- After a restart with anti-xray, only diamonds may look like stone, and every diamond inside of stone must.

It passes plain and together with ViaVersion 5.13.3-SNAPSHOT, ViaBackwards 5.13.2, ProtocolLib and PacketEvents 2.15.2-SNAPSHOT (`--packet-plugins`). A server with a mistake put in on purpose, where small packets do not wait for chunks, fails in about 200 places.

The [crowd fight](../crowd/README.md#travelling-players-2026-12-26) has numbers for 100 and 250 players who travel.

## The `/sugarcane` command on Canvas 26.4.1

```sh
python3 -B dev/compat/check_admin.py "$CANVAS" "$MOJANG" "$EULA" "$LIBRARIES" "$TEMP/admin"
```

[This check](check_admin.py) runs the reports and changes settings with two operators in separate regions, then restarts. It covers:

- `status`, `regions`, `network` and `doctor`, with one plugin blocked on purpose and one that is refused an action. The saved report has no player names or coordinates.
- A setting that applies at once, one that waits for a restart, and both after the restart. Comments and the rest of each file stay as they were.
- Refused values: a word where a number belongs, a number out of range, an unknown choice, an unknown file and a secret. The file and the running server stay as they were, and the secret is never printed.
- Two operators who save different settings of the same file at the same moment. Both are kept.
- A player without the permission.
- A loaded barrel keeps its 27 slots when the rows are changed, and has 54 after the restart. `/canvas reload` used to change it at once, with the barrel's items loaded.

The menu is checked by its packets and by running what its buttons send. Nobody has looked at it in the game yet.

## Plugins from the FlameMC list on Canvas 26.4.1

[This check](check_flame.py) runs one plugin at a time with two clients and its default settings, across two boots. The players stand 8,192 blocks apart unless the feature needs them together. A [native probe](FlameProbe.java) reads items, entities and balances on the region that owns them, so a plugin's own success message is never enough.

```sh
python3 -B dev/compat/check_flame.py "$CANVAS" "$MOJANG" "$EULA" "$LIBRARIES" "$TEMP/flame" "$VAULT" PLUGIN.jar [DEPENDENCY.jar ...]
```

Results with background routing and the permission fix. ChatBubbles, osNewbie, BattlePass and CombatLog also pass the same check on plain Paper.

| Plugin | JAR SHA-256 | Result |
| --- | --- | --- |
| Anti-Silverfish-Farm 1.0 | `6620d861…b45d` | Passes. Infested spawns are stopped in both regions and ordinary silverfish stay |
| Badwords 1.0 | `3398c565…8b36` | Passes. A blocked word never reaches the other player, and the list survives a restart |
| ChatBubbles 1.21.0.a.1 | `d6e47782…dcf6` | Passes with DecentHolograms `2.10.3-SNAPSHOT+4c03c4a`. Players need its permissions by default. DecentHolograms `b9cd33a` and `c649eaa` refuse this server |
| osNewbie 1.9.6 | `2090f3ab…1f49` | Passes. Protection blocks attacks and falls, ends on command, and the console can renew it for a player in another region. Give `--cached` a Maven folder with its two libraries |
| PlayerWarps 2.1 (Mamtak) | `eb5963fc…678d` | Passes. Command, menu and search teleports cross regions. Only owners can rename |
| SetModelData 1.0.0 | `843b587a…4a67` | Passes. Operators can set a model and other players are refused |
| BattlePass 1.3.0 (ResistanceCore) | `0d591ae4…50d7` | Passes. Each reward arrives once, with its console command, and stays claimed after a restart. **Do not use it on `a8b462c861` or older**, where players can claim the same reward again |
| CombatLog 1.21 (Nikey) | `355def9e…fb3b` | Passes. Tags, timers, the logout command, broadcast and kill work. On `a8b462c861` the command is refused and the broadcast reaches only the console |
| PlayerAuctions 3.1.0 (MinekartaStudio) | `f9038389…2c2f` | Does not start on 26.4.1. Its command library cannot find an item method, and plain Paper fails the same way |

The script shortens one BattlePass quest and turns on two CombatLog punishments. Everything else stays at its default. This check does not cover other settings, integrations or larger groups of players.

### Eight more, with the December 24 fixes

All eight declare Folia support. Six needed a server change first.

| Plugin | JAR SHA-256 | Result |
| --- | --- | --- |
| HeadDatabase 4.24.0 | `722a9440…3df2` | Passes. Menu, search, taking a head, console gifts and the refusal for other players work. Before, no menu opened. The heads are made up for the test, because the real list is an online download |
| InteractionVisualizer 2026.1.6.0 | `d56186be…6877` | Passes without a server change. Two players see a furnace's display and a distant one does not. After a teleport it appears once the player walks into another chunk. In 1 of 22 boots its furnace timer fired while the plugin was shutting down and logged an error. Nothing was lost, and the check prints a note when it happens |
| InteractiveChat 2026.1.4.0 | `19e8778b…9190` | Passes with ProtocolLib, PlaceholderAPI, VaultUnlocked and LuckPerms. A shared item and inventory open for a player in another region. LuckPerms with its default settings used to halt the server when an operator joined |
| Kingdoms 1.17.28 | `064b1dcd…0b46` | Passes. Creating two kingdoms at once, land protection, building at home and `/k home` across regions work. Before, it disabled itself, on Paper too |
| NotBounties 1.22.38 | `3a025ed2…092e` | Passes with a Vault economy. Each bounty is paid for once and claimed once, also after a restart. Before, it disabled itself, on Paper too. Item payments are untested. **Do not use 1.22.8**, which could take payment without setting a bounty |
| Oraxen 1.222.1 | `6c8ec28e…914e` | Passes without a server change. Item menu, giving, placing a custom block and keeping it after a restart work. Its resource pack was not sent to players |
| UltimateAutoRestart 2026.11 | `dc1b49da…9320` | Passes. The countdown reaches both players and the start script runs once per restart. Before, the restart did nothing |
| UltraCosmetics 3.17-DEV-b3 | `01a08743…42ce` | Passes with LibsDisguises, PacketEvents and VaultUnlocked. A pet follows its owner across regions and worlds, on foot and in the air. A neighbour sees a morph start and end. Other cosmetics are untested |

Plain Paper gives the same UltraCosmetics pet and InteractionVisualizer results. `--cached` takes the folder with the libraries that a plugin downloads. For Kingdoms that is its own `libs` folder, and for InteractiveChat it is the one of LuckPerms.

### Thirty-three that had only been started

These plugins had started and stopped cleanly before, but nobody had played on a server with them. [Their steps and expected results](tryouts.json) are plain text, one list per plugin, and [this check](check_tryout.py) follows them. Two players stand in separate regions, and every expected line has to appear in order, on the first boot and after a restart. Name the plugin, then give its jar and its dependencies.

```sh
python3 -B dev/compat/check_tryout.py "$CANVAS" "$MOJANG" "$EULA" "$LIBRARIES" "$TEMP/tryout" "$VAULT" CoreProtect CoreProtect.jar
```

All 33 pass. Only Oneblock needed a server change. Before it, the second player could not join an island in another region, although nothing went wrong while the server started.

| Plugin | JAR SHA-256 | What works, and what was not tried |
| --- | --- | --- |
| AdvancedEnchantments 9.25.1 | `efded336…bc21` | An enchanted pickaxe smelts the ore it mines and keeps its enchant after a restart. The menus open and a book reaches a player in another region. Enchants that act in combat are untested. |
| ajLeaderboards 2.11.0 | `e4cdc0b0…14c5` | A board ranks two players from different regions and keeps the order after a restart. With PlaceholderAPI and AuraSkills. Signs, heads and other databases are untested. |
| AnarchyExploitFixes 2.7.14 | `2d7924a5…952c` | With one ban list switched on, placed bedrock and barriers disappear from the world and the inventory, also after a reload and a restart. With PacketEvents and NBTAPI. Its other fixes are untested. It checks a player at most every 3 seconds, on Paper too. |
| AuraMobs 2.3.0 | `94ee60d0…3846` | Mobs in two regions get levels, more health and a name that follows damage. Levels survive a restart. With AuraSkills. Bosses and per-world settings are untested. |
| AxSellwands 1.18.0 | `ae4af499…c563` | Tested on **26.4**, because the plugin does not support 26.4.1. Two players sell a chest in two regions at once, are paid the right amounts and the chests are empty, also after a restart. With VaultUnlocked. Limits, multipliers and other price sources are untested. |
| ChatCop 1.1.0 | `f2f3d76b…79dd` | Mutes hold and end, swearing is censored, shouting is blocked and a warning arrives. Slow mode and the chat lock are untested. |
| Chunky 1.5.120 | `9a389d6f…1b4a` | Generates an area, pauses, continues after a restart and cancels. Only on a flat test world. |
| CommandWhitelist 2.13.1 | `2dd0cf43…f67f` | Hides commands, and a command added to the list works at once and after a restart. |
| CoreProtect 25.0 | `201ce689…aa32` | Lookup, rollback and restore change only the blocks of the chosen player, also after a restart. Status and the inspector answer. Containers, large rollbacks and MySQL are untested. |
| CraftEngine 26.11 | `fe8d4cb4…ae6b` | Custom blocks, tinted glass and a bench can be placed and broken in two regions, and are still there after a restart. Both players receive its resource pack when they join after a restart. `/ce item give` and `/ce item browser` fail, on Paper too. |
| CrazyCrates 26.1.2-e78bd6c | `19412c4f…cc76` | Opening with a physical key at a crate, with a virtual key and by force all pay out. Two players in two regions. `forceopen` for a player in another region is refused. |
| CrazyVouchers 6.0.2 | `c08ef593…528e` | A voucher given across regions pays out once and the items survive a restart. Use 6.0.2 or newer. 3.6.4 does not work on 26.4.1, on Paper either. |
| DeluxeTags 1.10.1-Release | `c622bfa8…a285` | Menu, choosing a tag and the placeholder work, and the tag survives a restart. With PlaceholderAPI. |
| EternalCombat 2.6.0-SNAPSHOT+3 | `b4265676…415e` | A hit tags both players, commands are blocked, an operator can end a fight, and leaving in combat kills. With PacketEvents. The knockback border and pearl settings are untested. |
| EvenMoreFish 2.6.0 | `380ccb78…151b` | Fish given across regions can be sold in the shop and with a command, and a contest starts and ends for everyone. With VaultUnlocked. Catching a fish with a rod is untested. |
| ExtendedHorizons 4.0.5 | `ca7ba9da…e67e` | A player with a longer view distance receives chunks around a distant player that the server alone does not send. Also after a restart. With MapacheeeLib. Bedrock players and permission limits are untested. |
| GSit 3.9.0 | `6e27c862…6799` | Sitting, lying and standing up again work, a seat goes away when its player leaves or teleports to another region. Sitting on other players is untested. |
| HeadsAnywhere 1.3 | `9458967b…cade` | The placeholder draws a player's head from a picture service. With PlaceholderAPI. The picture service was a stand-in. |
| ImageFrame 2026.1.7.0 | `5cb6569a…be21` | A picture from a web address becomes a map, other players are refused, and it survives a restart. The picture itself was not looked at. |
| Jobs 5.2.6.7 | `21dfc80e…3b3f` | Two players join a job, dig in two regions and are paid the right amounts. Levels survive a restart. With CMILib and VaultUnlocked. |
| JustRTP 3.8.4 | `243ae2a3…a489` | Random teleports for yourself and for a player in another region arrive on the ground, also after a restart. Zones, costs and queues are untested. |
| LagFixer 1.7.2 [folia build] | `cdc78970…caa9` | Menu and monitor open, and a cleanup removes items in both regions. Its other modules are untested. Items younger than 10 seconds stay, by default. |
| Lootin 14.0.2 | `1d1d6ec5…70f5` | Two players find their own loot in the same chest, and what one took stays gone after a restart. |
| Oneblock 1.6.3 | `6f6f45b1…db7d` | Two players create islands 100 and 1,000 blocks apart, mine, invite, reset, visit, leave and clear, also after a restart. With LuckPerms. **Needs the December 25 server change.** Clearing is refused when islands are thousands of blocks apart. |
| PlugManX 3.0.2 | `2879b177…9909` | Listing, looking up and stopping a plugin work. Starting a stopped plugin again fails, on Paper too. |
| ProtectionStones 2.10.6 | `dbe4dabe…1ade` | A stone protects its land from a stranger, a member may dig, home teleports across regions, and all of it holds after a restart. With WorldEdit, WorldGuard and VaultUnlocked. `/ps view` shows no border, because its particles are larger than Paper allows. |
| ProtocolLib 5.5.0-SNAPSHOT | `aa35fddd…ce5c` | Listeners see what is sent to and received from a player in another region, and can be removed. |
| QuickShop-Hikari 6.3.0.5 | `71426669…4294` | A chest shop is created in chat, sells the right number once and moves the money once, also after a restart. With VaultUnlocked. Displays, buying shops and MySQL are untested. |
| SkinsRestorer 15.12.7 | `d0e39d8b…ccc3` | A skin set by its player or by an operator reaches both players at once and after a restart. Fetching skins from Mojang is untested, because the test server has no network. |
| TAB 6.2.2-SNAPSHOT | `01e1b324…956b` | Prefixes in the player list and above heads reach both players, survive a rejoin and a restart, and follow a reload. With LuckPerms. Scoreboard, boss bar and proxies are untested. |
| TotemCooldown 1.0 | `c034c95d…ed6d` | The first totem saves a player and a second one right after it does not. |
| VotingPlugin 7.1.1 | `e2120aec…8a06` | A vote reaches both players and pays points, menus open, and points survive a restart. With VaultUnlocked. Real votes over the network are untested. |
| WorldGuard 7.0.19+2400-f395a16 | `396df065…ca03` | A stranger cannot dig in a region, the owner and a member can, and flags and members survive a restart. With WorldEdit. |

Add `--stock` to run the same steps on plain Paper. That is how the problems marked "on Paper too" were found. `--cached` takes a folder that is copied over the new server folder, for libraries that a plugin would download. The client accepts resource packs like the game does. CraftEngine makes players wait for that answer after a restart.

## PlaceholderAPI 2.12.3 on Canvas 26.4.1

```sh
python3 -B dev/compat/check_papi.py "$CANVAS" "$MOJANG" "$EULA" \
  "$LIBRARIES" "$TEMP/papi" "$PLACEHOLDERAPI"
```

The pinned JAR (`fde03259…a437`) starts cleanly on both boots with its own
supported offline settings (`check_updates`, `cloud_enabled` and
`detect_malicious_expansions` set to false in the seeded config; the JAR is
digest-checked unmodified). Earlier "Errors" classifications were solely
the anti-malware hash-list download failing in network isolation, which is
inconclusive for region threading. A test-only expansion
([PapiProbe.java](PapiProbe.java)) is resolved by two players 8,192 blocks
apart for themselves and each other on both boots, with zero plugin
errors. eCloud downloads and third-party expansions beyond the probe are
outside this sample; combined trials (DeluxeMenus, BetterTeams,
skript-placeholders) already exercised those plugins' own expansions
through PlaceholderAPI with players.

## HeadDatabase 4.24.0 — blocked by network isolation only

**Update 2026-12-24.** The plugin also reads heads from a `local.database` file,
so it can start offline. Its menus did not open on Canvas, which is now fixed.
See [the player check](#eight-more-with-the-december-24-fixes).

In the isolated lab the plugin disables itself after its database download
fails (`failed-or-disabled` on both boots, trial `current-supplied-run`).
That is an isolation artifact, not a threading result: the pinned JAR
(`722a9440…3df2`, native Folia declaration) booted once *with* network on
the patch-0025 fork JAR loaded 94,637 heads and 18 featured tags cleanly
one second after `Done`, with only an economy-absent warning. The head
database is fetched into memory on every enable — no on-disk cache exists
to seed (the data folder holds only config and language files) — so an
offline lifecycle pass is impossible by construction. Disposition:
compatible-by-evidence online; GUI browsing, category purchases with an
economy present, and per-viewer behavior remain untested with players.
Do not count the isolated disablement against region threading.

## Kingdoms 1.17.10-BETA — blocked upstream (XSeries generation)

**Update 2026-12-24.** Kingdoms 1.17.28 works. See
[the player check](#eight-more-with-the-december-24-fixes).

Keep off the passing list. With dependencies cached, Kingdoms disables
itself on both boots: its shaded XSeries derives the NMS package version
from the old versioned CraftBukkit package name, which no longer exists on
Mojang-mapped 26.x servers, so version detection yields null and it looks
up `net.minecraft.server.null.ServerPlayer` / `EntityPlayer` before giving
up. This is an upstream XSeries/Kingdoms generation gap (that XSeries
line's supported range ends at the 1.21 generation), not a region-threading
failure: it reproduces before any world access, and Kingdoms' deep NMS
usage (turrets, invasions) would need real 26.x mappings behind the
detection fix. Sugarcane will not fake versioned CraftBukkit packages or
NMS class names to get past detection. Disposition: blocked on an upstream
Kingdoms build with current XSeries; the premium trial JAR is no longer on
disk locally, so retesting also needs it re-supplied.

## FancyHolograms and FancyNpcs versions

FlameMC's requested exact builds (FancyHolograms 2.11.0+193, FancyNpcs
2.11.0) refuse the server version and self-disable on both 26.3 and
26.4.1 — their own upstream supported-version gate predates 26.x, so no
Sugarcane change is appropriate and no gate will be bypassed. The
supported line works: 2.12.x passed two boots earlier, and the current
2.13.0 pair (Modrinth, `2a2f72bd…5e99` / `37625a64…c18e`, both listing
26.4.1) starts cleanly with zero plugin errors on both boots under
`boot.py --region` on the patch-0025 fork JAR (only offline
update-check noise in the isolated namespace). Player-level hologram
and NPC behavior (creation, per-viewer visibility across regions,
interaction) remains untested and is the open item for this pair.
