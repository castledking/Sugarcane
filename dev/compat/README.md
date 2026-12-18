# Compatibility checks on isolated copies

`boot.py` runs two boots of a fresh world. It keeps the same world for the second boot and verifies the plugin files before each start. It uses Linux Bubblewrap with a separate network namespace, a minimal filesystem, a clean environment and disposable server data. Do not mount a running server or copy credentials into the lab. Use Python 3.11+, PyYAML, OpenJDK 25 and an already accepted EULA. The local Java paths in `BOX` match the Arch Linux lab. Adjust the runtime paths for other distributions. The four region workers are checked for each Canvas run.

## Scheduler profile

The [chat test](ChatProbe.java) opens two protocol 778 clients 8,192 blocks apart in a disposable world. It checks the owner of each immediate reply on first boot and restart. It also requires refusal of delayed and repeating replies, attempts to inherit a sender through a detached async job and the same forwarding attempts under the other profiles. The test runs as part of `check_async.py`.

Paper feature 0007 adds an optional bridge for a Bukkit plugin that already declares `folia-supported: true` but still calls asynchronous Bukkit timers. Set `PluginName=async-only:<fingerprint>` in `config/sugarcane-legacy.properties` on a disposable copy. Use the exact plugin name and the output of `dev/legacy/fingerprint.py`. This is a separate opt-in from the profiles for unmarked plugins. External library lists and custom loaders are excluded. A stale pin leaves normal native admission intact and grants no bridge.

The [probe](check_async.py) checks a native plugin with and without an exact pin. It verifies startup, nested asynchronous scheduling, refusal of synchronous scheduling, cleanup on disable and restart. A third boot deliberately supplies a mismatched native pin and an exact async-only pin for an unmarked plugin. The first remains native and the second must fail admission.

Paper feature 0006 extends Sugarcane's existing Bukkit scheduler hook. The [execution model](../legacy/README.md#execution-model) explains the boundaries. No profile is installed by default. The opt-in test rules pin the ordered, uncompressed loader contents. The JSON evidence also records the whole-file SHA-256 for artifact comparisons. Never use a passing boot as an automatic admission rule.

```sh
python3 -B dev/compat/check_async.py "$CANVAS" "$MOJANG" "$EULA" "$LIBRARIES" "$TEMP/async"
```

Use the extracted server library tree for `LIBRARIES`. The test covers nested and repeated async callbacks, cancellation by ID and consumer, cleanup on disable, refusal of cross-plugin callbacks, refusal of implicit sync work from an async task, `callSyncMethod` and the existing synchronous profile. A separate native observer disables both the legacy and pinned native probes. Each queues a delayed callback in its own disable event, so slow startup cannot let the timer expire before the test begins. The observer checks for leftover tasks after the deadline. The test fails on a missing marker, even if Java exited cleanly.

### Asynchronous submissions from a plugin worker

The 26.4 probe checks that worker submissions fail during `onLoad`, that `cancelTasks(plugin)` clears an enabled plugin’s queued work, and that a separate plugin thread can then submit a one-shot async task. The opt-in worker profile must run it on Folia's async scheduler. The older profile must refuse the same request. The worker exercises both a direct scheduler call and `BukkitRunnable.runTaskAsynchronously`. The observer tries to reuse both kinds of callback from the other plugin. It must be refused even though the callback classloader matches. Delayed, repeating and synchronous worker requests fail. Disabling the plugin must remove its queued tasks. See [the profile rules](../legacy/README.md#execution-model).

### Datapack discovery

Use one line per exact [reviewed pack](../legacy/README.md#reviewed-paper-datapacks) in a separate test file. For example, to check two previously reviewed jars on 26.4, run the following from the fork root with private paths and an unused work directory.

```sh
printf '%s\n' craft-elytras=reviewed mine-glass-without-silk-touch=reviewed > "$TEMP/packs.properties"
python3 -B dev/compat/boot.py "$CANVAS" "$MOJANG" "$EULA" "$TEMP/packs-strict" \
  --region "$ELYTRA" "$GLASS"
python3 -B dev/compat/boot.py "$CANVAS" "$MOJANG" "$EULA" "$TEMP/packs-review" \
  --region --profiles "$TEMP/packs.properties" "$ELYTRA" "$GLASS"
```

Compare the two starts and the enabled pack IDs in the stopped world's `level.dat`. Check for parser errors independently of plugin startup. The separate player exercise grants and removes `craft_elytra:elytra` across a restart and compares bare-hand glass drops with both strict mode and the Paper control. Tests use fresh worlds. The helper does not install anything on a live server.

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

## BetterRTP player comparison

The [position probe](rtp_players.py) requires the exact BetterRTP 3.4.2-1 archive alone. Use `RTP` for that JAR and `CONFIG` for its unmodified `plugins/BetterRTP/config.yml` generated in a warmed, isolated Paper copy. The runner verifies both hashes and creates an empty data directory in a new disposable world. Use a private profile for this reproduction only. This plugin still attempts a synchronous remote chunk read.

```sh
printf '%s\n' 'BetterRTP=owner-and-async:8323e439394c4f6d086fd00feeef42d135d2c401ac2c7bb7ddaa0449a981c22a' > "$TEMP/rtp.properties"
python3 -B dev/compat/boot.py --rtp-config "$CONFIG" \
  "$PAPER" "$MOJANG" "$EULA" "$TEMP/rtp-paper" "$RTP"
python3 -B dev/compat/boot.py --region --profiles "$TEMP/rtp.properties" \
  --rtp-config "$CONFIG" --rtp-no-queue "$CANVAS" "$MOJANG" "$EULA" "$TEMP/rtp-review" "$RTP"
python3 -B -m unittest discover -s dev/compat -p 'test_boot.py'
```

Repeat the second command in a new directory without `--rtp-no-queue` for the default queue. Two operator clients start 8,192 blocks apart and issue `/betterrtp:rtp`. Check `first.rtp` and `restart.rtp` in `result.json`. Require both clients connected and both `landed` values true after each command. The runner preserves failed arrivals for comparison. Check saved positions, task errors and SQLite warnings separately even after a clean shutdown. This probe does not test permissions, fees or landing safety.

The [log tests](test_boot.py) cover numbered Bukkit tasks, unnumbered Folia tasks and command exceptions. Attribute a failure only to the named plugin. A grouped run can include both working and failing plugins.

## Command rewards and menus on 26.4

[check_rewards.py](check_rewards.py) uses two [non-operator clients](reward_players.py) 8,192 blocks apart. It repeats each reward twice per boot and reads both saved inventories after each shutdown. Each server gets a fresh world and one restart. Install Python `nbtlib` in the test environment.

Prepare a private `INPUTS` directory with the following files. Keep all licensed builds and caches outside this repository.

- Under `plugins/`, provide the pinned AdvancedKits 1.25.20, DailyRewardsPlus 1.4.8 and EcoSkills 2026.50 builds. Include Vault, ProtocolLib, PacketEvents, PlaceholderAPI, EssentialsX, LuckPerms, a 26.4-compatible eco and EcoEnchants. The original experiment used a private eco port. Compare the helper digests in both result files.
- Include unedited generated defaults at `plugins/AdvancedKits/kits.yml` and `plugins/DailyRewardsPlus/Rewards.yml`. The script verifies their hashes before adding a one-snowball console reward with a one-hour cooldown and a day-one diamond in slot zero.
- Stage the dependency caches under `plugins/AdvancedKits/libraries`, `plugins/LuckPerms/libs` and `libraries`. Include eco's Maven POMs and transitive JARs. Use reviewed `owner-and-async` fingerprints for DailyRewardsPlus and Essentials in the fork's private profile file.

```sh
python3 -B dev/compat/check_rewards.py "$PAPER" "$MOJANG" "$EULA" "$INPUTS" "$TEMP/paper-rewards"
python3 -B dev/compat/check_rewards.py "$CANVAS" "$MOJANG" "$EULA" "$INPUTS" "$TEMP/fork-rewards" --profiles "$PROFILES"
```

Inspect `first.rewards` and `restart.rewards` in each `result.json`. A successful run requires exactly one kit use, a saved cooldown, one snowball, one diamond, both daily clicks and a populated skills screen on each start. The original fork run exited 1 after both boots. The kit consumed a use before console dispatch failed, and unowned callbacks prevented the daily menu from opening. Paper retained both items exactly once. The skills screen opened on both servers. Skill progression, kit item files and the wider helper feature set are outside this test.

## Reading the results

An enable line plus a disable line during normal shutdown is evidence of lifecycle progress. A jar can still have failed initialization, a missing service or a command error. Review both logs and run behavior checks. The comparison input in `flamemc.tsv` is the supplied advertised list. Keep the category repeats visible, compare version pins separately and keep adapted builds distinct. No third-party jars or server data are distributed here.

If a plugin explicitly logs its own `Name | Status: Disabled` banner before shutdown, the assessor records `reported_disabled` and counts the service as failed even if Bukkit retained the plugin container.

## McGit 1.1.0

The [McGit harness](check_mcgit.py) runs the exact native-Folia JAR alone on 26.4. Use fresh directories. The server only sees a temporary file remote inside the same isolated namespace. No real credentials, player files, existing repositories or external pushes are used.

```sh
for mode in offline push missing; do
    python3 -B dev/compat/check_mcgit.py "$CANVAS" "$MOJANG" "$EULA" "$TEMP/mcgit-fork-$mode" "$MCGIT" --region --mode "$mode"
    python3 -B dev/compat/check_mcgit.py "$PAPER" "$MOJANG" "$EULA" "$TEMP/mcgit-paper-$mode" "$MCGIT" --mode "$mode"
done
```

The generic two-boot test on defaults reached shutdown twice per server but final backup failed every time with no repository URL. With a disposable file URL, both servers committed a synthetic configuration manually and on shutdown twice each. The first tag restored to a separate folder, the active file stayed unchanged and the sample password was masked. Reload and doctor ran on both starts. The `offline` case disables auto-push. The `push` case supplies a dummy token for the local file remote. The `missing` case expects the local commits to succeed and push to fail with the remote still empty. The checks do not cover GitHub, online authentication, player actions, update checks or network coordination.

## Teleport material tests

Use Java 25 and fresh output directories. The [snapshot option](../legacy/README.md#destination-materials-for-a-reviewed-listener) uses the digest of the exact native listener. The first command compiles two small native plugins and runs a synthetic visitor on a disposable flat world twice. Its error log **intentionally** includes one failing pinned event and refused remote actions. The harness checks the outcome of each rejection, a changed destination block, player retirement and actual client arrival.

```sh
python3 -B dev/compat/check_teleport.py "$CANVAS" "$MOJANG" "$EULA" "$LIBRARIES" "$TEMP/transfer"
for mode in off mismatch on; do
    python3 -B dev/compat/check_reader.py "$mode" "$CANVAS" "$MOJANG" "$EULA" "$LIBRARIES" "$TEMP/reader-$mode" "$PLUGIN" "$DEPENDENCY"
done
```

The second command tests one supplied native Bukkit listener with optional dependencies in isolated copies. The `off` and `mismatch` runs are negative controls. Inspect `first.transfer` and `restart.transfer` in each `run/result.json`. Require client and server arrival, the intended listener enabled, positive material reads and zero ownership or listener errors before crediting that listener path. A zero-read transfer does not exercise the snapshot. The script records failures without relaxing any server checks. It does not certify unrelated plugin features.
