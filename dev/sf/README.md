# Sugarcane 26.4.1 plugin lab

> This branch targets Minecraft 26.4.1 and protocol 779. Use the matching Mojang JAR and extracted 26.4.1 libraries. Existing 26.4 results below describe earlier tests. See the [26.4.1 checks](../../docs/release-lines.md) for results on this branch.

Run from the fork root with JDK 25, Python 3.11+ and a new output directory. This lab copies only the four named jars, creates a fresh flat world and accepts one whitelisted synthetic client on loopback. Supply an already accepted Minecraft EULA, the matching Mojang server input and JetBrains annotations 26.1.0. Keep the output private. Never install the fixture plugin on a public server.

```sh
python3 -B dev/sf/check.py build/libs/sugarcane-26.4.1-canvas-dev.jar \
    "$MOJANG" "$EULA" "$PLUGINS" "$ANNOTATIONS" "$WORK/sf-probe"
```

For network isolation on Linux, run the command inside a network namespace with only the loopback interface up. The four originals in `$PLUGINS` are `mace-glitch-fix-1.3.1.jar`, `TradableClaimBlocks-1.0.jar`, `GriefPrevention3D-Universal-19.3.2.jar` and `ImageMOTD-1.1.0.jar`. The lab opts in the three legacy jars with the [reviewed profiles](../legacy/README.md). GriefPrevention3D uses its native Folia support.

The test checks the following behavior.

- Four concurrent server list requests receive the configured banner for protocol 774 and fallback text for protocol 779. Both report Minecraft 26.4. The banner fixture is precomputed and makes no upload requests.
- The player withdraws ten claim blocks and redeems the note. The balance goes from 300 to 290 and back to 300. No note remains in the inventory.
- Two synthetic melee events run on the player and victim's shared region. Only the glitched mace hit is cancelled. The fixture restores the block and removes the test animal.

Inspect `result.json` for the server and plugin hashes, client positions, checks and exit status. The [region tests](../region-tests/README.md) and [legacy scheduler tests](../legacy/README.md) cover different behaviors. This small lab does not establish production readiness, real combat packet behavior, crash-safe transactions, a live resource pack connection or compatibility with the rest of an installed plugin set.

Add `--teleport-veto` to exercise the optional player transfer bridge on a fresh run. The lab denies one Bukkit transfer, one native Canvas transfer and one redirect, then checks a successful transfer to x=4096. The test compares the server result, the exact numbers of listener calls, and the coordinates received by the client.
