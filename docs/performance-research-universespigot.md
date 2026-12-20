# External performance research notes (unverified)

Saved 2026-12-20 from user-supplied research. UniverseSpigot is closed-source;
every claim below is a lead to audit against code, not evidence. Sugarcane's
direction: optimize Mojang/Paper code directly and preserve vanilla behavior,
rather than throttling or disabling mechanics.

## UniverseSpigot reported optimization areas

High vanilla-preservation potential: optimized rail calculations, optimized
block entity operations, compact chunk palettes, world time packet reuse,
optimized Bukkit visibility API, datapack optimization, asynchronous data
saving, optimized container loading.

Conditional (evaluate carefully): asynchronous entity tracking, asynchronous
chunk sending (reportedly removed in a newer version after chunk sending was
optimized directly), asynchronous mob spawning, asynchronous pathfinding,
hopper optimization, asynchronous inventory updates, multithreaded world
ticking.

Low (behavior-changing; deprioritize): dynamic brain throttling, reduced
entity water checks, reduced line-of-sight checks.

Config options reportedly exposed: rail optimization, block entity
optimization, `disableActivationRange`, `optimiseBlockEntities`,
`compactPalettes`.

## Candidate investigations for Sugarcane

1. Rail logic: cache connectivity/adjacent states and powered propagation;
   invalidate on neighbor changes. Preserve momentum, detector timing,
   propagation and redstone update order.
2. Entity activation ranges: instead of Spigot-style inactivity throttling,
   make normal ticking cheaper so vanilla simulation-distance behavior can
   stand alone (iron farms, mob switches, breeders, portal machinery).
3. Block entity specialization: per-type fast paths (furnace recipe cache,
   hopper inventory availability, brewing stand combinations, beacon pyramid
   validation, campfire recipes, spawner nearby-entity queries, chiseled
   bookshelf, crafter recipe/slots). Cheaper ticks, not skipped ticks.
4. Compact chunk palettes: single-value fast paths, deduplication, resizing,
   serialization buffers, biome storage, chunk packet allocation.
5. Bukkit visibility API: efficient player visibility sets, incremental
   updates, fewer player-pair checks (TAB, Citizens, vanish, Allium).

## Other projects to mine (check licences first)

Fabric Carpet (technical mechanics/testing), Lithium (behavior-preserving
patches), Alternate Current (redstone algorithms; update-order differences),
ScalableLux (lighting), VMP (player scalability), Noisium (worldgen),
FerriteCore (memory), Leaves (technical Minecraft restoration on Paper —
particularly relevant), Gale (targeted optimizations), Luminol (regionized
patches), Leaf (async searches, command packets, data saving, collisions),
C2ME (concurrent chunk algorithms complementing Moonrise).

## Vanilla Preservation Audit (proposed, 0/25)

Redstone: zero-tick behavior, piston update order, observer timing,
quasi-connectivity, dust update order, rail propagation.
Entities: vanilla activation, villager schedules, spawning/despawning, mob
caps and switches, portal transportation, projectile physics.
Technical mechanics: TNT duplication, falling block duplication, update
suppression, bedrock breaking, explosion processing, hopper transfer timing.
World simulation: portal chunk loaders, chunk ticket expiration, random tick
distribution, scheduled block ticks, block event ordering, fluid timing,
cross-region redstone behavior.

## Patch classification proposal

Classify every performance patch as Transparent (no observable gameplay
change), Conditional (preserves behavior under documented conditions),
Behavior-changing (optional trade-off), or Restorative (reverses an upstream
deviation from vanilla). Long-term idea: a strict vanilla parity mode backed
by automated tests against the Mojang server, and performance profiles
(Vanilla / Balanced / Aggressive).
