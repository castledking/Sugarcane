# Sugarcane on Canvas 26.4.1 · changes since the build 16 candidates

No download has been published for these changes. Keep using a disposable world and a backup.

## Fixed

- **Plugins that use a command framework.** Tasks started from their commands used to be refused with "missing owner". Commands added straight to the command map now follow whoever ran them, like commands declared in `plugin.yml`. This covers players, the console, RCON, forwarded commands and nested commands. A task stops when its player leaves, and it follows the player through teleports. ([8f277a97bf](https://github.com/castledking/Sugarcane/commit/8f277a97bf))
- **ResourcePackManager 2.4.6.** It never finished starting on Canvas. The reviewed jar now starts, builds its pack and sends it to players. ([19715e5d9f](https://github.com/castledking/Sugarcane/commit/19715e5d9f))
- **LibsDisguises 26.12.15 build 1858**, free and premium. Both now load on 26.4.1. Before, they only accepted 26.4. ([e03fe28e8f](https://github.com/castledking/Sugarcane/commit/e03fe28e8f))
- **Custom blocks that could only replace grass.** Placement plugins ask whether an entity stands in the way. For air, Canvas refused that question, so the block was not placed. It now answers that nothing is there. ([a8b462c861](https://github.com/castledking/Sugarcane/commit/a8b462c861))
- **Background results.** A plugin that loads data in the background and then changes the game now gets back to the player or block that asked. Unknown owners stay refused, and the message says why. ([f7a706ff92](https://github.com/castledking/Sugarcane/commit/f7a706ff92))
- **Commands a plugin runs for the console or another player.** They now move to the right thread instead of failing. This fixes BattlePass 1.3.0, where a refused console reward let players claim the same reward again and again, and the logout command of CombatLog 1.21. ([89a7414ae7](https://github.com/castledking/Sugarcane/commit/89a7414ae7))
- **`Bukkit.broadcast` and `broadcastMessage`.** They reached only the console. Players receive them again, as on Paper. ([82456897ef](https://github.com/castledking/Sugarcane/commit/82456897ef))

## ResourcePackManager 2.4.6 limits

Player-tested with two clients on join, rejoin, reload, a failed download and a restart, using the plugin's own web server.

- Its changelog notice is off. It would edit data that player regions also edit. The console says so once per start or reload, and packs are not affected. Any other refusal still prints its full details.
- Its built-in updater and plugin hot swaps stay refused.
- External hosting, Geyser and integrations with other plugins are untested.
- 2.4.15 and 2.4.16 are not covered. Each needs its own review of the original jar.

## Known problems

- Older builds, including `a8b462c861`, still have the BattlePass and broadcast problems above. Do not use BattlePass 1.3.0 on them.
- A background worker that serves several players returns every result to the player who started it. The server refuses the access if that is the wrong one.
- PlayerAuctions 3.1.0 (MinekartaStudio) does not start on 26.4.1, on Paper either.

## Checks

The unit tests and the command, scheduler, menu, ResourcePackManager, LibsDisguises, block-box and FastAsyncWorldEdit checks passed. Nine more plugins from the FlameMC list were played with two clients, and eight passed. See the [results](../../dev/compat/README.md#plugins-from-the-flamemc-list-on-canvas-2641).

BetterTeams and Multiverse-Core were not tested again, because their verified jars were not available. Their earlier results come from older builds, so problems caused by these changes are not ruled out.
