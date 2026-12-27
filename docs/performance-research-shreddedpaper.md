# ShreddedPaper — upstream research notes

Targeted source audit of [MultiPaper/ShreddedPaper](https://github.com/MultiPaper/ShreddedPaper)
at `411d85a` (cloned 2026-12-21 to `/mnt/storage/repos/ShreddedPaper`,
read-only). ShreddedPaper is a **Purpur 26.3 fork** (`gradle.properties`:
`mcVersion=26.3`, `purpurRef=f819952…`) that adds its own multithreading
on top of non-regionized Paper — it is *not* a Folia/Canvas derivative.
No 26.4.1 build exists, so it joins Leaf/Folia/Purpur in the benchmark
competitor inventory as **awaiting same-version build**; no competitor
numbers are recorded for it. License: GPL-3.0 (`LICENSE.txt`), same
family as Paper/Purpur — code porting is license-compatible with
attribution, but 26.3 patches will not apply cleanly to 26.4.1, so
anything taken from here is an idea reimplemented and re-measured, not
a cherry-pick. This audit does not interrupt the FlameMC compatibility
roadmap and proposes no architecture replacement.

Classifications: **Already implemented** · **Potentially portable**
(measure first) · **Architecture-specific** · **Behavior-changing** ·
**Regression test candidate** · **Not worth pursuing**.

## Architecture in one paragraph

Chunks are grouped into fixed-size square regions (`region-size: 8`
chunks, power of two). A worker ticking a region first takes read/write
locks on that region plus its 8 neighbours (3×3,
`ShreddedPaperRegionLocker.REGION_LOCK_RADIUS = 1`, spin-park retry in
`lockRegion`), so cross-border effects (redstone, entity movement)
stay inside the locked footprint (`HOW_IT_WORKS.md`,
`threading/ShreddedPaperChunkTicker.java`, `threading/ShreddedPaperRegionLocker.java`).
Ownership checks are rewritten from Folia's dynamic regions to "does
this thread hold the region lock" (`TickThread.java.patch`,
`isTickThreadFor` → `RegionPos` lookup). Contrast with Canvas/Folia:
dynamic regions that split/merge and transfer ownership — no lock
acquisition per tick, but cross-region work must be scheduled onto the
owner instead of locking around the caller.

**Verdict: Architecture-specific (research insight only).** The fixed
grid makes lock footprints predictable and avoids split/merge
bookkeeping, at the cost of boundary contention and granularity
trade-offs its own config documents (too large = poor load balance,
too small = threads reaching into neighbours). For concentrated
workloads it has the same fundamental limit as a Folia region — one
hot 8-chunk region still ticks serially — so it offers no concentrated-
scaling breakthrough worth an architecture change. The useful insight
for Sugarcane is diagnostic: their ownership errors print held locks
and region size (`printShreddedPaperThreadContext`); equivalent
context in our ownership diagnostics is worth keeping in mind.

## Plugin compatibility

### `run-unsupported-plugins-in-sync` (default true)

`threading/SynchronousPluginExecution.java` wraps every entry point of
plugins **without** `folia-supported: true`:

- event dispatch (`PaperEventManager.java.patch`)
- legacy scheduler tasks (`CraftScheduler.java.patch`, heartbeat)
- plugin commands + tab completion (`BukkitCommandNode.java.patch`)
- async-completion callbacks re-entered under the same execution
  (`CraftWorld.java.patch` chunk callbacks, `CraftEntity.java.patch`
  teleport futures)

`execute()` resolves the plugin's transitive depend/soft-depend graph,
sorts it, and takes one `ReentrantLock` per plugin in that set, so all
code of an unsupported plugin (and its legacy dependencies) is
**mutually exclusive across threads** — it serializes plugin-internal
state the way the single Bukkit main thread used to. Folia-supported
plugins skip locking entirely. Deadlock handling: if a nested
`execute()` cannot instantly take the extra locks, it *releases all
held locks and re-acquires the union in sorted order* (`lock()` /
`tryLockNow`). Note the exclusion hole this creates: the outer
plugin frame is already running when its locks are dropped for the
nested call, so another thread can enter the outer plugin during
that window. Dynamic plugin reload is explicitly unsupported by the
dependency cache.

**Sugarcane overlap:** our compat layer solves the *other* half of
the problem — LegacyCompat routes world/entity access to the owning
region (measured ~+160 ns same-owner, ~10 µs cross-region snapshot)
and auto-admits unknown legacy plugins, but a legacy plugin's own
mutable statics can still be entered concurrently from two regions.
That failure class is real for FlameMC-list plugins that keep
unsynchronized caches.

**Verdict: Potentially portable (as an opt-in mode, measure first).**
A dependency-ordered per-plugin serialization lock inside compat
dispatch would complement owner routing; it must not replace it.
Costs: serializes that plugin globally (parallelism loss), and the
backoff-release hole shows the ordering protocol needs care (prefer
try-lock with *deferral to the owning scheduler* over releasing held
locks). Only worth building if an actionable FlameMC case is shown
to fail by plugin-internal concurrency rather than world ownership.
It does not help OkTreasures (callbacks arrive with no owner at
all), NotBounties (missing API surface), or version-gated plugins.

### `allow-unsupported-plugins-to-modify-chunks-via-global-scheduler` (default true)

`TickThread.canBypassTickThreadCheck()` (TickThread patch) returns
true when: config on ∧ a legacy plugin is the current plugin ∧ the
thread is the server main thread ∧ `MinecraftServer.isBukkitSchedulerHearbeat`
is set. The heartbeat flag is a mutable static toggled around legacy
scheduler/global-task execution in the `MinecraftServer` patch.
Effect: legacy sync tasks on the main thread may read/write any
chunk **without holding its region lock**; workers ticking that
chunk concurrently are simply raced (their own comment: locks
"aren't needed for single server instances" — the mechanism dates
from MultiPaper's multi-server design). `ChunkHolder.blockChanged`
logs an error for non-write-locked changes outside the bypass.

**Verdict: Not worth pursuing for Sugarcane.** This is precisely a
thread-safety bypass to make plugins work; our roadmap forbids it.
Sugarcane's answer stays fail-closed ownership + routing, even
where that leaves a plugin partially supported. Two transferable
warnings: (1) a static heartbeat flag is exception-unsafe — if a
task throws between set/unset sites that lack finally semantics, the
bypass leaks; our ScopedValue compat frames are exception-safe by
construction and should stay that way (**Regression test candidate:**
assert compat scope is cleared after a throwing legacy task);
(2) "single server" does not make the race benign — it only hides it.

### Lifecycle, cross-region ops, teleportation

- Plugin enable/disable runs through the same `execute()` wrapper
  paths as events/commands; no separate lifecycle machinery found.
- `ShreddedPaperDimensionChanger` is largely **commented-out dead
  code**; live world-change handling reuses Paper/Purpur paths plus
  region scheduling (`ShreddedPaperRegionSchedulerApiImpl`).
  Sugarcane already fires `PlayerChangedWorldEvent` after async
  arrivals (Canvas feature 0024, covered by the PetTeleport fixture)
  — **Already implemented**, keep that fixture as the regression.
- Entity teleport futures complete under `executeNoException` so
  legacy callbacks observe a consistent plugin lock — same entry in
  the table below.

## Performance items

| Item (their config) | Mechanism (source) | Upstream overlap in Canvas/Paper/Moonrise/Sugarcane | Classification |
| --- | --- | --- | --- |
| Full chunk packet caching (`chunk-packet-caching`) | `LevelChunk.cachedChunkPacket` (soft/weak ref) reused in `PlayerChunkSender` when `modifyBlocks` matches; invalidated in `ChunkHolder.broadcastChanges` on any pending change + idle expiry in `ShreddedPaperChunkTicker` | No equivalent in our tree (grep: no `cachedChunkPacket`); Moonrise sends per player | **Potentially portable** — SF spawn/furniture areas resend identical chunks to many joiners; needs an SF-shaped benchmark (join/teleport churn) before any patch. Vanilla parity: transparent if invalidation is exactly broadcast-tied |
| Lazy Netty execute (`use-lazy-execute-when-not-flushing`) | Avoids waking the event loop when not flushing (`Connection.java.patch`) | Canvas has its own networking affinity work; wakeup counts here unmeasured | **Potentially portable**, low priority; profile event-loop wakeups first |
| Parallel connection flush (`flush-queue-in-parallel`) | Flush player queues across threads (`Connection.java.patch`, `ShreddedPaperChunkTicker`) | Their own history fixed ordering bugs here; Canvas flushes on region threads already | **Architecture-specific** — porting parallel flush into region ownership reintroduces their packet-ordering risk for unclear gain |
| Parallel entity tracking (`process-track-queue-in-parallel`, `maximum-trackers-per-entity`, `tracker-full-update-frequency`) | Parallel `ChunkMap` track queue; tracker caps/frequency throttles | Moonrise tracker is a different design; caps/frequency change observable update rates | Parallel queue **Architecture-specific**; caps/frequency **Behavior-changing** (config-only if ever) |
| Locator bar (`disable-locator-bar: true` default) | Internal disable + `synchronized` waypoint manager methods | Paper already early-outs on `locatorBarEnabled` (present in both trees; Canvas made it `volatile`) | **Already implemented** upstream; their `synchronized` is for their threading model. Sugarcane default follows the gamerule — no change |
| Stale ticket purge (`purge-stale-tickets-frequency: 20`) | Purge every N ticks; ticket timeouts floored to N+1 (`ServerChunkCache`, `TicketType`, Moonrise `ChunkHolderManager` patches) | Moonrise upstream purges per tick by design | **Behavior-changing** (chunks stay loaded longer); not pursuing without a ticket-churn profile |
| Entity activation check frequency 20 | Throttled activation-range rechecks | Paper activation ranges already inherited and configurable | **Behavior-changing** throttle; conflicts with vanilla-preserving default. Not pursuing |
| `disable-vanish-api` | Removes Bukkit vanish bookkeeping | — | **Behavior-changing**; breaks vanish plugins SF relies on. Not pursuing |

## Regression-fix areas and Sugarcane equivalents

| Their fix area | Sugarcane status |
| --- | --- |
| Packet ordering between ticks (their HEAD `411d85a` "Check hasTime when executing packets between ticks") | **Regression test candidate:** compat-deferred inventory opens already guard owner-before-open (feature 0010); add packet-order assertions (window id sequence) to the menu probe rather than porting their scheduler shape |
| Concurrent queue flushing races | Not applicable unless parallel flush were adopted (rejected above); keep single-owner flush ordering |
| Chunk unload events (`RegionizedPlayerChunkLoader` patch) | **Regression test candidate:** ChunkUnloadEvent exactly-once across Folia region split/merge — recorded open in the audit doc |
| Scheduler heartbeat flag (static `isBukkitSchedulerHearbeat`, toggled at 3 sites in `MinecraftServer` patch) | **Regression test candidate:** prove LegacyCompat scoped frames clear on throwing tasks (ScopedValue gives this structurally; test locks it in) |
| World changes / cross-dimension pet teleport | **Already implemented + fixture:** Canvas 0024 fires `PlayerChangedWorldEvent` after async arrival; PetTeleport index fixture covers pet follow across worlds. Their `ShreddedPaperDimensionChanger` is mostly dead code by comparison |

## Thread-safety and vanilla-parity summary

- Their safety story is *locks + a sanctioned bypass*: region locks
  for ticking, per-plugin locks for legacy state, and an explicit
  ownership-check bypass for legacy code on the main thread. The
  first two are sound mechanisms with known weaknesses (nested-
  execute exclusion hole; fixed-grid boundary contention). The
  bypass is a deliberate integrity trade Sugarcane will not copy.
- Vanilla parity: their default-on optimizations that throttle
  observable cadences (tracker full updates ×20, activation checks
  ×20, ticket purge ×20, locator bar off) are behavior-changing by
  Sugarcane's classification and stay out of our defaults. The
  chunk-packet cache and lazy event-loop items are the only
  candidates that are transparent if invalidation/wakeup semantics
  are preserved exactly.

## Recommended actions

1. **No architecture change.** Neighboring-region locking is a
   valid design, not a superior one for our concentrated-workload
   profile; Folia ownership + compat routing remains the base.
2. **Benchmark inventory:** add ShreddedPaper as "awaiting
   same-version (26.4.1) build" alongside Leaf/Folia/Purpur —
   never chart 26.3 numbers against 26.4.1.
3. **Portable candidates, in order, each gated on a measurement:**
   (a) full chunk packet caching for high-resend areas (SF spawn),
   with broadcast-tied invalidation; (b) per-plugin serialization
   lock as an *opt-in compat profile* if a FlameMC case proves to
   fail by plugin-internal concurrency; (c) Netty lazy-execute if
   event-loop wakeups show in a profile.
4. **Regression tests to add when next in those areas:** throwing
   legacy task leaves no compat scope behind; ChunkUnloadEvent
   exactly-once across region split/merge; deferred inventory
   packet ordering (window ids monotonic per viewer).
5. **Explicitly rejected:** ownership-check bypass for global-
   scheduler chunk writes; default throttles for tracker,
   activation, tickets, locator bar.

Sources (all `@411d85a`, paths under the clone): `README.md`,
`HOW_IT_WORKS.md`, `SHREDDEDPAPER_YAML.md`,
`shreddedpaper-server/src/main/java/io/multipaper/shreddedpaper/`
(`threading/SynchronousPluginExecution.java`,
`threading/ShreddedPaperRegionLocker.java`,
`threading/ShreddedPaperChunkTicker.java`,
`config/ShreddedPaperConfiguration.java`), and patches under
`shreddedpaper-server/{paper,minecraft,purpur}-patches/` named in
the tables. Sugarcane-side comparisons use this worktree's
`canvas-server/src` tree and `docs/performance-audit.md`.

