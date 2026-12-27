# Crowd fight

Two armies of bots join, line up and fight in one place. One crowd is always one region, so this shows what a single region can carry and what the players in it see. It runs Folia and Sugarcane under the same conditions.

```sh
# Once per server: unpack it into its own folder, with Mojang's jar in cache/
java -Dpaperclip.patchonly=true -jar server.jar

python3 -B dev/crowd/crowd.py "$EULA" "$TEMP/crowd" \
    folia-26.3="$FOLIA" sugarcane-26.3="$SUGARCANE" sugarcane-26.3-nobar="$SUGARCANE",no-locator-bar --sizes 100,250 --rounds 3
```

Options go after a comma: `no-locator-bar`, `network-threads=8` (Paper's `misc.netty-threads`, 4 by default), `files=<folder>` for more configuration files, and `java=<flag>`. With `java=-Dcrowd.hook=true` the test plugin hooks every bot's connection, like ProtocolLib and PacketEvents do for every player.

`--slow 25:400` lets 25 of the bots receive only 400 kbit/s, like players with a bad connection. Their results are listed on their own, in the `slow_` fields.

`--travel <folder>` lets the bots fly across normal terrain instead of fighting, 1.5 blocks per tick back and forth. That is about 36 new chunks per second for each of them. The terrain is made on the first run and kept in that folder, and the whole strip stays loaded, so this measures how chunks are sent and not how they are made.

`--awake` runs loops with the lowest priority on the server's CPUs, so that they never slow down to save power. Use it when two servers do not need the same amount of CPU. Without it, the one with less work can look slower.

Each result is one line of JSON, and the raw numbers are saved next to it. `--profile` also records a flight recording of the largest size.

## Conditions

These follow the ones printed on a paid fork's comparison picture, so that the results can be put next to it:

- The server may use 12 threads (`--server-cpus`) and 8 GB of memory. The bots run on the other threads of the same machine.
- Default settings, a flat world, view distance 8, and 16 bots joining per second. Compression is on, as on a real server.
- One small [plugin](CrowdProbe.java) hands out iron swords and diamond armor, moves the bots to their rows, and stops the last hit from killing. Damage, knockback and armor wear are normal.
- No network. Everything happens inside one sandbox on this machine.

The [bots](Swarm.java) act like game clients: they send 20 moves per second whatever the server does, walk to the nearest enemy, circle it and hit it about every 0.65 seconds. They do not apply knockback to themselves.

## Reading a result

| Field | Meaning |
| --- | --- |
| `tps`, `ms_mean`, `ms_p50`, `ms_p95` | Speed of the region that owns the fight, and its own tick times. 50 ms is the limit for 20 TPS |
| `updates_seen` | How often per second a player sees each other player move. Between 11 and 15 when nothing is late, more in larger fights. **Compare this before TPS.** A server can hold 20 TPS and still show everyone late |
| `ping_p50`, `ping_p95` | Milliseconds until the server's network threads answer a client |
| `network_cores` | CPU cores that the network threads used. There are 4 by default, so close to 4 is full |
| `mbit_per_bot` | Traffic to each player |
| `chunks_per_second`, `chunks_late_percent` | With `--travel`: chunks that all bots got together, and how often a bot flew towards a chunk 7 ahead that had not arrived |
| `unsent_mb`, `most_unsent_mb` | Data that waited in the server's memory, for all players and for the one with the most |
| `other_cores` | CPU cores that everything else on the machine used meanwhile |
| `yardstick_us` | How long the region thread took for a calculation that is always the same. When it differs between two servers, the CPU was not equally fast, and their tick times cannot be compared |

Do not use a result when `moved` is well below `here`, when `radius` and `bot_radius` differ, or when `bot_tps` is below 20 or `busiest_reader` is close to 1. The first two mean that the server lost track of bots, the others that the bots were too slow. Only compare results with a similar `other_cores`: a compiler or a game running next to the benchmark slows the servers down, and not all of them equally.

## Results, 2026-12-27

Sugarcane 26.4.1 build 16 against Folia 26.3 build 31, still the newest Folia. Means of two rounds, with the order turned around in the second. Nobody lost the connection.

| Bots | Server | TPS | Tick, mean | Tick, p95 | Updates seen per second | Ping, median | Network cores used | Traffic per player |
| --- | --- | --- | --- | --- | --- | --- | --- | --- |
| 100 | Folia 26.3 | 20.0 | 15 ms | 55 ms | 11.2 | 0 ms | 1.3 | 0.49 Mbit/s |
| 100 | **Sugarcane** | 20.0 | 4 ms | 8 ms | 11.6 | 0 ms | 0.1 | 0.38 Mbit/s |
| 250 | Folia 26.3 | 19.6 | 21 ms | 76 ms | 3.9 | 155 ms | 3.5 | 0.97 Mbit/s |
| 250 | **Sugarcane** | 20.0 | 15 ms | 24 ms | 13.8 | 0 ms | 0.4 | 1.12 Mbit/s |
| 500 | Folia 26.3 | 11.4 | 86 ms | 315 ms | 0.6 | 520 ms | 3.4 | 0.44 Mbit/s |
| 500 | **Sugarcane** | 20.0 | 27 ms | 37 ms | 14.7 | 0 ms | 0.7 | 2.31 Mbit/s |

The CPU was saving power in both of Folia's rounds with 100 bots (`yardstick_us` 51 and 94 instead of 26 to 30) and in Sugarcane's second round with 250 (92), so their tick times look worse than they are. One more round with `--awake`, 50 bots joining per second and 20 seconds of measuring:

| Bots | Server | TPS | Tick, mean | Tick, p95 | Updates seen per second |
| --- | --- | --- | --- | --- | --- |
| 250 | Folia 26.3 | 17.9 | 30 ms | 117 ms | 2.0 |
| 250 | **Sugarcane** | 20.0 | 17 ms | 24 ms | 12.7 |
| 500 | Folia 26.3 | 7.4 | 137 ms | 457 ms | 0.5 |
| 500 | **Sugarcane** | 20.0 | 37 ms | 48 ms | 14.2 |

## Results, 2026-12-25

Folia 26.3 build 31 is the newest Folia, so it runs an older Minecraft version than Sugarcane 26.4.1. "Before" is `05ed4e2403` and "after" is `62c0a2c208`, which sends the [locator bar](../compat/README.md#the-locator-bar-on-canvas-2641) once per tick. Folia has no locator bar. Everything ran on one desktop with a Core i7-12700KF.

Means of two rounds, with the order turned around in the second:

| Bots | Server | TPS | Tick, mean | Tick, p95 | Updates seen per second | Traffic per player |
| --- | --- | --- | --- | --- | --- | --- |
| 100 | Folia 26.3 | 20.0 | 17 ms | 63 ms | 11.3 | 0.50 Mbit/s |
| 100 | Sugarcane, before | 20.0 | 16 ms | 30 ms | 11.7 | 1.03 Mbit/s |
| 100 | **Sugarcane, after** | 20.0 | 9 ms | 22 ms | 11.7 | 0.54 Mbit/s |
| 250 | Folia 26.3 | 19.8 | 21 ms | 68 ms | 4.0 | 1.02 Mbit/s |
| 250 | Sugarcane, before | 12.1 | 82 ms | 167 ms | 6.3 | 2.19 Mbit/s |
| 250 | **Sugarcane, after** | 20.0 | 24 ms | 40 ms | 11.5 | 1.39 Mbit/s |

At 250 bots Folia keeps its TPS, but its four network threads are full (3.5 cores), so moves reach the server in bursts and players see each other in jumps.

One round each beyond that, measured for 15 seconds. Nobody holds these:

| Bots | Server | TPS | Updates seen per second | Bots that lost their connection |
| --- | --- | --- | --- | --- |
| 500 | Folia 26.3 | 12.2 | 0.7 | 0 |
| 500 | Sugarcane, before | one tick in 7 seconds | 0.05 | 0 |
| 500 | Sugarcane, after | 12.8 | 1.6 | 28 |
| 500 | Sugarcane, after, locator bar off | 15.6 | 1.8 | 45 |
| 1,000 | Folia 26.3 | 13.2 with 432 connected | 0.9 | 568 |
| 1,000 | Sugarcane, after | 2.1 with 703 connected | 1.2 | 297 |

From 500 bots on, the network threads are full on both servers. Unsent data then piles up until players time out, with or without the locator bar. That makes the network the next thing to work on, before the speed of the region.

## The network, 2026-12-25

All of this is Sugarcane 26.4.1, one round each, so read small differences as noise. How many bots time out at 500 changes a lot from run to run.

**More threads do not fix it.** 500 bots at `c2e0d9c2bb`:

| Network threads | TPS | Updates seen per second | Ping, median | Network cores used | Bots that lost their connection |
| --- | --- | --- | --- | --- | --- |
| 4, the default | 11.7 and 12.5 | 1.8 and 2.2 | 542 and 529 ms | 3.7 | 73 and 139 |
| 8 | 7.1 and 9.0 | 2.2 and 2.4 | 237 and 444 ms | 7.2 | 0 and 132 |

Eight threads send about a quarter more packets and use twice the CPU. The region then has more to do as well, because more players stay and their moves arrive. A profile of the eight threads shows where the time goes: 38% into getting new buffers, three for each packet and viewer, and 27% into encoding the same packet again for every viewer.

**Sending less does help.** Every hit on armor sent all armor attributes to everyone nearby again. "Before" is `c2e0d9c2bb` and "after" is `2f9c4afd29`, which only sends [what changed](../compat/README.md#attributes-on-canvas-2641). Both use 4 threads:

| Bots | Server | TPS | Tick, mean | Updates seen per second | Ping, median | Network cores used | Traffic per player | Bots that lost their connection |
| --- | --- | --- | --- | --- | --- | --- | --- | --- |
| 250 | before | 20.0 | 26 ms | 10.4 | 25 ms | 3.0 | 1.52 Mbit/s | 0 |
| 250 | **after** | 20.0 | 27 ms | 12.6 | 2 ms | 2.4 | 1.12 Mbit/s | 0 |
| 500 | before | 10.4 | 94 ms | 1.5 | 516 ms | 3.7 | 1.15 Mbit/s | 29 |
| 500 | **after** | 9.9 | 98 ms | 4.2 | 60 ms | 3.5 | 1.01 Mbit/s | 21 |

At 500 the TPS stays the same, because the region needs almost 100 ms for a tick either way. But moves wait less in the network, so players see each other almost three times as often.

**Encoding once helps most.** What an entity does in a tick is now [turned into bytes once](../compat/README.md#packets-encoded-once-on-canvas-2641) and copied for every viewer. "Before" has the attribute fix. "After" is `878a6a9600`. Two rounds with 4 threads, in opposite order. Two numbers are the first and the second round:

| Bots | Server | TPS | Tick, mean | Updates seen per second | Ping, median | Network cores used | Bots that lost their connection |
| --- | --- | --- | --- | --- | --- | --- | --- |
| 250 | before | 20.0 | 26 and 27 ms | 12.2 and 12.0 | 16 and 13 ms | 2.4 | 0 |
| 250 | **after** | 20.0 | 21 ms | 12.6 | 0 ms | 0.5 | 0 |
| 500 | before | 9.5 | 104 and 105 ms | 6.1 and 3.6 | 56 and 76 ms | 3.4 | 120 and 10 |
| 500 | **after** | 15.0 and 13.5 | 66 and 73 ms | 10.3 and 9.5 | 0 ms | 1.0 | 0 |

The tick gets shorter too, because the region hands each viewer one item instead of one for every packet. The network threads now have three of their four cores to spare, so the region is the limit at 500.

**With packet plugins the gain is smaller.** ProtocolLib, PacketEvents and ViaVersion look at every packet of every player, so each packet has to be encoded for each player again. The same two servers with every connection hooked (`java=-Dcrowd.hook=true`), again two rounds in opposite order:

| Bots | Server | TPS | Tick, mean | Updates seen per second | Ping, median | Network cores used | Bots that lost their connection |
| --- | --- | --- | --- | --- | --- | --- | --- |
| 250 | before | 20.0 | 36 and 27 ms | 11.1 and 11.7 | 16 and 2 ms | 2.8 and 2.3 | 0 |
| 250 | **after** | 20.0 | 20 and 22 ms | 12.4 and 12.2 | 0 ms | 1.8 and 2.0 | 0 |
| 500 | before | 8.2 and 8.4 | 120 and 116 ms | 3.0 and 5.0 | 110 and 101 ms | 3.4 | 2 and 111 |
| 500 | **after** | 11.0 and 10.0 | 90 and 98 ms | 4.1 and 3.9 | 149 and 176 ms | 3.7 | 31 and 51 |

The region still hands over less, so its tick is shorter. At 500 the network threads stay full and players still time out. The 36 ms in the first round is too high, because other programs were using nine cores at that moment. The hook in this test does nothing itself. Real plugins add their own work.

## Slow connections, 2026-12-25

250 bots, and 25 of them can only receive a part of what the fight needs (1 Mbit/s). "Without" is `c5460d5d39` and "with" is `c8bdc84474`, which has the [lag shield](../compat/README.md#slow-connections-on-canvas-2641). One round each. The bots with a good connection see no difference (12.3 updates per second, 0 ms ping), and neither does the region (20 TPS, about 24 ms per tick). These are the slow ones:

| Can receive | Lag shield | Timed out | Ping, median | Ping, p95 | Updates seen per second | Waiting for one player |
| --- | --- | --- | --- | --- | --- | --- |
| 400 kbit/s | without | 25 of 25 | - | - | - | up to 7.8 MB |
| 400 kbit/s | **with** | 0 | 322 ms | 992 ms | 1.8 | up to 0.06 MB |
| 800 kbit/s | without | 0 | over 10 s | over 10 s | 9.5, over 10 seconds late | not visible, see below |
| 800 kbit/s | **with** | 0 | 104 ms | 532 ms | 4.9 | up to 0.06 MB |

Without the lag shield, Linux takes up to 4 MB for each connection before the server notices anything. At 800 kbit/s that was enough to hide the whole delay. The lag shield lets it take only 16 KB ahead.

**500 bots with good connections.** Two rounds in opposite order, and "with plugins" hooks every connection as above:

| Plugins | Lag shield | TPS | Updates seen per second | Ping, median | Network cores used | Bots that lost their connection |
| --- | --- | --- | --- | --- | --- | --- |
| none | without | 16.0 and 15.4 | 10.6 and 10.3 | 0 ms | 1.0 | 0 |
| none | **with** | 15.9 and 15.7 | 10.5 and 10.4 | 0 ms | 0.6 | 0 |
| with plugins | without | 16.1 and 15.4 | 5.4 and 5.4 | 122 and 100 ms | 3.5 | 17 and 4 |
| with plugins | **with** | 15.6 and 16.1 | 5.8 and 5.9 | 49 and 46 ms | 3.5 | 0 |

With plugins the network threads are full, so data waits although the connections are good. The lag shield notices that as well, and players no longer time out. Without plugins the network threads have less to do, probably because arm swings are now encoded once too.

These rounds ran just before the last changes to how chunks and late answers are handled. One more round with the finished build gave the same: 15.6 TPS without and with plugins, no lost connections, and 34 ms ping with plugins. The numbers are better than in the section above on both sides, because other programs used less than one core this time, and 3 to 9 cores then.

**Chunks.** One player teleports into new terrain and gets 329 chunks. The number is the longest time that anything else had to wait behind them:

| Can receive | Compression | Without | With | All chunks arrived after |
| --- | --- | --- | --- | --- |
| 1 Mbit/s | on | 12.5 s | 0.9 s | 20 s without, 21 s with |
| 5 Mbit/s | on | 0.0 s | 0.0 s | 7 s both |
| 1 Mbit/s | off | 43 s | 0.9 s | not within the 55 s of this test |
| 5 Mbit/s | off | 19 s | 0.6 s | 27 s without, 31 s with |

The world was new each time, and the one with the lag shield had 16% more data. So the chunks do not take longer because of it.

Most networks with a proxy turn compression off on the server behind it, but there the proxy takes the chunks at once and the lag shield [notices later](../compat/README.md#slow-connections-on-canvas-2641).

## Travelling players, 2026-12-26

Bots fly across normal terrain with `--travel`, spread over a strip of 1,200 by 400 blocks that is one region. 100 of them get 3,550 chunks per second, 250 get 8,900. "Before" is `c8bdc84474` and "after" is `b372137a46`, which [compresses chunks on worker threads](../compat/README.md#chunks-compressed-by-workers-on-canvas-2641). Two rounds in opposite order, and two numbers are the first and the second round.

On an otherwise idle machine:

| Bots | Server | TPS | Tick, mean | Ping, p95 | Network cores used | CPU cores of the whole server |
| --- | --- | --- | --- | --- | --- | --- |
| 100 | before | 20.0 | 19 and 21 ms | 4 and 14 ms | 1.0 | 1.6 and 1.7 |
| 100 | **after** | 20.0 | 22 ms, see below | 0 ms | 0.2 | 1.1 |
| 250 | before | 20.0 | 42 and 37 ms | 7 and 42 ms | 2.4 | 3.4 and 3.2 |
| 250 | **after** | 20.0 | 42 and 41 ms | 3 and 1 ms | 0.5 | 2.1 |

The server needs a third less CPU, because bots often fly over chunks that others have already seen, and those are not compressed again. Players who explore on their own save less.

**The longer tick at 100 bots is the CPU saving power.** `yardstick_us`, a calculation that is always the same, took 49 and 61 µs before and 75 and 73 µs after. With less to do, this machine runs slower. So here is the same with `--awake`, which keeps all 12 CPUs of the server at full speed and busy, more like a rented server that others use as well:

| Bots | Server | TPS | Tick, mean | Updates seen per second | Ping, median | Ping, p95 | Network cores used |
| --- | --- | --- | --- | --- | --- | --- | --- |
| 100 | before | 20.0 | 21 ms | 1.4 | 0 and 1 ms | 5 and 18 ms | 1.3 |
| 100 | **after** | 20.0 | 21 ms | 1.4 | 0 ms | 0 ms | 0.2 |
| 250 | before | 20.0 | 33 and 34 ms | 0.2 | 195 and 178 ms | 503 and 525 ms | 3.1 |
| 250 | **after** | 17.4 and 17.1 | 57 and 58 ms | 1.0 | 0 ms | 6 ms | 0.5 |
| 250 | before, 8 network threads | 16.3 | 60 ms | 1.1 | 3 ms | 27 ms | 3.4 |

**At 250 the TPS goes down, and players still see more.** Before, the network threads were full, so the lag shield left out four of five moves to keep everyone connected, and the region had less to do. With the network free again, every move is sent, and that is more than one region can do on a busy CPU. The last row shows that this is not the cost of the workers: the old version does the same when it gets more network threads. Bots see fewer updates here than in a fight, because most of the others are far away.

With every connection hooked, the results are the same (one round).

**In a fight it changes little**, because nobody needs new chunks there. 500 bots, means of two rounds, and of four with plugins. The rounds were in different orders, and nobody lost the connection:

| Plugins | Server | TPS | Updates seen per second | Ping, median | Network cores used |
| --- | --- | --- | --- | --- | --- |
| none | before | 15.1 | 10.7 | 0 ms | 0.6 |
| none | **after** | 15.5 | 11.0 | 0 ms | 0.6 |
| with plugins | before | 15.0 | 5.5 | 49 ms | 3.4 |
| with plugins | **after** | 14.5 | 6.0 | 40 ms | 3.4 |

With plugins the TPS was a little lower in all four rounds. Players also saw more moves, which fits, but that was not tested on its own.

### SugarTab completion load

Use the crowd command above with `--scenes complete --sizes 1,50,100,250 --warm 5 --measure 15 --heap 4G`.
Enable `networking.sugar-tab-completion` in Canvas. Each loopback client negotiates the extension
and sends five requests per second. This measures the server path on the current protocol.
Translation and real client rendering are separate tests in SugarTab's lab.

| Clients ready | Requests in 15 s | Median | p95 | Expired | TPS |
| ---: | ---: | ---: | ---: | ---: | ---: |
| 1 | 75 | 42 ms | 44 ms | 0 | 20 |
| 50 | 3750 | 43 ms | 55 ms | 0 | 20 |
| 100 | 7500 | 42 ms | 44 ms | 0 | 20 |
| 250 | 18750 | 44 ms | 58 ms | 0 | 20 |

One 26.4.1 run on a shared host. Responses can cross the sample boundaries, so compare
latency and expired requests independently of the raw response count. Plugin providers
and network latency can change these measurements.
