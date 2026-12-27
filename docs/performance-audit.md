# Sugarcane performance audit (canvas/26.4.1)

Status as of commit `e14dacfefe` plus this change (2026-12-20). This inventory separates what
is verified in tree from what is only proposed. External research inputs live
in `performance-research-universespigot.md` and
`performance-research-architecture.md`; claims there are unverified leads.

Direction: make the same vanilla work cheaper. Throttling or disabling
mechanics is a last resort and must be labelled behavior-changing. Every new
performance patch is classified **Transparent** (no observable gameplay
change), **Conditional** (preserves behavior under documented conditions),
**Behavior-changing** (optional trade-off), or **Restorative** (reverses an
upstream deviation), and lands only with a measured before/after on this
machine plus behavior-parity tests.

## Already in tree (Sugarcane minecraft feature patches)

| Area | Patch | Class |
| --- | --- | --- |
| Villager POI searches bounded to owned region footprint | 0011 | Conditional |
| Villager POI read caching, stable local sensor results | 0014 (+ `PoiSearchQueueTest`) | Transparent* |
| Behavior order preserved across activity changes | 0013 (+ `BrainBehaviourOrderTest`) | Restorative |
| Remembered competitor ownership recheck before AI use | 0017 | Transparent (safety) |
| Declarative behavior tick rates | 0010 | Behavior-changing (config) |
| Redundant light packet copies avoided | 0015 (+ `LightPacketTest`) | Transparent |
| Spawn chunk shuffle within ticking set | 0008 | Conditional |
| View/simulation expiry separated per world | 0006 | Conditional |
| Leaf long-array bulk writer guard | 0009 | Transparent (safety) |
| Leaf flush-location knockback | 0003 | Conditional |
| Per-world redstone toggle | 0005 | Behavior-changing (config) |
| Criterion trigger disable config | 0002 | Behavior-changing (config) |
| Vanilla terrain opt-outs honored completely | 0022 | Restorative |
| Embedded arrow momentum restored | 0007 | Restorative |

\* Classifications marked from patch intent; each still owes a recorded
before/after measurement under the new gate.

Paper-side feature patches are dominated by the compatibility layer
(routing, adapters, snapshots) rather than raw speed; the compat package
holds 37 classes including per-plugin exact-build adapters. Published
runtime compatibility evidence: `compatibility-2026-12-20-1cb01fd3de`
(114/166 FlameMC labels positive, 60 player-tested, 221 legacy lifecycle
passes). Compatibility overhead per plugin is not yet measured.

## Inherited from Canvas/Paper (audit before porting anything here)

Regionized ticking with worker affinity (`AffinitySchedulerThreadPool`),
Moonrise chunk, lighting and POI infrastructure, Paper entity activation
ranges, Paper event fast paths and chunk packet machinery. Several roadmap
items (adaptive scheduling, shared chunk packet encoding, palette work,
lighting) overlap this layer; deduplication against upstream is required
before any port.

## Roadmap mapping

| Proposed item | Status |
| --- | --- |
| Static display entity fast path | **Measured 2026-12-20: no patch warranted.** 0.6–1.0 µs/entity/tick, diffuse across entity ticking and the Moonrise tracker; see "Measured: static display entities" below |
| Event-driven hopper caching | **Measured 2026-12-20: no patch warranted.** Upstream Paper+Canvas hopper suite already covers the safe wins; failed attempts cost ≤0.5 µs at bench scale and Lithium-style change counters are unsafe under Bukkit ItemStack mutation; see "Measured: hoppers" below |
| Shared villager sensor calculations | **Measured 2026-12-20: no shared-query patch warranted.** Sensors already share within each brain; the remaining per-villager cost is diffuse brain/sensor/pathfinding work (~13–19 µs/villager/tick) with no shareable slice large enough to justify cross-villager invalidation machinery; see "Measured: villagers" below |
| Pathfinding cache/invalidation | Not audited yet |
| Entity collision optimization | Not audited yet (Canvas/Moonrise overlap likely) |
| TNT explosion caching | **Measured 2026-12-20: no patch warranted.** Paper+Moonrise explosion caches (rays, blocks, resistance, exposure) already in tree; 50 simultaneous open-air TNT = one ~75 ms tick (~0.5 ms each); external harness shows exact crater parity with Mojang vanilla (441/17,787 platform stone); see "Measured: TNT and explosions" below |
| Region-aware plugin scheduler | **Measured 2026-12-20: no patch warranted.** Same-owner bridge tax ~160 ns/call, legacy event dispatch +~270 ns, cross-region snapshot read ~10 µs median; see "Measured: compatibility layer" below |
| Shared chunk packet encoding | Inherited layer; not audited |
| Adaptive region scheduling | Partial: Canvas affinity scheduler inherited; workload prediction missing |
| Inventory snapshot optimization | Partial: scoped snapshots exist for compat reads; general inventory path not audited |
| Allocation reduction | Spot fixes only (0015); no systematic pass. Deferred candidates: `ComposterBlock.getContainer` fresh pseudo-container per hopper attempt (~420 B/attempt, hopper audit); compat event dispatch scoped frame +112 B per legacy listener call (compat audit) — revisit both in the systematic allocation pass, not as one-off patches |
| Event listener fast paths | Paper-inherited; Sugarcane compat dispatch measured at +~270 ns and +112 B per legacy listener call (native plugins pay one map lookup); see "Measured: compatibility layer" below |
| Async compression | Not audited yet |
| Rail logic, block-entity specialization, compact palettes, visibility API (research doc 2) | Rails/redstone **measured 2026-12-20: no patch warranted** — 180 carts on powered loops within baseline noise; 100 observer clocks + dust cost +5.4–8.4 ms CPU/tick in Mojang's vanilla evaluator (lab and SF both `redstone-implementation: VANILLA`; cheaper evaluators are behavior-changing operator config); piston extension initially unexercised (fixture's reversed diode FACING), corrected and priced 2026-12-21 at ~0.86 ms/tick for 300 cycling pistons; see "Measured: rails, redstone, pistons" below. Block-entity specialization, palettes, visibility API not audited yet |
| Vanilla Preservation Audit (25 items) | Not started (0/25); checklist in research doc 1 |
| Diagnostics ("Sugarcane Insights" concept) | `/sugarcane status`, `regions`, `network` and `doctor` on Canvas 26.4.1. Canvas's `/profiler` is the answer for CPU profiles, because spark does not run there |

## Measured: static display entities (2026-12-20)

Fixture: `dev/compat/bench_displays.py` + `DisplayBench` probe on the
26.4.1 jar. One wire player; static `ItemDisplay` grid with an
`Interaction` hitbox on every second display (furniture shape). Two
instruments: fixed-rate region task period, and region-scheduler thread
CPU per tick (`ThreadMXBean`), plus an optional 5 ms stack sampler
(`DISPLAYBENCH_SAMPLE=1`).

Tick period saturates at the 50 ms budget (medians 50000/50001/49999 µs
for 0 / 7,500 / 22,500 entities), so it cannot price sub-budget work.
CPU per tick can:

| Entities in one ticking region | Region CPU/tick | Marginal cost/entity |
| --- | --- | --- |
| 0 | 2.86 ms | — |
| 7,500 (5,000 displays + 2,500 interactions) | 10.76 ms | ~1.05 µs |
| 22,500 (15,000 + 7,500) | 17.08 ms | ~0.63 µs |

Attribution (busy stack samples at 22,500): `ServerLevel.tick` overall;
inside it, Moonrise tracker paths (`TrackedEntity.moonrise$tick` →
`updatePlayer`, `newSendEntityChanges` → `ServerEntity.sendChanges`) are
comparable to raw entity ticking. `Display.tick()` itself is negligible:
server-side it only checks for a removed vehicle and never calls
`super.tick()`. `sendChanges` already gates its expensive block on
`needsSync || updateInterval || isDirty`, `updatePlayer` already keys off
chunk update counts, and `SteppedInterpolationTracker.updateTracking` is a
length check plus an increment when nothing moved. There is no single
safe skip left; the remaining ~0.6 µs/entity is loop overhead spread
across already-optimized upstream code with high churn.

SF projection: ~3,000 static displays+hitboxes in one region ≈ 2 ms/tick
(~4% of budget). Acceptable today.

**Decision: no display patch.** Revisit only if a live spark/JFR profile
of SF's spawn region shows tracker/`sendChanges` above ~10% of MSPT, or
static display counts grow ~5×; re-profile with JFR before patching
anything in the tracker.

## Measured: hoppers (2026-12-20)

Fixture: `dev/compat/bench_hoppers.py` + `HopperBench` probe on the
26.4.1 lab jar (world-copy `379ba1cd…`), same instruments as the display
bench plus region-thread allocated bytes and GC time. One wire player;
each scenario builds in one ticking region, warms 3 s, measures ~13 s
(266 ticks). Three boots: no hopper-event listeners, a listener that
reads the event item, and a listener that ignores events. Baseline is
the empty region in the same boot (1.7–3.2 ms CPU/tick across boots, so
marginals below ~±0.5 ms are noise).

Already in tree before this audit (verified in
`HopperBlockEntity`/`ChestBlock` sources): Paper's optimize-hoppers
suite (empty/full fast paths, `InventoryMoveItemEvent` elision when
unused or unregistered, `PrepareHopperTransferEvent` and
`HopperInventorySearchEvent` zero-listener fast paths, snapshot-free
inventory wrappers, tile-update suppression around slot writes),
Canvas's eagerly maintained `fullState` cache and direct double-chest
container, Spigot transfer/check cooldowns (`hopperTransfer=8`,
`hopperCheck=1`, `cooldownWhenFull=true` by default). Sugarcane
technical defaults keep the vanilla 8/1 rates.

Region CPU per tick (ms, totals; baseline in first row):

| Scenario | none | read | ignore |
| --- | --- | --- | --- |
| baseline (empty region) | 2.78 | 3.03 | 3.20 |
| empty-open ×1000 (air above/below) | 3.00 | 3.20 | 2.81 |
| empty-blocked ×1000 (stone above) | 2.06 | 2.12 | 2.18 |
| locked ×1000 (`ENABLED=false`, full) | 1.71 | 1.83 | 1.76 |
| full-dest ×1000 (into full chests) | 2.50 | 2.96 | 3.27 |
| item-drop ×1000 (stacks land in window) | — | 2.37 | 2.24 |
| composter ×1000 pairs (2000 hoppers) | 2.28 | 3.18 | 3.15 |
| chain ×250 (750 hoppers, transferring) | 1.71 | 1.59 | 1.70 |
| minecart ×300 hopper carts | 3.69 | 3.54 | 3.75 |

Findings:

- **Failed attempts are already nearly free.** `empty-open` retries
  every tick (`hopperCheck=1`): block-state lookup, source-container
  lookup, then a Moonrise slice entity query on an empty section.
  Marginal cost over baseline is within noise at 1,000 hoppers
  (≤ ~0.5 µs/attempt bound). Busy stack samples confirm the path
  (`getContainerAt`, `getEntitiesOfClass`) but at trivial absolute
  counts (~10 busy frames per 9,800 samples; threads mostly parked).
- **Events are not the cost either.** Chain and composter scenarios
  fired ~33k `InventoryMoveItemEvent`s per window (~124/tick) with no
  measurable CPU delta between no listeners, ignoring listeners, and
  item-reading listeners. Paper elides event construction entirely
  only when zero listeners are registered (`skipHopperEvents` in
  `RegionizedWorldData`); with any listener present it fires per
  attempt, and that is still cheap at this scale. `item-drop` recorded
  exactly 1,000 `InventoryPickupItemEvent`s (one per stack).
- **Transferring chains are comparator-bound, and that is vanilla.**
  Top busy frames for `chain` are `BlockEntity.setChanged` →
  `updateNeighbourForOutputSignal` (comparator output updates on every
  successful transfer, plus `setChanged` on some failed pulls).
  Skipping those would change observable redstone behavior.
  Throughput parity holds: 12,250 items reached destination chests in
  all three boots (250 chains × 49 items over the build-to-count
  window ≈ vanilla 1 item / 8 ticks per chain entry).
- **Composters allocate, cheaply.** ~840 KB/tick allocated at 2,000
  hoppers (`ComposterBlock.getContainer` builds a fresh
  `SimpleContainer` per attempt — top composter frames), but GC time
  stayed ≤30 ms per 13 s window. Not worth a patch at SF scale.
- **Hopper minecarts cost ~2–3 µs/cart/tick**, dominated by cart
  physics (`OldMinecartBehavior`) and the per-tick suck entity scan,
  not transfer logic. Entity-cost territory, not hopper caching.
- **Cross-region safety is upstream's, and correct:** pushes into a
  container owned by another region return no container
  (`TickThread.isTickThreadFor` gate in `getAttachedContainer`), so
  the hopper retries later with no dup/loss; pulls read the column
  directly above, same chunk and region by construction.

Why not Lithium-style sleeping/change counters: Lithium skips
transfers when neither inventory's modification counter changed since
a failed attempt, and tracks entity movement by section. On Bukkit
that invalidation contract cannot be made sound — plugins mutate
`ItemStack`s in place (`setAmount`, `grow`/`shrink`) and swap whole
inventories through `HopperInventorySearchEvent` without touching
container setters a counter could hook. A missed invalidation is a
stuck hopper or stale transfer (item loss/dupe class bug) to save
≤0.5 µs per failed attempt. Cached attached-container references have
the same problem via the search event. The behavior-changing escape
hatches for pathological farms already ship as config
(`tick-rates.hopper-check`, `hopper.cooldown-when-full`,
`hopper.disable-move-event`, `hopper.ignore-occluding-blocks`).

**Decision: no hopper patch.** Revisit only if a live spark/JFR
profile of an SF farm region shows `HopperBlockEntity.pushItemsTick`
above ~5% of MSPT, a single region exceeds ~10k hoppers, or a
composter-heavy build makes the per-attempt container allocation
visible in GC logs; re-profile with JFR first, and prefer raising
`hopper-check` on that world over new caching machinery.

Cross-region regression (`dev/compat/bench_xregion.py`, two wire
players): three constructions tried to hold a hopper at x=4351 and a
chest at x=4352 in different regions — player visit, region-scheduler
remote placement, and east-region-first section claiming. All three
converged to the same measured state: both columns owned by the
hopper's region and vanilla-rate transfer (68 items vs 62 for the
same-region control over matched windows, item conservation exact at
every count, zero TickThread violations). With the lab geometry
(`grid-exponent: 4` → 256-block sections, merge and empty-section
radii of 1 section) the regionizer merges or annexes the seam section,
so a steady-state adjacent cross-region pair is not constructible; the
`getAttachedContainer` ownership gate can only fire transiently during
region split/merge, where its no-op-and-retry semantics delay a
transfer by `hopperCheck` ticks with no item loss or duplication.
Measured deviation from vanilla transfer behavior in steady state:
none.

## Measured: villagers (2026-12-20)

Fixture: `dev/compat/bench_villagers.py` + `VillagerBench` probe on the
same 26.4.1 lab jar, daylight frozen at work time. Two layouts at
100/500/1,000/2,000 librarians in one ticking region: **hall** (1-block
pits on a 2-block grid, lectern at each rim, beds interspersed) and
**roam** (open platform, lecterns/beds scattered), plus roam with a
loose zombie at 500. Lab config is near-vanilla for villager rates
(lobotomize disabled, no `acquirepoi` throttle); live SF additionally
sets `behavior.villager.acquirepoi: 600`, `validatenearbypoi: 200`,
and `sensor.villager.secondarypoisensor: 100`, so live POI-behavior
cost runs below these numbers while sensor costs match.

Region CPU per tick (ms) and allocation (KB/tick), baseline 2.51 ms:

| Population | hall CPU | hall alloc | roam CPU | roam alloc |
| --- | --- | --- | --- | --- |
| 100 | 3.83 | 835 | 3.36 | 623 |
| 500 | 12.11 | 4,091 | 11.54 | 2,581 |
| 1,000 | 21.87 | 7,621 | 16.86 | 5,048 |
| 2,000 | 40.45 | 15,475 | 28.18 | 9,430 |

Roam-zombie at 500 measured 12.10 ms — indistinguishable from plain
roam; no iron golems were produced in any window (no sleeping/gossip
cycle in 17 s of frozen daytime, so golem summoning is unexercised by
this fixture), and lobotomized counts were 0 (feature disabled).
Golem production got its own validity-gated fixture (2026-12-21):
frozen night reproduced 0 golems on Sugarcane **and** on a Paper
26.4.1-81 positive control with identical summon-gate counters
(19/20 HOME, slept_recent, wants_golem; panicking=0) — an invalid
fixture, not a fork defect. Cycling 40 s night (sleep) with 40 s day
(wake/panic) made both servers produce: Sugarcane 2 golems in the
first day phase, Paper 1 over the cycles, with
`GOLEM_DETECTED_RECENTLY` latching afterward. Golem *production
parity* is therefore confirmed qualitatively (summon cadence is
stochastic; rates were not priced).

Findings:

- **Cost is linear, ~19 µs/villager/tick in the hall and ~13–18 µs
  roaming.** No quadratic blowup at fixed density: sensor boxes are
  range-bounded and sensor phases are staggered. Extrapolation is the
  actionable part — a 1,000-villager trading-hall region spends
  ~19 ms of its 50 ms budget on villager brains alone at vanilla
  rates, and 2,000 in one region breaks the budget (mean tick
  53.6 ms, p95 74 ms in the bench).
- **Within-brain sharing already exists.** Babies/hostiles/golem
  sensors reuse the `NEAREST_LIVING_ENTITIES` list; line-of-sight is
  lazily cached per sensor cycle (`NearestVisibleLivingEntities`);
  0014 removed repeated distance computation from the sorts and cached
  POI section lookups per search; 0011 bounds POI searches to the
  owned footprint. The remaining work is diffuse: top busy frames are
  `Brain.startEachNonRunningBehavior`/declarative triggers,
  `PoiCompetitorScan` (hall), `PathFinder.findPath` /
  `PathNavigation.createPath`, and the entity-list merge sort — each
  only ~2–4% of samples at 2,000 villagers.
- **Cross-villager sharing has no slice worth its invalidation
  contract.** The largest candidate, `PoiCompetitorScan`, re-reads
  every visible villager's job-site memory per trigger; a shared
  per-tick job-site index would go stale whenever any brain writes
  `JOB_SITE` mid-tick (acquire/release in the same tick is observable
  vanilla behavior) and would need hooks on every brain memory write
  to stay correct. Shared entity-scan snapshots still need per-body
  distance sorting and per-body line-of-sight. Shared pathfinding by
  destination inherits block-change invalidation for at most ~3% of
  samples. None clears the correctness bar at these magnitudes.
- **The levers that exist are config, already shipped:** Paper sensor
  and behavior tick rates (Sugarcane 0010), villager search radii
  (0011), and trading-cell lobotomization (`sugarcane.villagers.
  lobotomize`, currently disabled on SF; `wait-until-trade-locked`
  defaults true). Raising sensor intervals or enabling lobotomize for
  trade-locked hall villagers are behavior-changing operator choices,
  not patches.

**Decision: no shared-spatial-query patch.** Revisit if a live SF
profile shows a single villager subsystem (competitor scan, sensor
lists, or pathfinding) above ~10% of a region's MSPT, or if SF grows a
>1,000-villager single-region hall without lobotomize/tick-rate
mitigations — and measure that hall with JFR before designing any
sharing.

## Measured: compatibility layer (2026-12-20)

Fixture: `dev/compat/bench_compat.py` runs one probe jar twice —
declared `folia-supported` (**native**, no compat session) and without
the flag (**routed**, auto-admitted under `OWNER_AND_ASYNC`) — so the
same plugin code either executes natively or through `LegacyCompat`.
Two wire players anchor west/east regions; ops run inside the routed
command frame. Medians (p50) unless noted; "errors" in native mode are
Folia's designed refusals, included as the contrast case.

| Operation | native | routed | Reading |
| --- | --- | --- | --- |
| block type, same owner (×20k) | 128 ns, 49 B | 290 ns, 49 B | Bridge tax ≈ +160 ns/call: session-map check + ownership predicate, before the original checked path. No allocation delta |
| custom event dispatch, 1 listener (×20k) | 67 ns, 16 B | 334 ns, 128 B | Legacy listener tax ≈ +270 ns/+112 B per call (session lookup, owner derivation, scoped frame). Native-plugin listeners pay only the map lookup in both modes |
| world `setTime` from region (×2k) | 42 µs, all refused | 2.6 µs accepted | Routed: caller stack walk + global-region execute |
| block type, other region, async caller (×2k) | 14.7 µs, all refused | 10.3 µs (p95 22 µs), 2,008 B | Cross-region snapshot read via chunk-queue hop; this is the price of the Essentials-class bridges |
| chunk get, other region, async (×200) | refused | 21–82 µs | Async chunk-system load path |
| sync teleport accept (×200) | refused | 48–203 µs | Dominated by `teleportAsync` machinery, not routing |
| inventory open (×1k) | 17.6 µs | 13.5–15.7 µs | No compat delta (the owner check is patch 0010, both modes) |
| task flood submit, 5k × delay-1 | refused (CraftScheduler) | 1.9 µs submit, 276 B; completion p50 47.9 ms (≈1 tick), p99 51.5 ms | One native entity-scheduler task per legacy task; 5k flood drains in the next tick with no backpressure growth |
| sync task from async context (×1k) | refused | refused (14 µs denial) | By design for detached work. Background tasks that a player or block started now return to that owner, which this run predates |

Hot-path classification of the 37 compat classes:

- **Per-call, for every plugin (native included), while any legacy
  session is active:** `LegacyCompat` entry checks in `CraftBlock`
  type/biome, `CraftWorld` chunk/height getters, the 13 `toGlobal`
  world-setter sites, `CraftEntity` sync teleport, spawn checks, and
  the event/command dispatch wrappers. All early-out on an empty
  session map or a same-owner predicate; the stack-walking caller
  identification runs only for off-owner calls. `Owner`,
  `LegacyTask`, and `TeleportMaterials.dispatch` ride these paths.
- **Per-call, only for their admitted plugin:** `DecentViewers`
  (hologram viewer work), `DecentClicks` (packet clicks),
  `RollbackAdapter` (block-change logging when active),
  `FaweAdapter` (edit queue bursts), `PetRecall` (join/teleport
  events), `PlayerTeleportBridge` (teleport vetoes),
  `CommandBlockerAdapter`, `NightcoreFormat` (chat formatting),
  `SkriptInventory`, `OrdersAdapter`/`DeluxeAdapter` (menu opens).
- **Timers/commands/lifecycle, infrequent:** `ClaimAccrual`,
  `PrimeSellerAdapter`, `TeamsAdapter`, `PartiesAdapter`,
  `PlayTimeAdapter`, `LegacyTravel`, `BetterRtpAdapter`,
  `AjnebAdapter`, `AuraSkillsFill`, `ChatColorAdapter`,
  `PotionStackerAdapter`, `TradeProAdapter`, `LifeStealStorage`,
  `AuthRegistration`, `PortalsHook`, `MultiverseSpawn`.
- **Startup/admission only:** `LegacyProfiles` (fingerprint/profile
  resolution), `LegacyClasses` (reviewed class transformation),
  `LegacyMaterials`, `SpigotProxyConfig`, `WorldRouting` setup,
  `DisguisesAdapter` (reflection-manager supply at load).

**Decision: no compat patch.** The measured taxes are the ownership
predicate itself (~160 ns on bridged getters while any legacy plugin
is enabled), one scoped frame per legacy event (~270 ns), and queue
hops inherent to cross-region work (~10 µs) — none has a cheaper form
that keeps thread-safety checks intact, and same-owner paths already
skip the expensive caller identification. Scope limits: ops were
measured from one region with a second anchored region idle, not
under full-roster contention; revisit if a live SF JFR profile shows
`io.papermc.paper.sugarcane.compat` frames above ~5% of samples, and
profile the specific adapter rather than the generic bridge first.

## Measured: TNT and explosions (2026-12-20)

Code audit first: the expensive parts of `ServerExplosion` are already
optimized upstream in this tree — Paper's collision optimisations
(cached explosion rays and normals), Moonrise `ExplosionBlockCache`
with a direct-mapped block cache and chunk cache for resistance and
block lookups, and exposure (`getSeenFraction`) riding the same
caches. There was no missing-cache patch to write; the measurement
prices what remains: actual block destruction, drops, and Bukkit
event dispatch.

Internal fixture (`dev/compat/bench_tech.py` + `TechBench`, TNT
ignited inside the window, empty-region baseline 2.97 ms CPU/tick in
the same boot):

| Scenario | Worst tick period | Region CPU/tick (window avg) | Crater (air in scan box) |
| --- | --- | --- | --- |
| 50 open-air TNT, simultaneous | 74.7 ms | 3.39 ms | 24,604 / 42,250 |
| 25 TNT buried in stone cubes | 50.6 ms | 2.07 ms | 16,039 / 73,125 |
| 125-TNT cube, chained | 55.1 ms | 2.66 ms | 10,425 / 10,571 |
| 1 TNT among 300 dropped items | 50.6 ms | 2.23 ms | 876 / 1,734 (138 items left) |

Reading: 50 simultaneous open-air explosions cost one ~25 ms tick
overrun (≈0.5 ms per explosion on the detonation tick); averaged
over the whole window the same work totals ≈2.5 ms per explosion
once craters, drops, and follow-on updates are included. Buried and
chained explosions never broke the tick budget at these counts.

External harness (`dev/compat/external_bench.py`, RCON/console only,
runs against any jar): the same 49-TNT platform scenario against
Mojang's 26.4.1 server and this fork gives **identical crater
results — 441 of 17,787 platform stone destroyed on both** — and
near-identical gametime throughput over the sampling window (404 vs
406 gameticks elapsed; median sampled rate 19.9 vs 19.8 ticks/s).
Vanilla's own `tick query` peaked at 4.1 ms average; Folia has no
equivalent command, so the gametime series is the shared instrument.
Ignitions are issued sequentially over RCON, so this compares
equivalent workloads rather than single-tick spikes.

**Decision: no TNT patch.** The remaining cost is the destruction
workload itself on already-cached upstream paths. Revisit if a live
SF profile shows `ServerExplosion` frames prominent outside deliberate
TNT-cannon use. Unverified: TNT duplication and cannon behavior
against vanilla (no fixture yet — stays "awaiting test", never
reported as passed).

## Measured: rails, redstone, pistons (2026-12-20)

Same `TechBench` fixture, steady-state scenarios in one region
(baseline 3.40 ms CPU/tick in the final boot; previous boots 2.53 and
2.93 ms, so marginals use ranges):

| Scenario | Region CPU/tick | Alloc/tick | Notes |
| --- | --- | --- | --- |
| 60 carts, powered loops | 1.72 ms | 288 KB | Within baseline noise |
| 180 carts, powered loops | 2.04 ms | 458 KB | 174 carts present, 42 moving at sample (trains) |
| 100 observer clocks + 10-dust lines + lamps | 11.69 ms (+5.4 to +8.4 over boot baselines) | 11.6 MB | Worst tick 79 ms; 90/100 lamps lit at sample |
| 300 observer clocks | 15.15 ms | 19.1 MB | p95 tick period 74 ms — budget broken at 2 CPUs |
| 100 sticky pistons, clocked rows | 4.99 ms | 1.7 MB | Dust cycling; extension not observed (below) |
| 300 sticky pistons, clocked rows | 7.20 ms | 3.9 MB | Same sampling caveat |

Findings:

- **Rails:** steady-state rail shape/power state does not recompute
  per tick in any measurable slice; running cost is minecart entity
  ticking and collisions. 180 carts plus 2,304 rail blocks stay
  within baseline noise (≲0.5 ms). Carts bunch into trains on the
  loops, so this prices collision-heavy traffic rather than
  free-running single carts; rail *timing* parity against vanilla
  remains awaiting test.
- **Redstone dust:** the hot path is Mojang's
  `DefaultRedstoneWireEvaluator` plus `CollectingNeighborUpdater` —
  lab and live SF both set `redstone-implementation: VANILLA`. 100
  observer clocks driving 1,000 dust cost roughly +5.4–8.4 ms
  CPU/tick and a striking ~11.6 MB/tick of allocation (a candidate
  for the systematic allocation pass to profile, not a patch: the
  evaluator is upstream-current and update order is the vanilla
  contract). Cheaper evaluators (Eigencraft, Alternate Current)
  already ship as behavior-changing operator config; Sugarcane's
  default stays vanilla.
- **Pistons:** initially **unexercised/unverified** — the phase-locked
  sampling read 0 extensions while dust cycled. Validity
  instrumentation (2026-12-21) found the real cause in the fixture,
  not the sampler: branch repeaters were placed with Bukkit facing
  SOUTH, but vanilla diode `FACING` points *toward the input block*
  (`DiodeBlock.getInputSignal` reads `pos.relative(FACING)`), so
  every branch read from the piston side and output back into the
  trunk. With facing NORTH, physics-placed trunk wire, explicit wire
  south-face connections, and `simulation-distance=8` for this wide
  fixture (lab default 3 left outer rows loaded but never
  block-ticked), the wall is fully valid: **9,600 extension
  transitions, 300/300 pistons extending** over the window. Priced
  in that run: pistons-wall-300 region CPU 2,968 µs/tick vs 2,111
  baseline (same boot, sim-8), i.e. **~0.86 ms/tick for 300 sticky
  pistons cycling at 50% duty**, ~1,949 KB/tick allocation gross.
  No anomaly; the 2026-12-20 piston table rows above remain valid
  only as clock+dust pricing.

**Decision: no rails/redstone/piston patch.** Revisit rails only if
a live profile shows `RailState`/minecart frames prominent at
>1,000-cart scale; revisit dust only via the allocation pass with a
JFR profile of a real SF clock farm, and never by changing vanilla
update order by default.

## Measured: allocation audit — redstone (2026-12-20)

JFR allocation profiling (`jdk.ObjectAllocationSample` at 20,000/s —
the 300/s profile default is far too sparse at ~400 MB/s) over the
300-observer-clock workload, filtered to samples whose stacks pass
through the redstone evaluator (41,906 of 62,959 samples):

| Allocation site (sample-weighted) | Share |
| --- | --- |
| `BlockPos` via `BlockPos.relative` in `SignalGetter.getBestNeighborSignal` (+ `above`/`below`/… scans) | ~51% all `BlockPos` |
| `CraftBlock` via `CraftBlock.at` | 17.3% |
| `BlockPhysicsEvent` via `NeighborUpdater.executeUpdate` | 11.5% |
| `CraftBlockData.clone` (physics event payload) | 8.5% |
| `CollectingNeighborUpdater` queue entries (`ShapeUpdate`, `MultiNeighborUpdate`), `HashMap` nodes | ~6% |

Two Transparent fixes landed in patch 0025
(`0025-Sugarcane-Allocation-free-redstone-neighbour-scans-a`):

1. `SignalGetter.getBestNeighborSignal`, `hasNeighborSignal`,
   `getDirectSignalTo`, and `RedstoneWireEvaluator
   .getIncomingWireSignal` use method-local `MutableBlockPos`
   scratch. Every callee reads the position synchronously (block
   state and signal lookups); nothing retains it. The one retaining
   consumer in this area, `DefaultRedstoneWireEvaluator
   .updatePowerStrength`'s `toUpdate` set, receives positions from
   the update machinery, never from these scans — and its `HashSet`
   iteration *is* the vanilla neighbor update order, so it stays.
2. `NeighborUpdater.executeUpdate` skips constructing
   `BlockPhysicsEvent` (two `CraftBlock`s plus a block-data clone)
   when its handler list is empty. Legacy compat listeners remain
   registered in that list, so they are counted; with zero listeners
   the event cannot be cancelled and `callEvent` is a no-op. The
   pattern matches Paper's existing handler-length fast paths.

Same-fixture remeasure (300 clocks, patched jar):

| Metric | Before | After |
| --- | --- | --- |
| Allocation | 19.3 MB/tick | 6.1 MB/tick (−68%) |
| Region CPU/tick | 15.4 ms | 8.9 ms |
| Tick period p95 | 72 ms | 50.1 ms |
| GC per ~826-tick window | 178 ms | 65–107 ms |
| Deterministic liveness (lamps, dust, carts) and crater counts | — | reproduced exactly |

Re-profiling the patched build puts the remainder in
`CollectingNeighborUpdater` queue objects, Mojang `Orientation`
contexts, and the update-order `HashSet` — pooling or restructuring
there risks update order and reentrancy, so it is deferred with this
profile as evidence, not patched.

Deferred allocations revisited: the composter pseudo-container
(~420 B per hopper attempt) would need block-position-keyed caching
of Bukkit-visible inventory wrappers (identity and staleness
semantics) for a GC effect already measured as negligible; the
112 B legacy-listener scoped frame is load-bearing for nested
caller-session bridge checks. Both stay deferred candidates for a
future systematic pass rather than one-off patches.

## Measured: region scheduling (2026-12-20)

Canvas `AFFINITY` scheduler (the lab config, matching SF's 4
threads), priced with per-worker `ThreadMXBean` splits
(`TECHBENCH_THREAD`). Single heavy region (300 observer clocks,
patched jar):

| Workers / CPUs | Total region CPU/tick | Tick period p95 | Worker split (CPU ms over 825 ticks) |
| --- | --- | --- | --- |
| 1 / 1 | 14.1 ms | 62.0 ms | one worker 11,649 |
| 2 / 2 | 12.5 ms | 58.5 ms | one worker 10,330; other 0 |
| 4 / 4 | 13.0 ms | 60.1 ms | one worker 10,552; rest ≤148 |

Four independent regions × 100 clocks each:

| Workers / CPUs | Total region CPU/tick | Tick period p95 (region 0) | Worker split (CPU ms over ~425 ticks) |
| --- | --- | --- | --- |
| 2 / 2 | 27.3 ms | 80.9 ms | 5,853 / 5,736 |
| 4 / 4 | 30.1 ms | 50.1 ms | 3,391 / 3,177 / 3,256 / 2,977 |
| 8 threads / 2 CPUs | 31.9 ms | 50.3 ms | four workers 2,962–3,734; four idle |

Findings: a single region pins to one worker regardless of pool
size (the expected Folia contract — intra-region parallelism does
not exist). Independent regions distribute evenly, and four
heavy regions need four workers to hold the 50 ms budget; on two
workers each carries two heavy regions and the budget breaks.
Oversubscribing threads (8 on 2 CPUs) matches 4/4 latency for four
regions: affinity leaves the surplus idle instead of thrashing.
Allocation per tick is identical across worker counts
(6,116–6,121 KB/tick single-region), so scheduling itself adds no
measurable per-tick garbage. Legacy task floods were priced in the
compat audit (5,000 delay-1 tasks drain in ~1 tick, no backpressure
growth). Not yet exercised: concurrent chunk generation pressure,
region split/merge transients, and mixed heavy/light region mixes —
listed as open, not passed.

**Decision: no scheduling patch.** The scheduler behaves as
designed on every axis measured; any "adaptive scheduling" proposal
now has these baselines to beat.

## Measured: external clock saturation series (2026-12-21)

`dev/compat/saturation_series.py` over the RCON-only external
harness: observer-pair clocks with 10-dust lines and lamps at
100/200/400/800/1600/3200, concentrated (one forceloaded area) vs
distributed (4 clusters 600 blocks apart), against Mojang vanilla
26.4.1, Paper 26.4.1-81, Canvas 26.4.1-1066 and Sugarcane (patch
0025 jar), all at `-Xmx2G -XX:ActiveProcessorCount=2` on a flat
world. Activity per run is proven by clone+fill lamp probes
(`execute if` feedback is invisible over Bukkit-family RCON —
verified interactively; the probe clones sampled lamps to a scratch
row and counts lit copies). Series stop rule (<15 TPS window
average) never triggered.

**Result: 48/48 valid, nothing saturates.** Every jar at every
count in both layouts sustained 19.95–20.04 TPS window average.
The honest reading is a floor, not a ranking: at least 3,200 of
these external clocks are sustainable on 2 CPUs on all four
servers, and this workload geometry cannot separate them by TPS.
Process CPU (cores averaged over the window) at 3,200 clocks:
concentrated — vanilla 0.29, Sugarcane 0.335, Canvas 0.458, Paper
0.504; distributed — vanilla 0.287, Sugarcane 0.391, Paper 0.392,
Canvas 0.417. Single runs per cell, so treat sub-0.1-core deltas as
noise; no optimization decision is taken from them. The internal
300-clock bench remains the differentiating redstone instrument
(denser wiring in one region); the external series exists for
same-version cross-jar comparability, and future saturation work
needs a heavier per-clock load (or counts beyond 3,200, where RCON
build time dominates) to find any jar's knee.

Server-reported tick time: vanilla `tick query` max 10.2–15.3 ms
and Paper `mspt` max 4.1–16.6 ms across the matrix; regionized
jars report null by design (gametime series is the shared
instrument; no MSPT is invented for them). `allocation_rate` stays
null externally. Leaf, Folia, Purpur, ShreddedPaper, UniverseSpigot
and FlameMC have no same-version (26.4.1) build measured here and
render as awaiting benchmark.

**Decision: no patch.** Sugarcane is not the CPU outlier in either
layout; Canvas concentrated CPU runs hotter than Sugarcane's at
equal counts, consistent with patch 0025's allocation reduction,
but the effect size here is within single-run noise and is claimed
only from the internal before/after measurement, not this series.

## Benchmark data exports

`dev/compat/export_benchmarks.py` writes the measured results above
to `docs/benchmarks/*.json` (schema in `docs/benchmarks/schema.md`)
for the castled.codes/sugarcane dashboard. Competitor figures are
deliberately absent except the externally measured Mojang vanilla
TNT row; everything else renders as "awaiting benchmark".

## Order of work

1. ~~Static display entities~~ — measured; no patch warranted (above).
2. ~~Hopper and inventory caching audit~~ — measured; no patch warranted (above).
3. ~~Villager spatial sharing beyond 0014~~ — measured; no patch warranted (above).
4. ~~Compat-layer and event dispatch overhead measurement~~ — measured; no patch warranted (above).
5. ~~TNT/explosions, external vanilla-comparable harness, rails and redstone~~ — measured; no patches warranted (above). Standardized JSON exported under `docs/benchmarks/`.
6. ~~Systematic allocation pass (redstone first)~~ — patch 0025 landed with −68% measured (above); remaining queue-entry allocation deferred with profile evidence. ~~Region scheduling audit~~ — measured; no patch warranted (above).
7. ~~Validity-gate pass~~ — piston wall (300/300 extending, priced ~0.86 ms/tick), golem production (Paper positive control + night/day cycling; both produce), coordinate-set crater equality across Vanilla/Paper/Canvas/Sugarcane, and the external clock saturation series (below). Still open: TNT duplication/cannon behavior, golem *rate* measurement, external harness categories (hoppers, rails, farms), mixed heavy/light regions, chunk-generation contention under load, split/merge transients, and same-version competitor rows (Leaf/Folia/Purpur have no 26.4.1 builds — recorded as awaiting, never estimated).

Every step updates this file with measured numbers or an explicit
"no patch warranted" finding.
