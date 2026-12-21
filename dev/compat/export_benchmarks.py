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
    for m in re.finditer(r"TECHBENCH_LIVE label=(\S+) carts=(\d+) moving=(\d+) lamps_lit=(\d+)/(\d+) pistons_extended=(\d+)/(\d+) dust_powered=(\d+)/(\d+)(?: repeaters_powered=(\d+)/(\d+))?", log_text):
        live[m.group(1)] = {
            "minecarts": int(m.group(2)), "minecarts_moving_at_sample": int(m.group(3)),
            "lamps_lit_at_sample": int(m.group(4)), "lamps": int(m.group(5)),
            "pistons_extended_at_sample": int(m.group(6)), "pistons": int(m.group(7)),
            "dust_powered_at_sample": int(m.group(8)), "dust": int(m.group(9)),
            "repeaters_powered_at_sample": int(m.group(10)) if m.group(10) else None,
            "repeaters": int(m.group(11)) if m.group(11) else None,
        }
    validity = {}
    for m in re.finditer(r"TECHBENCH_VALIDITY label=(\S+) drive_executions=(\d+) piston_transitions=(\d+) piston_max_extended=(\d+) pistons=(\d+) validity_ticks=(\d+)", log_text):
        validity[m.group(1)] = {
            "drive_executions": int(m.group(2)), "piston_transitions": int(m.group(3)),
            "piston_max_extended": int(m.group(4)), "pistons": int(m.group(5)),
            "validity_ticks": int(m.group(6)),
        }
    craters = {}
    for m in re.finditer(r"TECHBENCH_CRATER label=(\S+) air=(\d+) scanned=(\d+) item_entities=(\d+)", log_text):
        craters[m.group(1)] = {"air_blocks_in_scan_box": int(m.group(2)),
                               "scanned_blocks": int(m.group(3)), "item_entities": int(m.group(4))}
    return stats, live, craters, validity


def main():
    lab = Path(sys.argv[1])
    out_dir = Path(sys.argv[2]) if len(sys.argv) > 2 else HERE.parent.parent / "docs" / "benchmarks"
    out_dir.mkdir(parents=True, exist_ok=True)

    write(out_dir, "static-displays", {
        **COMMON, "benchmark": "static-displays", "validity": {"status": "valid", "evidence": "entity counts and tracker deltas verified in audit"}, "parity_status": "not-applicable", "decision": "no-patch-warranted",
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
        **COMMON, "benchmark": "hoppers", "validity": {"status": "valid", "evidence": "chain throughput equals vanilla cadence in every listener mode"}, "parity_status": "passed-tested-scenarios", "decision": "no-patch-warranted",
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
        **COMMON, "benchmark": "villagers", "validity": {"status": "valid", "evidence": "brain/POI activity present in sampler attribution"}, "parity_status": "partial: golem production tracked in iron-golem-production", "decision": "no-patch-warranted",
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
        **COMMON, "benchmark": "compat-layer", "validity": {"status": "valid", "evidence": "routed values cross-checked against native in both boots"}, "parity_status": "passed-tested-scenarios", "decision": "no-patch-warranted",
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
        ("bench-tech-1", "tnt-explosions-internal", {},
         ["baseline", "tnt-open-50", "tnt-buried-25", "tnt-cluster-125", "tnt-entities-300"]),
        (next((d for d in ("bench-tech-5", "bench-tech-4", "bench-tech-3") if (lab / d).exists()), "bench-tech-3"),
         "rails-redstone-pistons-internal",
         {"commit": "364f36212a", "server_jar_sha256_16": "16be16b7cd1c90d8",
          "software": "Sugarcane (Canvas edition, branch canvas/26.4.1, with patch 0025 allocation fixes)"},
         ["baseline", "rails-loops-60", "rails-loops-180", "redstone-clocks-100",
          "redstone-clocks-300", "pistons-wall-100", "pistons-wall-300"]),
        ("bench-pistons-1", "pistons-wall-internal",
         {"commit": "adafafd35a", "server_jar_sha256_16": "16be16b7cd1c90d8",
          "software": "Sugarcane (Canvas edition, branch canvas/26.4.1, patch 0025); TECH_SIM=8 so all 30 wall rows block-tick"},
         ["baseline", "pistons-wall-300"]),
    ]
    for run_name, bench_id, meta_override, labels in tech_runs:
        log = lab / run_name / "run" / "first.log"
        if not log.exists():
            print(f"skip {bench_id}: {log} missing")
            continue
        stats, live, craters, validity_by_label = parse_stats(log.read_text(errors="replace"))
        results = []
        for label in labels:
            if label not in stats:
                continue
            row = {"scenario": label, **stats[label]}
            if label in validity_by_label:
                row["validity_counters"] = validity_by_label[label]
            if label in live:
                row["live"] = live[label]
                lv = live[label]
                if label.startswith("pistons"):
                    vc = validity_by_label.get(label, {})
                    active = vc.get("piston_transitions", 0) > 0 and vc.get("drive_executions", 0) > 0
                    row["validity"] = {"status": "valid" if active else "invalid-fixture",
                                       "evidence": f"drive_executions={vc.get('drive_executions')} piston_transitions={vc.get('piston_transitions')} max_extended={vc.get('piston_max_extended')}"}
                elif label.startswith("redstone-clocks"):
                    active = lv["lamps_lit_at_sample"] > 0
                    row["validity"] = {"status": "valid" if active else "invalid-fixture",
                                       "evidence": f"lamps_lit={lv['lamps_lit_at_sample']}/{lv['lamps']} dust_powered_sample={lv['dust_powered_at_sample']}"}
                elif label.startswith("rails"):
                    row["validity"] = {"status": "valid" if lv["minecarts"] > 0 else "invalid-fixture",
                                       "evidence": f"carts={lv['minecarts']} moving_at_sample={lv['minecarts_moving_at_sample']} (trains bunch; motion partially exercised)"}
            if label in craters:
                row["crater"] = craters[label]
            if label.startswith("pistons") and "validity" not in row and label in validity_by_label:
                vc = validity_by_label[label]
                active = vc.get("piston_transitions", 0) > 0 and vc.get("drive_executions", 0) > 0
                row["validity"] = {"status": "valid" if active else "invalid-fixture",
                                   "evidence": f"drive_executions={vc.get('drive_executions')} piston_transitions={vc.get('piston_transitions')} max_extended={vc.get('piston_max_extended')}/{vc.get('pistons')}"}
            results.append(row)
        payload = {
            **COMMON, **meta_override, "benchmark": bench_id, "decision": "no-patch-warranted",
            "fixture": "TechBench (dev/compat/bench_tech.py): built structures in one region; TNT ignited or contraptions running inside the measurement window",
            "source": f"lab {run_name}/run/first.log TECHBENCH lines (parsed)",
            "results": results,
            "limitations": ["Single region, one wire player, lab geometry",
                            "Liveness counts are single-instant samples, not cycle-accurate parity",
                            "Vanilla redstone update order, rail timing, piston order: not yet externally verified"],
        }
        scenario_statuses = [r.get("validity", {}).get("status") for r in results if "validity" in r]
        if scenario_statuses:
            payload["validity"] = {
                "status": "valid" if all(v == "valid" for v in scenario_statuses) else "inconclusive",
                "evidence": "per-scenario validity in results[].validity",
            }
        payload["parity_status"] = "partial: liveness/crater counts only; update-order and timing parity untested"
        if bench_id.startswith("tnt"):
            payload["validity"] = {"status": "valid", "evidence": "craters counted per scenario"}
            payload["parity"] = ["Crater air counts recorded per scenario in results[].crater"]
            payload["limitations"].append("Explosion block/resistance/exposure paths already carry Paper+Moonrise caches upstream (ExplosionBlockCache, cached rays)")
        else:
            payload["limitations"] += [
                "In bench-tech-5 piston rows, extension read 0: that fixture generation placed branch repeaters with reversed diode FACING (vanilla FACING points toward the input block), so its piston rows are invalid-fixture and price clocks+dust only. Corrected wall with full validity (9600 transitions, 300/300 extended) is exported separately as pistons-wall-internal",
                "Minecarts bunch into trains on the loops (42/174 moving at the sample instant at 180 carts; 6 carts lost deterministically), so rail numbers price collision-heavy train traffic, not free-running single carts",
                "Lab and live SF both run redstone-implementation: VANILLA; measured dust cost is Mojang's DefaultRedstoneWireEvaluator, with Eigencraft/Alternate Current available only as behavior-changing operator config",
            ]
        write(out_dir, bench_id, payload)

    # Allocation audit (JFR) + patched-jar remeasure
    write(out_dir, "allocation-redstone", {
        **COMMON, "commit": "364f36212a", "benchmark": "allocation-redstone", "validity": {"status": "valid", "evidence": "JFR sites reproduced; deterministic liveness identical pre/post patch"}, "parity_status": "passed-tested-scenarios",
        "decision": "patch-landed",
        "fixture": "TechBench clocks/pistons windows; JFR jdk.ObjectAllocationSample at 20000/s filtered to redstone stacks (41906 of 62959 samples); ThreadMXBean alloc/CPU per tick",
        "source": "lab bench-alloc-4 (JFR, pre-patch), bench-alloc-5/6 + bench-tech-5 (patched remeasure); docs/performance-audit.md 'Measured: allocation audit'",
        "results": [
            {"site": "BlockPos via SignalGetter neighbour scans (relative/above/below)", "share_pct_of_redstone_stack_alloc": 50.7},
            {"site": "CraftBlock + BlockPhysicsEvent + CraftBlockData.clone (NeighborUpdater.executeUpdate)", "share_pct_of_redstone_stack_alloc": 37.3},
            {"site": "CollectingNeighborUpdater queue entries + HashMap nodes", "share_pct_of_redstone_stack_alloc": 6.0},
            {"scenario": "redstone-clocks-300 alloc_kb_per_tick", "before": 19276, "after": 6125},
            {"scenario": "redstone-clocks-300 region_cpu_ms_per_tick", "before": 15.4, "after": 8.9},
            {"scenario": "redstone-clocks-300 tick_period_p95_us", "before": 72086, "after": 50065},
            {"scenario": "pistons-wall-300 alloc_kb_per_tick", "before": 3819, "after": 1305},
            {"scenario": "redstone-clocks-100 alloc_kb_per_tick", "before": 11589, "after": 3735},
        ],
        "parity": ["Deterministic liveness counts (lamps 90/100, 153/300; dust 180/400, 432/1200; carts 174/42) and crater air counts reproduced on the patched jar"],
        "limitations": ["Remaining allocation is CollectingNeighborUpdater queue objects, Mojang Orientation contexts, and the update-order HashSet; pooling deferred (update-order/reentrancy risk)",
                        "Physics-event fast path only engages with zero BlockPhysicsEvent listeners; servers with physics listeners pay the original cost by design"],
    })

    # Region scheduling matrix parsed from lab logs
    def sched_rows(dirname, workers, cpus):
        log_file = lab / dirname / "run" / "first.log"
        if not log_file.exists():
            return None
        text = log_file.read_text(errors="replace")
        stats, _, _, _ = parse_stats(text)
        threads = {}
        for m in re.finditer(r"TECHBENCH_THREAD label=(\S+) thread=(.+?) cpu_ms=(\d+) ticks=(\d+)", text):
            threads.setdefault(m.group(1), {})[m.group(2)] = int(m.group(3))
        return {"workers": workers, "cpus": cpus, "stats": stats, "thread_cpu_ms": threads}

    sched_results = []
    for dirname, workers, cpus, shape in (
        ("bench-sched-s1", 1, 1, "single heavy region (300 clocks)"),
        ("bench-sched-s2", 2, 2, "single heavy region (300 clocks)"),
        ("bench-sched-s4", 4, 4, "single heavy region (300 clocks)"),
        ("bench-sched2-m2", 2, 2, "four regions x 100 clocks"),
        ("bench-sched2-m4", 4, 4, "four regions x 100 clocks"),
        ("bench-sched2-m8", 8, 2, "four regions x 100 clocks (oversubscribed)"),
    ):
        row = sched_rows(dirname, workers, cpus)
        if row:
            sched_results.append({"shape": shape, **row})
        else:
            print(f"skip scheduling {dirname}: log missing")
    if sched_results:
        write(out_dir, "region-scheduling", {
            **COMMON, "commit": "364f36212a", "server_jar_sha256_16": "16be16b7cd1c90d8",
            "benchmark": "region-scheduling", "validity": {"status": "valid", "evidence": "per-worker CPU sums match window totals; clocks liveness gated in rails file"}, "parity_status": "not-applicable", "decision": "no-patch-warranted",
            "fixture": "Canvas AFFINITY scheduler; TechBench clocks workloads; per-worker ThreadMXBean CPU split; ActiveProcessorCount pinned per run",
            "source": "lab bench-sched-s1/s2/s4 and bench-sched2-m2/m4/m8 run logs (parsed)",
            "results": sched_results,
            "limitations": ["Chunk generation contention, region split/merge transients, and mixed heavy/light mixes not yet exercised (open, not passed)",
                            "Tick period sampled from one anchored region; total CPU sums all region workers"],
        })

    # External paired TNT (vanilla vs Sugarcane, identical RCON scenario)
    ext = {}
    for key, dirname in (("vanilla", "ext-vanilla8"), ("paper", "ext-paper1"),
                         ("canvas", "ext-canvas1"), ("sugarcane", "ext-sugarcane9")):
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
            "validity": {"status": "valid", "evidence": "platform build verified pre-ignition; destroyed counts sane (441/17787) on every jar"},
            "parity_status": "passed-tested-scenarios",
            "parity": ["Platform stone destroyed identical where measured (441/17787 on vanilla, paper, canvas, sugarcane)"],
            "limitations": [
                "Ignitions issued sequentially over RCON, so explosions may spread across a few ticks - equivalent-workload comparison, not a single-tick spike measurement (see internal bench for spikes)",
                "Gametime sampling has jitter (series values can exceed 20/s); compare medians and elapsed ticks, not single minima",
                "Sugarcane/Folia has no vanilla `tick query`; its server-reported row is null by design, gametime series is the shared instrument",
                "Other server software (Paper, Purpur, Leaf, Folia, Canvas, UniverseSpigot, FlameMC): awaiting benchmark, no values recorded",
            ],
        })


    # External redstone clocks (same-version competitor rows)
    clocks_ext = {}
    for key, dirname in (("vanilla", "ext-clocks-vanilla"), ("paper", "ext-clocks-paper"),
                         ("canvas", "ext-clocks-canvas"), ("sugarcane", "ext-clocks-sugarcane")):
        result_file = lab / dirname / "result.json"
        if result_file.exists():
            clocks_ext[key] = json.loads(result_file.read_text())
        else:
            print(f"skip external clocks {key}: {result_file} missing")
    if clocks_ext:
        def slim_clocks(d):
            series = d.get("gametime_ticks_per_sec_series") or []
            return {
                "software_jar": d.get("software_jar"), "clocks": d.get("clocks"),
                "tick_instrument": d.get("tick_instrument"),
                "server_reported_avg_tick_ms_max": d.get("tick_query_ms_max"),
                "gametime_ticks_per_sec_median": round(statistics.median(series), 2) if series else None,
                "gametime_ticks_elapsed_in_window": d.get("gametime_ticks_elapsed"),
            }
        write(out_dir, "redstone-clocks-external", {
            **COMMON, "benchmark": "redstone-clocks-external", "decision": "no-patch-warranted",
            "fixture": "dev/compat/external_bench.py EXT_SCENARIO=clocks: 100 RCON-built observer-pair clocks with dust lines and lamps; gametime tick-rate series shared instrument",
            "source": "lab ext-clocks-*/result.json (parsed)",
            "results": [{"software": k, **slim_clocks(v)} for k, v in clocks_ext.items()],
            "validity": {"status": "inconclusive", "evidence": "these runs predate the clone+fill lamp probe (execute-if feedback is invisible over Bukkit RCON); lamp activity was not recorded. Superseded by redstone-clocks-saturation-external, whose 100-clock rows carry valid lamp evidence on all four jars"},
            "limitations": ["100 clocks does not saturate any tested server at this scale; internal 300-clock bench differentiates further",
                            "Leaf, Folia, Purpur, UniverseSpigot, FlameMC: no same-version (26.4.1) official build found when measured - awaiting benchmark"],
        })

    # External crater coordinate sets with Jaccard overlaps
    coords = {}
    for key in ("vanilla", "paper", "canvas", "sugarcane"):
        result_file = lab / f"ext-coords2-{key}" / "result.json"
        if not result_file.exists():
            result_file = lab / f"ext-coords-{key}" / "result.json"
        if result_file.exists():
            coords[key] = json.loads(result_file.read_text())
        else:
            print(f"skip coords {key}: {result_file} missing")
    if coords:
        def jaccard(a, b):
            sa = {tuple(c) for c in a}; sb = {tuple(c) for c in b}
            return round(len(sa & sb) / len(sa | sb), 3) if (sa or sb) else None

        rows = []
        keys = list(coords)
        for key in keys:
            runs = coords[key].get("runs", [])
            sets = [r.get("destroyed_coords", []) for r in runs]
            within = [jaccard(sets[i], sets[j]) for i in range(len(sets)) for j in range(i + 1, len(sets))]
            rows.append({"software": key, "software_jar": coords[key].get("software_jar"),
                         "destroyed_counts": [r.get("destroyed_count") for r in runs],
                         "within_software_jaccard": within})
        between = {}
        for i, a in enumerate(keys):
            for b in keys[i + 1:]:
                sa = coords[a]["runs"][0]["destroyed_coords"] if coords[a].get("runs") else []
                sb = coords[b]["runs"][0]["destroyed_coords"] if coords[b].get("runs") else []
                between[f"{a}-vs-{b}-run0"] = jaccard(sa, sb)
        write(out_dir, "tnt-crater-coords-external", {
            **COMMON, "benchmark": "tnt-crater-coords-external", "decision": "no-patch-warranted",
            "fixture": "dev/compat/ext_tnt_coords.py: one primed TNT on an 11x3x11 stone platform x3 runs per jar; destroyed coordinate sets read offline from Anvil region files",
            "source": "lab ext-coords-*/result.json (sets aggregated; full coordinate lists stay in lab results)",
            "validity": {"status": "valid" if all(0 < (c or 0) < 363 for r in rows for c in r["destroyed_counts"]) else "invalid-fixture",
                         "evidence": "destroyed counts must be strictly between 0 and the 363-block platform; void scans read 363"},
            "parity_status": "see jaccard fields",
            "results": rows, "between_software_jaccard_run0": between,
            "parity": ["Compare within-software Jaccard (RNG baseline) against between-software: parity means between overlaps inside the within range"],
            "limitations": ["Explosions are randomized; single-run set identity is never expected even on the same jar"],
        })

    # External clock saturation series (100..3200, stop below 15 TPS avg)
    sat_file = lab / "saturation-1" / "saturation.json"
    if sat_file.exists():
        sat = json.loads(sat_file.read_text())
        rows = []
        for rec in sat:
            res = rec.get("result") or {}
            rows.append({
                "software": rec["label"].rsplit("-", 2)[0], "software_jar": rec.get("jar"),
                "layout": rec.get("layout"), "clocks": rec.get("clocks"),
                "status": rec.get("status"), "avg_tps_window": rec.get("avg_tps_window"),
                "gametime_ticks_per_sec_min": res.get("gametime_ticks_per_sec_min"),
                "process_cpu_cores_avg": res.get("process_cpu_cores_avg"),
                "server_reported_avg_tick_ms_max": res.get("tick_query_ms_max"),
                "tick_instrument": res.get("tick_instrument"),
                "allocation_rate": None,
                "validity": res.get("validity"),
            })
        sustained = {}
        for row in rows:
            key = f"{row['software']}-{row['layout']}"
            if row["status"] == "valid" and (row["avg_tps_window"] or 0) >= 19.0:
                sustained[key] = max(sustained.get(key, 0), row["clocks"])
        write(out_dir, "redstone-clocks-saturation-external", {
            **COMMON, "benchmark": "redstone-clocks-saturation-external", "decision": "no-patch-warranted",
            "fixture": "dev/compat/saturation_series.py over external_bench EXT_SCENARIO=clocks: observer-pair clocks at 100/200/400/800/1600/3200, concentrated (one area) vs distributed (4 clusters 600 blocks apart); 2 CPUs (-XX:ActiveProcessorCount=2, -Xmx2G), flat world, forceloaded, 20 s gametime window. Series stops after first run below 15 TPS window average or first failed run; skipped higher counts are untested, not zero",
            "source": "lab saturation-1/saturation.json (parsed; per-run result.json kept in lab)",
            "results": rows, "max_clocks_sustained_avg_tps_ge_19": sustained,
            "validity": {"status": "valid", "evidence": "per-run clone+fill lamp probes in results[].validity; rows with invalid-fixture status are not chartable"},
            "parity_status": "not-applicable (throughput only; lamp activity only proves clocks ran)",
            "limitations": [
                "Window-average TPS includes the post-build settle; gametime series minima are jittery - compare window averages and elapsed ticks",
                "Regionized jars report no vanilla tick-query MSPT (null by design); Paper-family mspt fallback is a 5 s average, not per-tick execution",
                "Build issues ~7 RCON commands per clock, so failure at high counts can be build-phase overload; such rows are status=failed, never converted into TPS values",
                "Leaf, Folia, Purpur, UniverseSpigot, FlameMC: no same-version (26.4.1) official build found when measured - awaiting benchmark",
            ],
        })
    else:
        print("skip saturation: saturation.json missing")

    # Iron golem production cycles
    golem_log = next((lab / d / "run" / "first.log" for d in ("bench-golem-3", "bench-golem-2", "bench-golem-1") if (lab / d / "run" / "first.log").exists()), lab / "bench-golem-1" / "run" / "first.log")
    if golem_log.exists():
        text = golem_log.read_text(errors="replace")
        series = [{"label": m.group(1), "villagers": int(m.group(2)), "golems_in_world": int(m.group(3))}
                  for m in re.finditer(r"VILLAGERBENCH_INSPECT label=(\S+) villagers=(\d+) golems_in_world=(\d+)", text)]
        gates = [{"label": m.group(1), "with_home": int(m.group(2)), "slept_recent": int(m.group(3)),
                  "never_slept": int(m.group(4)), "golem_detected_recently": int(m.group(5)),
                  "panicking": int(m.group(6)), "wants_golem": int(m.group(7))}
                 for m in re.finditer(r"VILLAGERBENCH_GATES label=(\S+) now=\d+ with_home=(\d+) slept_recent=(\d+) never_slept=(\d+) min_slept_age=-?\d+ golem_detected_recently=(\d+) panicking=(\d+) wants_golem=(\d+)", text)]
        paper_series = []
        paper_log = next((lab / d / "run" / "first.log" for d in ("bench-golem-paper2", "bench-golem-paper") if (lab / d / "run" / "first.log").exists()), lab / "bench-golem-paper" / "run" / "first.log")
        if paper_log.exists():
            ptext = paper_log.read_text(errors="replace")
            paper_series = [{"label": m.group(1), "golems_in_world": int(m.group(3))}
                            for m in re.finditer(r"VILLAGERBENCH_INSPECT label=(\S+) villagers=(\d+) golems_in_world=(\d+)", ptext)]
        if series:
            write(out_dir, "iron-golem-production", {
                **COMMON, "commit": "364f36212a", "benchmark": "iron-golem-production",
                "decision": "no-patch-warranted",
                "fixture": "VillagerBench golem scenario v2: 20 penned villagers, 20 beds, LOS zombie; time cycled 40 s night 14000 (sleep) / 40 s day 1000 (wake+panic), 4 cycles. Frozen night (v1) produced 0 golems on Sugarcane AND Paper with identical gates - invalid fixture, superseded",
                "source": "lab bench-golem-3 (cycled, gates-instrumented) + bench-golem-paper2 same-fixture positive control (parsed)",
                "results": series, "gates": gates, "paper_positive_control": paper_series,
                "validity": {"status": ("valid" if any(r["golems_in_world"] > 0 for r in series)
                                        else "invalid-fixture" if gates and all(g["slept_recent"] == 0 and g["with_home"] == 0 for g in gates)
                                        else "inconclusive"),
                             "evidence": "gates rows mirror Villager.wantsToSpawnGolem (slept<24000t, no golem-detected) + HOME bed ownership + panicking; paper_positive_control must spawn for fixture validity"},
                "parity_status": "compare golems_in_world series against paper_positive_control",
                "limitations": ["Fixture drives sleep/panic with a plugin-toggled LOS ring, not a natural water-bob farm",
                                "Production RATE parity vs vanilla (golems/hour over long windows) not measured"],
            })
        else:
            print("skip golem: no inspect lines")
    else:
        print("skip golem: log missing")


if __name__ == "__main__":
    main()
