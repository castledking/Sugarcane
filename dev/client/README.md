# The world in a real game client

`check_client.py` starts a real server and one or two real Minecraft 26.4.1 clients, and checks that each client has the
same world as the server: which chunks, every block in them, and both kinds of light. It is for changes to anything between
the region that owns a chunk and the player's screen.

The game is Mojang's unmodified jar, checked by its SHA-1. A small Java agent beside it takes commands, reads what the game
itself has loaded, and looks at packets right before the game handles them. It changes no class of the game. Everything runs
in a sandbox without a network, draws on a screen nobody sees, and never sees the launcher's accounts.

```
python3 check_client.py <eula.txt> <server folder> <launcher folder> <26.4.1.json> <new folder> --world <folder>
```

- The server folder has to be prepared with `java -Dpaperclip.patchonly=true -jar server.jar`.
- The launcher folder has the `libraries/` and `assets/` of a launcher that has installed 26.4.1.
- `--world` keeps the terrain, which the first run makes.
- `--parts travel`, `--parts changes` and `--parts explore` can run at the same time with a folder each. A part takes one to
  two minutes, and about 3 GB of memory for the server and each client.
- `--clients 1`, `--threshold`, `--packet-plugins a.jar b.jar` and `--java=-DPaper.WorkerThreadCount=1` change the conditions.
- `--keep` keeps all blocks and light that were compared.

It needs Linux with `bwrap`, `Xvfb`, Mesa's software renderer, Java 25 and Python with NumPy. Pictures of each step are in
the new folder.

## What it does

| Part | Steps |
| --- | --- |
| travel | Join. Teleport to a place full of glass, lamps, stairs and leaves. Jump back and forth 14 times within a few seconds, while blocks change in both places and the server's worker threads are busy with something else. Change between three worlds six times. Look at each place and world again. |
| changes | Break and place blocks as the player, with the game's own prediction. Leave and come back eight times, with and without a changed block in between, and with `networking.compress-on-workers` off and on again. |
| explore | Fly 700 blocks out and back, faster than with an elytra. |

After each step it waits until the client has all chunks that the server sent and has drawn them. Then it compares 81 chunks,
which are 8 million blocks and as many light values. It also counts block and light changes that arrive before their chunk,
because the game silently drops those.

## Light

The game sends new light only to players who see a chunk at the edge of their view. Everybody else works it out from the
changed blocks, and can end up a level off. That is so in every version. So right after blocks changed next to a client, the
check only counts how many places are off. All chunks that were sent again after that have to be exactly right.

A chunk that is sent in the same moment in which a lamp or lava in it changes has the new block and the old light, because
light is worked out on another thread. This is also so without any of Sugarcane's changes. The check keeps water and lava still,
so that this does not hide other mistakes.

## Results on Canvas 26.4.1, 2026-12-26

| Server | Conditions | Result |
| --- | --- | --- |
| compression on workers | one client, all parts | pass |
| compression on workers | two clients, travel | pass |
| compression on workers | ProtocolLib, PacketEvents, ViaVersion and ViaBackwards, all parts | pass |
| compression on workers | one worker thread and a threshold of 64, travel and changes | pass |
| mistake on purpose: later packets do not wait for a chunk | one client, travel | fails, 9,456 changes arrive before their chunk |
| mistake on purpose: a repeated chunk is only told by its position | one client, changes | fails in the first step with a changed block |

The software renderer draws 10 to 30 frames per second, so this says nothing about how smooth the game is.
