# SugarCarpet for Sugarcane 26.4.1

The server compiles the sources in this directory into a separate plugin jar inside the Paperclip payload. Leave the plugins folder empty to use the bundled version. An installed SugarCarpet, VeryMcProto or FoilCarpet takes precedence. To skip the bundled copy, start Java with `-Dsugarcane.disable-sugarcarpet=true` before `-jar`.

Run `/carpet list` to see the active rules. Gameplay changes are off by default. To try one for the current run, use `/carpet hopperCounters true`. Hoppers facing wool then consume items. Use `/counter red` to read the red wool count. Use `/carpet setDefault <rule> <value>` to keep a rule across restarts.

Fabric Carpet, MiniHUD, Litematica and Tweakeroo clients can connect directly. Structure access requires `sugarcarpet.structures`. To allow read-only nearby inventory inspection, set `allow-nbt: true` in `plugins/SugarCarpet/config.yml`, grant `sugarcarpet.nbt` only to trusted players and restart. No world seed or remote paste support. The opt-in piston rule `movableBlockEntities` supports closed barrels, droppers, dispensers and hoppers only.

Edit the standalone SugarCarpet project, then run `python3 integration/sync.py /path/to/this/checkout` from that project. The server builds from this snapshot without another checkout or a plugin download. Verify it with `sha256sum -c sources.sha256` in this directory. Changes to the Minecraft patches belong in the corresponding Sugarcane branch.
