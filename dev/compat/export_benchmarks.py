"""Export measured benchmark results to docs/benchmarks/*.json (schema v1).

Sources: lab result files under the (local, uncommitted) SF lab run tree
where present; otherwise values transcribed from the measured sections of
docs/performance-audit.md, marked via each file's `source` field. Missing
lab inputs are reported, never invented.

Usage: export_benchmarks.py <lab-root> [out-dir]
  lab-root example: ../.sf-boot-20261219
"""
import json
import re
import statistics
import sys
from pathlib import Path

HERE = Path(__file__).resolve().parent
ENV = {
    "cpu": "12th Gen Intel Core i7-12700KF (bench pinned to 2 processors)",
    "java": "OpenJDK 25",
    "jvm_args": "-Xmx2G -XX:ActiveProcessorCount=2 (internal benches)",
    "notes": "Single region unless stated; one wire/protocol player; region CPU is ThreadMXBean CPU time of region-scheduler threads per tick, not wall-clock MSPT.",
}
COMMON = {
    "schema": 1,
    "date": "2026-12-20",
    "software": "Sugarcane (Canvas edition, branch canvas/26.4.1)",
    "minecraft": "26.4.1",
    "commit": "e14dacfefe",
    "server_jar_sha256_16": "379ba1cd7a298f73",
    "environment": ENV,
}


def write(out_dir, name, payload):
    (out_dir / f"{name}.json").write_text(json.dumps(payload, indent=2) + "\n")
    print("wrote", name)


def parse_stats(log_text):
    stats = {}
    for m in re.finditer(r"TECHBENCH_STATS label=(\S+) ticks=(\d+) median_us=(\d+) p95_us=(\d+) max_us=(\d+) mean_us=(\d+) region_cpu_us_per_tick=(\d+) alloc_kb_per_tick=([\d.]+) gc_ms=(\d+)", log_text):
        stats[m.group(1)] = {
            "ticks": int(m.group(2)), "tick_period_median_us": int(m.group(3)),
            "tick_period_p95_us": int(m.group(4)), "tick_period_max_us": int(m.group(5)),
            "region_cpu_us_per_tick": int(m.group(7)),
            "alloc_kb_per_tick": float(m.group(8)), "gc_ms_window": int(m.group(9)),
        }
    live = {}
    for m in re.finditer(r"TECHBENCH_LIVE label=(\S+) carts=(\d+) moving=(\d+) lamps_lit=(\d+)/(\d+) pistons_extended=(\d+)/(\d+) dust_powered=(\d+)/(\d+)", log_text):
        live[m.group(1)] = {
            "minecarts": int(m.group(2)), "minecarts_moving_at_sample": int(m.group(3)),
            "lamps_lit_at_sample": int(m.group(4)), "lamps": int(m.group(5)),
            "pistons_extended_at_sample": int(m.group(6)), "pistons": int(m.group(7)),
            "dust_powered_at_sample": int(m.group(8)), "dust": int(m.group(9)),
        }
    craters = {}
    for m in re.finditer(r"TECHBENCH_CRATER label=(\S+) air=(\d+) scanned=(\d+) item_entities=(\d+)", log_text):
        craters[m.group(1)] = {"air_blocks_in_scan_box": int(m.group(2)),
                               "scanned_blocks": int(m.group(3)), "item_entities": int(m.group(4))}
    return stats, live, craters


def main():
    lab = Path(sys.argv[1])
    out_dir = Path(sys.argv[2]) if len(sys.argv) > 2 else HERE.parent.parent / "docs" / "benchmarks"
    out_dir.mkdir(parents=True, exist_ok=True)

    write(out_dir, "static-displays", {
        **COMMON, "benchmark": "static-displays", "decision": "no-patch-warranted",
        "fixture": "DisplayBench: static ItemDisplay grid, Interaction hitbox on every second display, one region; region-thread CPU via ThreadMXBean",
        "source": "docs/performance-audit.md 'Measured: static display entities' (transcribed)",
        "results": [
            {"entities": 0, "region_cpu_ms_per_tick": 2.86},
            {"entities": 7500, "region_cpu_ms_per_tick": 10.76, "marginal_us_per_entity_tick": 1.05},
            {"entities": 22500, "region_cpu_ms_per_tick": 17.08, "marginal_us_per_entity_tick": 0.63},
        ],
        "limitations": ["Tick period saturates at the 50 ms budget; only CPU time prices sub-budget work",
                        "One player observing; tracker cost grows with viewer count"],
    })

    write(out_dir, "hoppers", {
        **COMMON, "benchmark": "hoppers", "decision": "no-patch-warranted",
        "fixture": "HopperBench: 1000-hopper scenarios in one region, ~266 tick windows, three listener modes (none/read/ignore)",
        "source": "docs/performance-audit.md 'Measured: hoppers' (transcribed)",
        "results": [
            {"scenario": "baseline", "region_cpu_ms_per_tick": {"none": 2.78, "read": 3.03, "ignore": 3.20}},
            {"scenario": "empty-open x1000", "region_cpu_ms_per_tick": {"none": 3.00, "read": 3.20, "ignore": 2.81}},
            {"scenario": "empty-blocked x1000", "region_cpu_ms_per_tick": {"none": 2.06, "read": 2.12, "ignore": 2.18}},
            {"scenario": "locked x1000", "region_cpu_ms_per_tick": {"none": 1.71, "read": 1.83, "ignore": 1.76}},
            {"scenario": "full-dest x1000", "region_cpu_ms_per_tick": {"none": 2.50, "read": 2.96, "ignore": 3.27}},
            {"scenario": "composter x1000 pairs", "region_cpu_ms_per_tick": {"none": 2.28, "read": 3.18, "ignore": 3.15}, "alloc_kb_per_tick": 834},
            {"scenario": "chain x250", "region_cpu_ms_per_tick": {"none": 1.71, "read": 1.59, "ignore": 1.70}, "items_delivered": 12250},
            {"scenario": "minecart x300", "region_cpu_ms_per_tick": {"none": 3.69, "read": 3.54, "ignore": 3.75}},
        ],
        "parity": ["Chain throughput 12250 items in all listener modes == vanilla 1 item / 8 ticks per chain entry",
                   "Cross-region regression: no steady-state deviation constructible; ownership gate is transient-only"],
        "limitations": ["Marginals under ~0.5 ms are within boot-to-boot baseline noise",
                        "Transient region split/merge behavior not directly exercised"],
    })

    write(out_dir, "villagers", {
        **COMMON, "benchmark": "villagers", "decision": "no-patch-warranted",
        "fixture": "VillagerBench: librarians in one region, trading-hall pits vs open roam, frozen work-time daylight",
        "source": "docs/performance-audit.md 'Measured: villagers' (transcribed)",
        "results": [
            {"population": 100, "hall_region_cpu_ms_per_tick": 3.83, "roam_region_cpu_ms_per_tick": 3.36,
             "hall_alloc_kb_per_tick": 835, "roam_alloc_kb_per_tick": 623},
            {"population": 500, "hall_region_cpu_ms_per_tick": 12.11, "roam_region_cpu_ms_per_tick": 11.54,
             "hall_alloc_kb_per_tick": 4091, "roam_alloc_kb_per_tick": 2581},
            {"population": 1000, "hall_region_cpu_ms_per_tick": 21.87, "roam_region_cpu_ms_per_tick": 16.86,
             "hall_alloc_kb_per_tick": 7621, "roam_alloc_kb_per_tick": 5048},
            {"population": 2000, "hall_region_cpu_ms_per_tick": 40.45, "roam_region_cpu_ms_per_tick": 28.18,
             "hall_alloc_kb_per_tick": 15475, "roam_alloc_kb_per_tick": 9430},
        ],
        "parity": ["No iron golems produced in frozen-day windows; golem production parity is unexercised (awaiting test)"],
        "limitations": ["Lab uses near-vanilla villager rates; live SF config throttles some POI behaviors further",
                        "Allocation candidate deferred: none recorded for villagers"],
    })

    write(out_dir, "compat-layer", {
        **COMMON, "benchmark": "compat-layer", "decision": "no-patch-warranted",
        "fixture": "CompatBench: same probe jar native (folia-supported) vs routed (auto-admitted OWNER_AND_ASYNC); p50 medians",
        "source": "docs/performance-audit.md 'Measured: compatibility layer' (transcribed)",
        "results": [
            {"operation": "block type same owner", "native_ns": 128, "routed_ns": 290, "alloc_bytes": 49},
            {"operation": "custom event dispatch 1 listener", "native_ns": 67, "routed_ns": 334, "native_alloc_bytes": 16, "routed_alloc_bytes": 128,
             "note": "+112 B per legacy listener call recorded as deferred candidate for the systematic allocation audit"},
            {"operation": "world setTime from region", "routed_us": 2.6, "native": "refused (Folia)"},
            {"operation": "block type other region async", "routed_us": 10.3, "routed_p95_us": 22, "alloc_bytes": 2008},
            {"operation": "task flood submit 5000x delay-1", "routed_submit_us": 1.9, "completion_p50_ms": 47.9, "completion_p99_ms": 51.5},
        ],
        "limitations": ["Second region anchored idle, not under full-roster contention",
                        "Sync teleport row dominated by teleportAsync machinery, not routing"],
    })

    # Internal TNT + technical benches from TechBench logs
    tech_runs = [
        ("bench-tech-1", "tnt-explosions-internal",
         ["baseline", "tnt-open-50", "tnt-buried-25", "tnt-cluster-125", "tnt-entities-300"]),
        ("bench-tech-4" if (lab / "bench-tech-4").exists() else "bench-tech-3",
         "rails-redstone-pistons-internal",
         ["baseline", "rails-loops-60", "rails-loops-180", "redstone-clocks-100",
          "redstone-clocks-300", "pistons-wall-100", "pistons-wall-300"]),
    ]
    for run_name, bench_id, labels in tech_runs:
        log = lab / run_name / "run" / "first.log"
        if not log.exists():
            print(f"skip {bench_id}: {log} missing")
            continue
        stats, live, craters = parse_stats(log.read_text(errors="replace"))
        results = []
        for label in labels:
            if label not in stats:
                continue
            row = {"scenario": label, **stats[label]}
            if label in live:
                row["live"] = live[label]
            if label in craters:
                row["crater"] = craters[label]
            results.append(row)
        payload = {
            **COMMON, "benchmark": bench_id, "decision": "no-patch-warranted",
            "fixture": "TechBench (dev/compat/bench_tech.py): built structures in one region; TNT ignited or contraptions running inside the measurement window",
            "source": f"lab {run_name}/run/first.log TECHBENCH lines (parsed)",
            "results": results,
            "limitations": ["Single region, one wire player, lab geometry",
                            "Liveness counts are single-instant samples, not cycle-accurate parity",
                            "Vanilla redstone update order, rail timing, piston order: not yet externally verified"],
        }
        if bench_id.startswith("tnt"):
            payload["parity"] = ["Crater air counts recorded per scenario in results[].crater"]
            payload["limitations"].append("Explosion block/resistance/exposure paths already carry Paper+Moonrise caches upstream (ExplosionBlockCache, cached rays)")
        else:
            payload["limitations"] += [
                "Liveness samples are deterministic and phase-locked to the (synchronized) observer clocks: identical counts across reruns. pistons_extended=0 at the sample instant in every run, so piston extension itself is unexercised/unverified by this fixture; piston-row CPU includes clocks and dust but piston motion is not isolated",
                "Minecarts bunch into trains on the loops (42/174 moving at the sample instant at 180 carts; 6 carts lost deterministically), so rail numbers price collision-heavy train traffic, not free-running single carts",
                "Lab and live SF both run redstone-implementation: VANILLA; measured dust cost is Mojang's DefaultRedstoneWireEvaluator, with Eigencraft/Alternate Current available only as behavior-changing operator config",
            ]
        write(out_dir, bench_id, payload)

    # External paired TNT (vanilla vs Sugarcane, identical RCON scenario)
    ext = {}
    for key, dirname in (("vanilla", "ext-vanilla8"), ("sugarcane", "ext-sugarcane9")):
        result_file = lab / dirname / "result.json"
        if result_file.exists():
            ext[key] = json.loads(result_file.read_text())
        else:
            print(f"skip external {key}: {result_file} missing")
    if ext:
        def slim(d):
            series = d.get("gametime_ticks_per_sec_series") or []
            return {
                "software_jar": d.get("software_jar"), "tnt": d.get("tnt"),
                "tick_instrument": d.get("tick_instrument"),
                "server_reported_avg_tick_ms_max": d.get("tick_query_ms_max"),
                "gametime_ticks_per_sec_min": d.get("gametime_ticks_per_sec_min"),
                "gametime_ticks_per_sec_median": round(statistics.median(series), 2) if series else None,
                "gametime_ticks_elapsed_in_window": d.get("gametime_ticks_elapsed"),
                "platform_stone_destroyed": d.get("platform_stone_destroyed"),
                "platform_stone_total": d.get("platform_stone_total"),
            }
        write(out_dir, "tnt-open-external", {
            **COMMON, "benchmark": "tnt-open-external", "decision": "no-patch-warranted",
            "fixture": "dev/compat/external_bench.py: identical RCON/console scenario against any jar - 49 primed TNT summoned on independent stone platforms, gametime tick-rate series + server-reported tick time where available, crater counted by surviving platform stone",
            "source": "lab ext-vanilla8/result.json + ext-sugarcane9/result.json (parsed)",
            "results": [{"software": k, **slim(v)} for k, v in ext.items()],
            "parity": ["Platform stone destroyed identical where measured (441/17787 both)"],
            "limitations": [
                "Ignitions issued sequentially over RCON, so explosions may spread across a few ticks - equivalent-workload comparison, not a single-tick spike measurement (see internal bench for spikes)",
                "Gametime sampling has jitter (series values can exceed 20/s); compare medians and elapsed ticks, not single minima",
                "Sugarcane/Folia has no vanilla `tick query`; its server-reported row is null by design, gametime series is the shared instrument",
                "Other server software (Paper, Purpur, Leaf, Folia, Canvas, UniverseSpigot, FlameMC): awaiting benchmark, no values recorded",
            ],
        })


if __name__ == "__main__":
    main()
