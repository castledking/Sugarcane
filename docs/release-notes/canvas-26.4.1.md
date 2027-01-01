# Sugarcane on Canvas 26.4.1 · build 17

[Download the Canvas test build](https://castled.codes/sugarcane/downloads#canvas) and test a copy of your world. Keep a backup and review the [known problems](#known-problems) before upgrading. Use the Paper edition for production.

## Changes in build 17

- [Underground visibility](../visibility.md) can hide ores, block entities, structures, rooms, entities, lighting and selected effects. The filters are opt-in. Set the world height, range and per-tick budgets before enabling them. The scan uses 64 KiB of scratch space per active underground viewer.
- In the [underground benchmark](https://castled.codes/sugarcane/benchmarks#visibility), enabling the same options in two development builds took 54.83 ms per tick before optimization and 27.37 ms afterward. All 80 bots shared a region. These figures compare the scans in this workload. Capacity varies with the world and plugins.
- The packet encoder now accounts for ProtocolLib 5.5.0 and PacketEvents 2.15.2 listeners. It can combine small packets into a single write after the listeners finish.
- [SugarCarpet](../../sugarcarpet/README.md) is bundled. Its gameplay rules start disabled. A standalone installation takes precedence.

The release candidate passed the server tests and an 18-stage check with two Minecraft clients. The inside player saw the room contents. The player outside the sealed wall saw none of the 57 test blocks. The plugin results below are from build 16.

## Build 16 history

These changes cover the work after the local candidates from 2026-12-20.

## Fixed

- **Plugins that use a command framework.** Tasks started from their commands used to be refused with "missing owner". Commands added straight to the command map now follow whoever ran them, like commands declared in `plugin.yml`. This covers players, the console, RCON, forwarded commands and nested commands. A task stops when its player leaves, and it follows the player through teleports. ([8f277a97bf](https://github.com/castledking/Sugarcane/commit/8f277a97bf))
- **ResourcePackManager 2.4.6.** It never finished starting on Canvas. The reviewed jar now starts, builds its pack and sends it to players. ([19715e5d9f](https://github.com/castledking/Sugarcane/commit/19715e5d9f))
- **LibsDisguises 26.12.15 build 1858**, free and premium. Both now load on 26.4.1. Before, they only accepted 26.4. ([e03fe28e8f](https://github.com/castledking/Sugarcane/commit/e03fe28e8f))
- **Custom blocks that could only replace grass.** Placement plugins ask whether an entity stands in the way. For air, Canvas refused that question, so the block was not placed. It now answers that nothing is there. ([a8b462c861](https://github.com/castledking/Sugarcane/commit/a8b462c861))
- **Background results.** A plugin that loads data in the background and then changes the game now gets back to the player or block that asked. Unknown owners stay refused, and the message says why. ([f7a706ff92](https://github.com/castledking/Sugarcane/commit/f7a706ff92))
- **Commands a plugin runs for the console or another player.** They now move to the right thread instead of failing. This fixes BattlePass 1.3.0, where a refused console reward let players claim the same reward again and again, and the logout command of CombatLog 1.21. ([89a7414ae7](https://github.com/castledking/Sugarcane/commit/89a7414ae7))
- **`Bukkit.broadcast` and `broadcastMessage`.** They reached only the console. Players receive them again, as on Paper. ([82456897ef](https://github.com/castledking/Sugarcane/commit/82456897ef))
- **Operators joining with LuckPerms.** With its default settings, LuckPerms adds commands that Canvas could not send, and the whole server stopped as soon as an operator joined. The commands are now sent. If a plugin adds something that cannot be sent, the console says so and the server keeps running. ([03d8ae740e](https://github.com/castledking/Sugarcane/commit/03d8ae740e))
- **`/restart`.** It works again, also for plugins such as UltimateAutoRestart. It saves and stops like `/stop`, then runs your start script. ([2a43160f02](https://github.com/castledking/Sugarcane/commit/2a43160f02))
- **NotBounties 1.22.38 and Kingdoms 1.17.28.** Both need a Spigot config that Paper removed in 26.4, so they also fail on Paper. The reviewed jars now start. ([d6df715800](https://github.com/castledking/Sugarcane/commit/d6df715800))
- **HeadDatabase 4.24.0.** Its menus open again. ([9e1c852335](https://github.com/castledking/Sugarcane/commit/9e1c852335))
- **UltraCosmetics 3.17-DEV-b3 pets.** They stayed behind or stopped following after a long teleport. They now arrive with their owner. ([b75184019c](https://github.com/castledking/Sugarcane/commit/b75184019c))
- **Disappearing ghasts.** A ghast vanished when a plugin sent it towards another region. ([faf8efe1f5](https://github.com/castledking/Sugarcane/commit/faf8efe1f5))
- **AdvancedBan 2.3.0 console bans.** The ban was saved, but a player who was online stayed online. The reviewed jar now kicks them at once. Bans issued by a player already worked. ([39c7cc535a](https://github.com/castledking/Sugarcane/commit/39c7cc535a))
- **Oneblock 1.6.3.** Islands in different regions failed. Creating, mining, inviting, visiting, resetting, clearing and leaving now work for two players at once, also after a restart. If islands are spaced so widely that clearing one would reach into another region, it is refused with the spacing to set. ([0a93df8e87](https://github.com/castledking/Sugarcane/commit/0a93df8e87))
- **`/canvas reload`.** It changed the size of barrels and ender chests that were already loaded. Those sizes and the keepalive mode now wait for the next start, and a file with a bad value no longer replaces the running settings. ([c16d12e18a](https://github.com/castledking/Sugarcane/commit/c16d12e18a))
- **Low TPS in crowds.** The locator bar sent every step of every player to everyone three times. With 250 players fighting in one place the server ran at 12 TPS, and with 500 it stalled. It now sends the bar once per tick and skips what the game client works out by itself. The same 250 players run at 20 TPS, and every dot still points at its player. ([62c0a2c208](https://github.com/castledking/Sugarcane/commit/62c0a2c208), [test](../../dev/crowd/README.md))
- **Repeated attribute packets in fights.** Every hit on armor sent all armor attributes to everyone nearby again, although nothing had changed. With 250 players fighting in one place that was more than a quarter of the traffic. Viewers now only get what changed. ([2f9c4afd29](https://github.com/castledking/Sugarcane/commit/2f9c4afd29), [check](../../dev/compat/README.md#attributes-on-canvas-2641))
- **Players timing out in crowds.** Every packet about an entity was encoded again for each player who could see it. It is now encoded once and copied. With 500 players fighting in one place, nobody loses the connection anymore, the server runs at about 14 TPS instead of 9.5, and the network threads use 1 core instead of 3.4. With a plugin that looks at every packet, such as ProtocolLib, PacketEvents or ViaVersion, packets are still encoded for each player. The server then gains less, about 10 TPS instead of 8. ([878a6a9600](https://github.com/castledking/Sugarcane/commit/878a6a9600), [check](../../dev/compat/README.md#packets-encoded-once-on-canvas-2641), [test](../../dev/crowd/README.md#the-network-2026-12-25))
- **Slow connections that ended in a timeout.** When a player's connection could not keep up, everything waited in the server's memory. The player saw an ever older world and timed out. That player now gets fewer moves, sounds and particles, and chunks only as fast as they fit. Blocks, chat, inventories and health are never left out, and everything goes back to normal when the connection recovers. In a fight with 250 players, those with only 400 kbit/s stay connected at about 0.3 seconds of delay instead of all timing out. With plugins that look at every packet, 500 players in one place no longer time out either. Behind a proxy it reacts later. The setting is `networking.lag-shield` in `canvas-server.yml`, on by default. ([c8bdc84474](https://github.com/castledking/Sugarcane/commit/c8bdc84474), [check](../../dev/compat/README.md#slow-connections-on-canvas-2641), [test](../../dev/crowd/README.md#slow-connections-2026-12-25))
- **Lag for everyone while some players travel.** The few network threads also had to compress every chunk, so when many players flew around or joined, everybody's moves and hits waited. Chunks are now compressed by the server's worker threads, and a chunk that is sent again without a change is not compressed again. With 250 players flying around on a busy CPU, the ping falls from about 190 ms to 0 and players see each other move five times as often. On an idle machine the server uses a third less CPU. If the region itself is at its limit, TPS can go down a little, because it no longer has to leave out moves: 17 instead of 20 in that test. Behind a proxy this makes no difference, because the proxy usually compresses. The setting is `networking.compress-on-workers` in `canvas-server.yml`, on by default. ([b372137a46](https://github.com/castledking/Sugarcane/commit/b372137a46), [check](../../dev/compat/README.md#chunks-compressed-by-workers-on-canvas-2641), [test](../../dev/crowd/README.md#travelling-players-2026-12-26))
- **Locator bar dots that stayed behind.** After a quick trip to another world, a dot could stay on the bar until the player reconnected. Fixed by DemonDucky in [Canvas #395](https://github.com/CraftCanvasMC/Canvas/pull/395). ([b282ecae35](https://github.com/castledking/Sugarcane/commit/b282ecae35))
- **Old clients kicked right after joining.** With ViaVersion and ViaBackwards, players on versions before 1.20.2 could be disconnected with "Timed out" in the first second. Their answer to a keep-alive crossed the end of the configuration phase, and the server did not know it anymore. It now accepts it. ([3f1c38b527](https://github.com/castledking/Sugarcane/commit/3f1c38b527))

## Updated: Canvas and Paper

Build 16 contains [Canvas 080f5ae84a](https://github.com/CraftCanvasMC/Canvas/commits/080f5ae84a) and [Paper 2f41c8a759](https://github.com/PaperMC/Paper/commits/2f41c8a759), which is now on the beta channel.

- Canvas has its own profiler. `/profiler start all` and `/profiler stop` write a report into the `profiles` folder. It replaces the bundled spark, so there is no `/spark` command on this edition anymore.
- Players with oversized items are not disconnected anymore, and Paper added limits against crafted items and packets.
- Compression and encryption use Paper's new native library.
- The regions keep ticking during `/save-all flush` ([Canvas #384](https://github.com/CraftCanvasMC/Canvas/issues/384)), and the version check works on 26.4.1 again ([Canvas #394](https://github.com/CraftCanvasMC/Canvas/issues/394)).

## New: `/sugarcane`

- `status`, `regions` and `network` show how the server is doing: the busiest regions, and how much data still waits for each player.
- `doctor` lists plugins that did not load and plugin actions that were refused, with the reason. `doctor export` writes a report without player names or coordinates that you can share.
- `find`, `get`, `set` and `reload` change the settings in `canvas-server.yml`, `canvas-worlds.yml`, `paper-global.yml` and `paper-world-defaults.yml` while the server runs. A bad value changes nothing, comments stay, and secrets are never shown. Settings that are only read at startup say so.
- `menu` shows the same settings in the game.

Operators can use it. Other players need `sugarcane.command.<part>`, for example `sugarcane.command.doctor`. Lists and per-world files still have to be edited by hand. ([d0bdf80533](https://github.com/castledking/Sugarcane/commit/d0bdf80533))

## ResourcePackManager 2.4.6 limits

Player-tested with two clients on join, rejoin, reload, a failed download and a restart, using the plugin's own web server.

- Its changelog notice is off. It would edit data that player regions also edit. The console says so once per start or reload, and packs are not affected. Any other refusal still prints its full details.
- Its built-in updater and plugin hot swaps stay refused.
- External hosting, Geyser and integrations with other plugins are untested.
- 2.4.15 and 2.4.16 are not covered. Each needs its own review of the original jar.

## Known problems

- Older builds, including `a8b462c861`, still have the BattlePass and broadcast problems above. Do not use BattlePass 1.3.0 on them.
- Builds from `883b84110f` to `f33d564d1f` have the AdvancedBan problem above. There, kick the player as well when you ban from the console.
- A background worker that serves several players returns every result to the player who started it. The server refuses the access if that is the wrong one.
- PlayerAuctions 3.1.0 (MinekartaStudio) does not start on 26.4.1, on Paper either.
- Canvas does not call `PlayerTeleportEvent` for most teleports, including `/tp`. Plugins that wait for it may react late or not at all. For example, InteractionVisualizer shows its displays only after the player walks into another chunk.
- Mobs lose behaviour that a plugin added when they move between regions.
- A plugin may only save a world from a global task. When it calls `World#save` from a player's command, for example, the call is refused.

## Checks

The build 16 jar passed all of these checks again. That includes 48 of the plugins below, each played with two clients. It also opened a 26.3 world, and none of 210 joins with old clients through ViaVersion and ViaBackwards ended in a kick.

The unit tests and the command, scheduler, menu, ResourcePackManager, LibsDisguises, block-box, locator bar and FastAsyncWorldEdit checks passed. Seventeen more plugins from the FlameMC list were played with two clients, and all but PlayerAuctions passed. See the [results](../../dev/compat/README.md#plugins-from-the-flamemc-list-on-canvas-2641).

Another 33 plugins that had only been started before were played with two clients, before and after a restart. All 33 passed: 32 on 26.4.1, and AxSellwands on 26.4 because it does not support 26.4.1. Each has [its own limits](../../dev/compat/README.md#thirty-three-that-had-only-been-started).

BetterTeams and Multiverse-Core were not tested again, because their verified jars were not available. Their earlier results come from older builds, so problems caused by these changes are not ruled out.
