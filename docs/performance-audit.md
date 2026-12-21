# Sugarcane performance audit (canvas/26.4.1)

Status as of commit `62109051d3` (2026-12-20). This inventory separates what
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
| TNT explosion caching | Not audited yet |
| Region-aware plugin scheduler | Present by design (compat owner routing); overhead unmeasured |
| Shared chunk packet encoding | Inherited layer; not audited |
| Adaptive region scheduling | Partial: Canvas affinity scheduler inherited; workload prediction missing |
| Inventory snapshot optimization | Partial: scoped snapshots exist for compat reads; general inventory path not audited |
| Allocation reduction | Spot fixes only (0015); no systematic pass. Deferred candidate from hopper audit: `ComposterBlock.getContainer` allocates a fresh pseudo-container per hopper attempt (~420 B/attempt measured) — revisit in the systematic allocation pass, not as a hopper patch |
| Event listener fast paths | Paper-inherited; Sugarcane compat dispatch cost unmeasured |
| Async compression | Not audited yet |
| Rail logic, block-entity specialization, compact palettes, visibility API (research doc 2) | Not audited yet |
| Vanilla Preservation Audit (25 items) | Not started (0/25); checklist in research doc 1 |
| Diagnostics ("Sugarcane Insights" concept) | Missing; spark is the current answer |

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

## Order of work

1. ~~Static display entities~~ — measured; no patch warranted (above).
2. ~~Hopper and inventory caching audit~~ — measured; no patch warranted (above).
3. ~~Villager spatial sharing beyond 0014~~ — measured; no patch warranted (above).
4. Compat-layer and event dispatch overhead measurement (we sell this;
   we should know its price).
5. TNT/redstone, then scheduling and memory passes.

Every step updates this file with measured numbers or an explicit
"no patch warranted" finding.
