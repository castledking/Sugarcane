# Compatibility checks on isolated copies

`boot.py` runs two boots of a fresh world. It keeps the same world for the second boot and verifies the plugin files before each start. It uses Linux Bubblewrap with a separate network namespace, a minimal filesystem, a clean environment and disposable server data. Do not mount a running server or copy credentials into the lab. Use Python 3.11+, PyYAML, OpenJDK 25 and an already accepted EULA. The local Java paths in `BOX` match the Arch Linux lab. Adjust the runtime paths for other distributions. The four region workers are checked for each Canvas run.

## Scheduler profile

Paper feature 0006 extends Sugarcane's existing Bukkit scheduler hook. The [execution model](../legacy/README.md#execution-model) explains the boundaries. No profile is installed by default. The opt-in test rules pin the ordered, uncompressed loader contents. The JSON evidence also records the whole-file SHA-256 for artifact comparisons. Never use a passing boot as an automatic admission rule.

```sh
python3 -B dev/compat/check_async.py "$CANVAS" "$MOJANG" "$EULA" "$LIBRARIES" "$TEMP/async"
```

Use the extracted server library tree for `LIBRARIES`. The test covers nested and repeated async callbacks, cancellation by ID and consumer, cleanup on disable, refusal of cross-plugin callbacks, refusal of implicit sync work from an async task, `callSyncMethod` and the existing synchronous profile. A separate native observer intentionally disables one test plugin. The test fails on a missing marker, even if Java exited cleanly.

## Stock GriefPrevention and EssentialsX

Supply [GriefPrevention 16.18.8](https://github.com/GriefPrevention/GriefPrevention/releases/tag/16.18.8) and [EssentialsX 2.22.0](https://github.com/EssentialsX/Essentials/releases/tag/2.22.0). `upstream-core.properties` is for these two lab inputs only. Use ordinary Paper-based Sugarcane and the 26.4 Canvas build with the same 26.4 Mojang input. New output directories are required.

```sh
python3 -B dev/compat/boot.py "$CANVAS" "$MOJANG" "$EULA" "$TEMP/strict" "$GP" "$ESS" --region
python3 -B dev/compat/boot.py "$PAPER" "$MOJANG" "$EULA" "$TEMP/control" "$GP" "$ESS" --players
python3 -B dev/compat/boot.py "$CANVAS" "$MOJANG" "$EULA" "$TEMP/profile" "$GP" "$ESS" \
  --region --profiles dev/compat/upstream-core.properties --players
python3 -B dev/compat/check_stock.py "$TEMP/control" "$TEMP/profile"
```

The last check currently returns 1 for incomplete parity. Two protocol 778 clients verify a 121-block claim, a successful break outside it, a denied break and restored block inside it, a saved balance of 37 and arrival after `/home` across 8,192 blocks. Both starts passed the claim and balance checks. Canvas refused a synchronous backup timer from an async connection event. The home command tried to retrieve a distant chunk synchronously and the client never arrived. The same Paper player did arrive. Both servers logged the EssentialsX unsupported-version diagnostic.

Run the four Essentials add-ons separately from the core comparison. AntiBuild blocks the unprivileged visitor even outside the claim on both servers. EssentialsSpawn requested work against another plugin's session during join on Canvas. No reload, combat or arbitrary integrations are certified.

## Reading the results

An enable line plus a disable line during normal shutdown is evidence of lifecycle progress. A jar can still have failed initialization, a missing service or a command error. Review both logs and run behavior checks. The comparison input in `flamemc.tsv` is the supplied advertised list. Keep the category repeats visible, compare version pins separately and keep adapted builds distinct. No third-party jars or server data are distributed here.
