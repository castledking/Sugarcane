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
| Event-driven hopper caching | Not audited yet |
| Shared villager sensor calculations | Partial: POI read cache + stable local sensors (0014); cross-villager sharing not done |
| Pathfinding cache/invalidation | Not audited yet |
| Entity collision optimization | Not audited yet (Canvas/Moonrise overlap likely) |
| TNT explosion caching | Not audited yet |
| Region-aware plugin scheduler | Present by design (compat owner routing); overhead unmeasured |
| Shared chunk packet encoding | Inherited layer; not audited |
| Adaptive region scheduling | Partial: Canvas affinity scheduler inherited; workload prediction missing |
| Inventory snapshot optimization | Partial: scoped snapshots exist for compat reads; general inventory path not audited |
| Allocation reduction | Spot fixes only (0015); no systematic pass |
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

## Order of work

1. ~~Static display entities~~ — measured; no patch warranted (above).
2. Hopper and inventory caching audit (dense-farm cost, vanilla timing).
3. Villager spatial sharing beyond 0014.
4. Compat-layer and event dispatch overhead measurement (we sell this;
   we should know its price).
5. TNT/redstone, then scheduling and memory passes.

Every step updates this file with measured numbers or an explicit
"no patch warranted" finding.
