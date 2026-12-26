# Feature roadmap (canvas/26.4.1)

Written 2026-12-25. The wish list comes from screenshots of three paid server forks: Better Multithreaded, Llama and
Prism. No public page or source for them turned up, so their numbers and descriptions are sellers' claims that nobody
here has reproduced. This page compares the list with what is in this branch and sets an order. No code from those forks
is used. If one is bought, check its license before reading its source for this project.

The rules in [performance-audit.md](performance-audit.md) stay: measure before and after, say what changes for players,
and never trade world safety or thread safety for speed.

## Already here

| Asked for | Today |
| --- | --- |
| Regions that split by themselves | Yes. A region splits as soon as its loaded areas no longer touch. A crowd in one place is one connected area and stays one region |
| Clickable `/tps` | Yes. Click a region to teleport, click a world for its busiest regions. A split button would do nothing useful, because everything that can split already has |
| Moving worlds between Paper, Folia and Sugarcane | Yes, for the same Minecraft version. Worlds stay in the normal Anvil format, so there is nothing to convert |
| Hide ores | Yes. Paper's anti-xray |
| One write per player per tick | Partly. Packets sent close together are already handed over as one batch |
| Hopper caching | Paper and Canvas cover the safe part. [Measured](performance-audit.md): no patch warranted |
| Redstone positions | Neighbour scans no longer allocate. The rest was measured: no patch warranted |
| Explosion caching | In Paper and Moonrise. Measured: no patch warranted |
| Faster villagers | Point-of-interest searches and sensors are done. A food scan is a few item reads and needs a measurement first |

## New: `/sugarcane`

| Command | What it does |
| --- | --- |
| `status`, `regions [world]` | Threads, memory and the busiest regions with their players, entities, chunks and size |
| `network` | Unsent data per player. This is the number a send limit would act on |
| `doctor [export\|clear]` | Slow regions, plugins that did not load, and every plugin action the compatibility layer refused, with the reason. The export has no player names, addresses or coordinates |
| `find`, `get`, `set`, `reload` | All options in `canvas-server.yml`, `canvas-worlds.yml`, `paper-global.yml` and `paper-world-defaults.yml`. That covers Sugarcane's, Paper's and Folia's settings. A bad value leaves the file and the server as they were |
| `menu` | The same settings as a game menu. Its buttons run the commands above |

Each part has a `sugarcane.command.<part>` permission. Secrets are never shown or accepted. Lists and per-world files
are not editable yet. Settings that are only read at startup are saved and marked.

`/canvas reload` had a hazard that this fixes: changing the barrel or ender chest rows, or the keepalive mode, under
loaded containers and connected players. Those three now wait for a restart.

## Next

### 1. A crowd benchmark

Done: [dev/crowd](../dev/crowd/README.md) runs two armies of bots on Folia and Sugarcane under the same conditions, which
follow the ones on the sellers' picture. The first run found that the locator bar halved the TPS at 250 players. That is
fixed, and 250 now run at 20 TPS. At 500 the network threads are full on both servers and players time out, so the
network comes next. The recorded 1,000 bot fight with a camera comes last, as planned.

### 2. Network

Done: viewers no longer get attributes that did not change, which was more than a quarter of the traffic in a fight.
What an entity does in a tick is encoded once and copied for every viewer. With 500 bots that took the server from 9.5
to about 14 TPS, and from 3.4 network cores to 1. Players whose packets a
plugin looks at only get part of that: about 8 to 10 TPS, and the network threads stay full.
More network threads (`misc.netty-threads`) are not a fix. With 500 bots, 8 threads sent about a quarter more than 4 and
used twice the CPU. See the [measurements](../dev/crowd/README.md#the-network-2026-12-25).

The lag shield is done too. A player whose connection cannot keep up gets chunks as they fit, and fewer moves, sounds and
particles, instead of an ever longer queue. Blocks, chat and inventories are never dropped. It also helps when the network
threads are full because of packet plugins. See the [check](../dev/compat/README.md#slow-connections-on-canvas-2641) and
the [measurements](../dev/crowd/README.md#slow-connections-2026-12-25).

Chunks are compressed on worker threads. The first idea was to build their packets there as well, but a measurement showed
that this is not where the time goes: building one takes the region 7 to 18 µs, and compressing it took a network thread
140 µs. A chunk that is sent again without a change is not compressed again. See the
[check](../dev/compat/README.md#chunks-compressed-by-workers-on-canvas-2641) and the
[measurements](../dev/crowd/README.md#travelling-players-2026-12-26).

| Next | Idea | Today | Plan |
| --- | --- | --- | --- |
| 1 | Lag shield behind proxies | It only notices late answers, after 1.5 seconds | Let the game confirm chunks, as it does on a vanilla server |

### 3. One crowded region on several cores

Entity tracking and other read-only work can be split over helper threads while the region that owns the data waits for
its own helpers. Nothing else ticks that data meanwhile, so ownership does not change. Plugin events stay on the region
thread. This is the only item that can move the crowd numbers a lot, and the riskiest one.

### 4. Hide bases, chests and players

Chests, spawners and other block entities, and entities behind walls, are sent as soon as their chunk is. Holding them
back until they could be seen stops ESP and base finders. It needs a visibility check that is cheap and never hides
something a player can see, so it starts off by default.

### 5. Limits that change gameplay

Off by default, each with its own section and clear text: entity limits per chunk, redstone limits, item cleanup, mob
stacking, vehicle limits, ability limits, a work budget that lowers simulation distance under load, resting far items
and mobs, and crystal combat tuning. Paper already has entity limits per chunk for saving, activation ranges, item and orb
merging, despawn ranges, explosion and collision options. Check those before adding another.

A plugin covers much of this today. LagFixer 1.7.2 (its Folia build) runs on this branch and has modules for entities, redstone,
item cleanup, abilities, explosions and vehicles. Only its cleanup, menu and monitor were tested here.

### 6. Smaller ideas

| Idea | Note |
| --- | --- |
| Spawn planning off the region | Paper already spreads spawning per player. Measure the share it takes first |
| Iron golem check, goal selectors, item movement, heightmaps, keepalive spreading | Each is small. Take them one at a time with a before and after, and drop the ones that do not show |
| Profiles with a preview and a confirm step | Fits on top of `/sugarcane set` |
| Plugin CPU share, lag spikes, network history | spark has the data. A short summary in `/sugarcane` is enough |
| Anti-bot | Login limits, address lists and a check that only runs during an attack |
| Backups, and restoring one plugin's folder | A plugin can do this without touching the server |
| Crash reports that only blame a plugin that was blocking | The watchdog already has the stack. Name a plugin only when its code is in the stuck thread |
| A smaller world format | Saves disk space, but Paper and Folia cannot open such a world until it is converted back. Late, optional and off |

## Needs a decision: main thread for unpatched plugins

Prism says that a plugin not made for Folia gets a main thread, and that any region it touches is lent to it while the
others keep ticking. That is a wait across regions. This branch refuses those on purpose:

- Two such plugins, or one and a teleport, can wait for each other. The server then stops.
- Every plugin call that touches a busy region pauses that region, so the plugin's lag comes back for everyone near it.
- The plugin's own code between two calls can still see half of a change made by another region.

It would let many plugins run that are refused today. If it is wanted, the safe shape is a per-plugin switch that is off by
default, says so in `/sugarcane doctor`, has a time limit on each wait, and never applies to a plugin that has a reviewed
adapter. ShreddedPaper's narrower variant is described in
[performance-research-shreddedpaper.md](performance-research-shreddedpaper.md).
