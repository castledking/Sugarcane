# Underground visibility

Sugarcane can withhold hidden rooms, structure blocks, block entity data and tracked entities from individual players. The real world, inventories, redstone and world saves stay intact. These features are opt-in. Start with one test world and use a full server restart after changing the settings.

## Enable the full mask in the Overworld

Merge these keys into the **Overworld's** `paper-world.yml`. The same settings in `config/paper-world-defaults.yml` apply to other dimensions too. Avoid enabling full underground replacement in void worlds or open dimensions without tuning the ceiling.

```yaml
anticheat:
  anti-xray:
    enabled: true
    engine-mode: 1
    max-block-height: 64
sugarcane:
  visibility:
    hide-ores: true
    hide-entities: true
    hide-block-entities: true
    hide-structures: true
    hide-underground: true
    hide-underground-effects: true
    underground-max-height: 48
    underground-range: 32
    underground-checks-per-tick: 4096
    ore-range: 64
    ore-checks-per-tick: 256
    additional-hidden-blocks: []
```

The sample enables every feature. On a fresh installation all five main switches are **off**. `hide-underground-effects` defaults to true and only applies with `hide-underground`. The other values above are the defaults.

## What each option protects

* **Full underground mask** — `hide-underground` sends covered sections as single-value stone or deepslate palettes in the Overworld. This includes rooms, air, liquids, floors, walls, lighting and all blocks, even ones outside the selective lists. The corresponding filler in other dimensions follows Paper. The initial packet omits block entity tags and underground light arrays. Sugarcane reveals visible cells, the first wall, sanitized block entity data and individual light values to each viewer. When the view closes it restores cover. It never edits a saved chunk.
* **Structures and bases** — `hide-structures` selectively covers building materials and workstations, including planks, logs, wood, stairs, doors, bookshelves, crafting and enchanting tables, furnaces, redstone components, dispensers, beds, glass, concrete, wool, storage, mossy cobblestone, spawners, trial spawners, vaults, worked tuff and copper. It includes block entity protection. This applies to the blocks wherever placed, without needing a structure registration or a plugin.
* **Block entities** — `hide-block-entities` can be used on its own. It covers block states, initial tags, oversized-chunk overflow packets and subsequent updates for chests, shulkers, signs, hoppers, spawners and other block entities. When visible, clients get the current display data after the real block state.
* **Ores** — `hide-ores` extends Paper's mode 1 to exposed ore, raw metal blocks and ancient debris in Paper's `hidden-blocks` list.
* **Extra materials** — `additional-hidden-blocks` adds specific block IDs, for example `[amethyst_block, polished_basalt]`. Adding a block entity also enables block entity protection. Use the full mask to conceal air pockets and room outlines.
* **Tracked entities** — `hide-entities` works independently of Anti-Xray. It filters players, other living entities, dropped items, hanging entities such as item frames, and storage minecarts before pairing. Spectators, glowing targets, passenger stacks and camera targets retain normal tracking. Plugin vanish rules still apply.
* **Effects** — in the fully covered area Sugarcane filters block events, breaking progress and local level events. `hide-underground-effects` also suppresses occluded positional particles and sounds in the blocks and records categories. Turning this off preserves those sound and particle cues for normal gameplay.

## Heights, costs and limits

Block filtering requires Paper Anti-Xray mode 1 and respects its configured bypass. Modes 2 and 3 retain Paper's decoys. The two ceilings are **exclusive** and rounded down to 16-block section boundaries. With the example above, the full mask covers Y below 48. Selective protection continues from Y 48 through 63. For higher bases, raise both ceilings as needed. Keep the full mask below open terrain and the waterline to avoid apparent stone at the reveal distance.

The full mask walks out from the viewer through visible cells, or into holes in the top plane from above. It uses an 8–48 block range and a separate 256–16,384 cell budget per player per tick. Selective masking shares the 8–128 block ore range and 1–4,096 checks per player per tick. New placements and already visible blocks get priority when the view changes. Tracking and light updates add work outside these budgets. Check tick times and bandwidth on representative caves, busy farms and teleports before enabling this server-wide.

While the player is below the ceiling, the underground scan keeps a 64 × 16 × 64 grid of one-byte cell states around the eye. This costs 64 KiB per active underground viewer. It clears the grid each tick, even when continuing a scan. No viewer shares their visibility state. Chunk references last only for one synchronous walk on the owning thread.

A cell is visible without a ray when every intervening block in the box between the eye and the cell is known to be transparent. A solid target can be seen but never extends this box. For other targets the scan follows the same center and corner rays back toward the eye. A wall stops the ray, and a proven clear box finishes it. Unknown cells, close edge or corner crossings and samples outside the grid use the original forward ray. The grid size does not limit the configured range or the number of cells checked.

The mask is a visibility approximation. It samples the center and corners from the player's eye. Closed doors and trapdoors are treated as opaque. Glass and most partial blocks allow sight. Narrow openings, third-person cameras, large spaces and fast movement can produce visual differences or delayed updates. A client can remember previously seen blocks. Surface changes, biomes, heightmaps, map data, other sounds, locator information and custom plugin packets can still provide clues. This is not a guarantee of an undetectable base.

## Regression checks

1. Put players on opposite sides of a sealed underground wall. Include visible controls outside, furnishings inside, signs, containers, a light source, a spawner, a vault, exposed ore and buried ore.
2. Check initial section palettes, block entity tags and light data. The outside client should see its controls and solid cover throughout the hidden room. The inside client should see the visible furnishings and no buried ore.
3. Update the sign, change one block and place several more. Test a block sound and particles. With the full mask enabled only the inside player should get these changes.
4. Open the wall, close it, replace it with glass, then reseal it. Check closed doors, chunk boundaries, a shaft through the ceiling, negative Y, swapping sides and returning after chunk unload.
5. With only selective protection, verify listed blocks and block entities are covered while natural caves, air and light remain visible.
