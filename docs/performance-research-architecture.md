# Architecture research and audit proposal (external input, saved 2026-12-20)

User-supplied strategy input. This is a proposal to evaluate piece by piece
against code and measurements, not an adopted plan. Companion file:
`performance-research-universespigot.md`.

## Framing

Combine Canvas multithreading, Leaf performance, UniverseSpigot's
optimization philosophy, Leaves' vanilla preservation and FlameMC-style
plugin compatibility into one fork. Five verifiable guarantees as the
differentiator: Faster (reproducible benchmarks), Faithful (automated
vanilla parity testing), Compatible (published plugin runtime results),
Safe (thread ownership / world integrity testing), Transparent (open patches
with documented trade-offs).

## Question sets to work through

Performance engineering (critical first): ten most expensive remaining
vanilla code paths; redundant/conflicting Canvas+Leaf+Sugarcane patches;
lock contention between region threads; dense-farm cost without reducing
output. Then: per-tick allocations, event-driven cache invalidation, CPU
cache locality per region, stationary display entities, thousands of loaded
chunks.

Vanilla preservation: inventory inherited deviations (Spigot/Paper/Leaf/
Canvas); per-deviation revertibility; automated farm-output comparison vs
Mojang server; redstone order across region boundaries; removing entity
activation throttling affordably; chunk loaders/mob switches; random tick
distribution; scheduled tick identity; a strict vanilla preset. Idea: a
published Vanilla Parity Index from behavioral tests.

Plugin compatibility: native vs adapter vs compat-layer census; automatic
unsafe thread-access detection; safe redirection of legacy operations to
owning regions; avoiding thread switches when already on the right region;
automatic compatibility reports; deadlock detection before freezes;
generalizing per-plugin adapters; per-plugin compat-layer cost measurement;
fail-safe unsupported operations.

Outside-Minecraft inspiration: Linux scheduling, Tokio, LMAX Disruptor,
Netty buffer pooling, Caffeine invalidation, Apache Arrow locality,
ZGC/Shenandoah allocation patterns, ECS layouts, RocksDB write batching,
Rayon work stealing. Algorithms, not necessarily libraries.

Diagnostics ("Sugarcane Insights" concept): region MSPT ranking, heap/CPU,
compatibility-layer cost, detected bottlenecks with causes. Candidate
commands: `/sugarcane insights|regions|bottlenecks|compatibility|parity|
benchmark|doctor|patches|threads`.

## Scorecard baseline (illustrative, from the proposal)

Weighted 7.0/10 — Performance 8, Vanilla preservation 8, Plugin
compatibility 7, Thread safety 6, Stability 6, Diagnostics 4,
Documentation 8, Maintainability 7.

## Audit requirements worth adopting as-is

Preserve vanilla by default; never trade world integrity or thread safety
for benchmarks; plugin loading is not runtime compatibility; separate
verified findings from hypotheses; respect licences; don't port what Canvas/
Paper/Leaf already ship; classify every patch Transparent / Conditional /
Behavior-changing / Restorative; research phase before implementation per
item. Deliverable per item: upstream references, expected impact, complexity,
thread-safety, parity and plugin implications, benchmark method, regression
tests and acceptance criteria, ranked by real-world benefit vs cost.
