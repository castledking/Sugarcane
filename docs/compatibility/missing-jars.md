# Missing plugin jars — acquisition checklist

The 35 plugins below are the remaining FlameMC-advertised labels with **no
matching jar ever exercised** in the Sugarcane compatibility lab (as of the
2026-12-20 evidence: 114/166 labels positive, 60 player-tested). They are
not compatibility failures; they are untested. This list separates jars we
can obtain legally from public repositories ourselves from premium jars
only the licensed owner can supply.

Rules for supplied jars (unchanged lab policy):

- Exact advertised version where the FlameMC list names one; otherwise the
  newest build that declares support for Minecraft 26.4.x.
- Include required dependency jars (noted per plugin).
- Original, unmodified jars from the official source only. Namesakes by
  different authors are **not** credited as matches — several labels below
  have same-name impostors on public repositories.
- Premium jars stay local to the lab: never committed, never redistributed.

Sources were reconciled 2026-12-21 against `dev/compat/flamemc.tsv`, the
`compatibility-2026-12-20-1cb01fd3de` evidence tree (`flamemc.csv`,
`gaps.txt`), and live Modrinth API search. “Verify at download” means the
public listing exists but author/version identity must be confirmed against
the advertised product before crediting a test.

**Update 2026-12-24.** The nine jars received on 2026-12-21 have now been
played with two clients. [Results](../../dev/compat/README.md#plugins-from-the-flamemc-list-on-canvas-2641):
eight pass, and PlayerAuctions does not start on 26.4.1 on any server. That leaves 26 labels
without a tested jar.

## A. Obtainable from public repositories (free)

Checked again on 2026-12-24. None of the exact versions could be downloaded.

| Plugin | Source | Version wanted | Dependencies | Notes |
| --- | --- | --- | --- | --- |
| FancyGlow | Modrinth: `fancy-glow`, GitHub `Smarts-Hub/FancyGlow` | 4.0.8 | — | No public 4.x build. Modrinth ends at 2.10.3 and GitHub at 2.10.5 |
| FairPlay | None found | 4.1.1 | — | The public plugins with this name are other products at 1.x. The advertised author is still unknown |
| spark | ci.lucko.me | 1.10.172 | — | Modrinth has only the Fabric, Forge and NeoForge jars of 1.10.172, and the build server no longer keeps that Bukkit build. The server bundles 1.10.191 |
| ExploitFixer | SpigotMC 59840 (free) | 26.4.x-compatible | — | That listing only names Minecraft 1.8 and 1.9. No current build found under this name |
| SkyWarsReloaded | SpigotMC 69436, hosted at my.gcnt.net | 5.6.34 | Vault (economy optional) | The publisher's download server returned error 526 on 2026-12-24. Source is at GitHub `lukasvdgaag/SkyWarsReloaded`. Needs a map fixture |

## B. Public candidates with identity ambiguity — verify before crediting

| Plugin | Candidate found | Why ambiguous |
| --- | --- | --- |
| BattlePass | **Received 2026-12-21**: ResistanceCore 1.3.0 (`0d591ae4…`), legacy | Identity pinned by supplied jar. **Tested 2026-12-24: Passes. Do not use it on `a8b462c861` or older, where rewards can be claimed again** |
| ChatBubbles | **Received 2026-12-21**: TheTealViper 1.21.0.a.1 (`d6e47782…`), legacy | Identity pinned ([upstream](https://github.com/thetealviper/Spigot_ChatBubbles)). The earlier failing 2018 namesake was a different build. **Tested 2026-12-24: Passes** |
| PlayerAuctions | **Received 2026-12-21**: MinekartaStudio 3.1.0 (`f9038389…`), legacy, hard-depends Vault | Identity pinned to the MinekartaStudio product (matches broader inventory note). **Tested 2026-12-24: Does not start on 26.4.1, on Paper either** |
| PlayerWarps | **Received 2026-12-21**: Mamtak 2.1 (`eb5963fc…`), legacy, single-class | Identity pinned to the Mamtak build (matches broader inventory note). **Tested 2026-12-24: Passes** |
| SMPCombat 1.1.5 | **Received 2026-12-21**: CombatLog 1.21 by Nikey (`355def9e…`, api-version 26.3), supplied as this label's build | Descriptor name/version differ from the advertised label, so identity is user-attested; lab tests this jar. Modrinth `smpcombatlog` is archived — not pursued. **Tested 2026-12-24: Passes. On `a8b462c861` or older the logout command and broadcast fail** |
| Anti-Silverfish-Farm | **Received 2026-12-21**: 1.0 by vn.hano (`6620d861…`), legacy, 3 classes | Identity pinned by supplied jar. **Tested 2026-12-24: Passes** |
| aNewbie | **Received 2026-12-21**: osNewbie 1.9.6 by Origin Studios (`2090f3ab…`), **folia-supported: true** | Probable identity for this label (user-supplied mapping). No separate aNewbie API jar inside — `Libs/` only shades bStats; if the vendor page lists an API companion jar, supply it too. Declares runtime `libraries:` (HikariCP, mysql-connector) which need pre-caching for offline lab boots. **Tested 2026-12-24: Passes** |
| Badword | **Received 2026-12-21**: Badwords 1.0 by GFelberg (`3398c565…`), 2021 vintage, no api-version declared | Identity user-supplied for this label; age makes 26.4 breakage likely — lab result may be a version failure, recorded as such. **Tested 2026-12-24: Passes** |
| SetModelData | **Received 2026-12-21**: 1.0.0 by Humblebunny123 (`843b587a…`), api-version 1.18, 2022 vintage | Uses legacy integer CustomModelData API — behavior on 26.4's component model data is exactly what the lab run must check. **Tested 2026-12-24: Passes** |

## C. Premium — licensed jar must be supplied by the owner

| Plugin | Vendor / storefront | Dependencies |
| --- | --- | --- |
| AxAuctions | Artillex Studios (BuiltByBit) | AxAPI (bundled/free companion) |
| AxChatGames | Artillex Studios (BuiltByBit) | AxAPI |
| AxDarkAuctions | Artillex Studios (BuiltByBit) | AxAPI |
| AxKoth | Artillex Studios (BuiltByBit) | AxAPI |
| AxSellChests | Artillex Studios (BuiltByBit) | AxAPI |
| AxSpawners | Artillex Studios (BuiltByBit) | AxAPI |
| AuthMePremiumBukkit | SpigotMC premium add-on | AuthMe (free, in inventory) |
| BattlePass (other premium products) | SpigotMC premium | Only if ResistanceCore 1.3.0 (received, section B) is not the advertised build |
| BountyHunters | PhoenixDevt (SpigotMC premium) | — |
| CustomNameplates | XiaoMoMi (BuiltByBit) | — |
| MythicCrucible | MythicCraft store | MythicMobs Premium |
| MythicHUD | MythicCraft store | MythicMobs Premium |
| NitroSetupsRPGHorses | NitroSetups (BuiltByBit) | — |
| NitroSetupsTeams | NitroSetups (BuiltByBit) | — |
| PlayerAuctions (premium product) | olzie (SpigotMC premium) | Vault economy |
| PlayerWarps (premium product) | olzie (SpigotMC premium) | Vault economy optional |
| Apex 0.4.4 | FlameMC's own product line (older in-house plugin) | Unknown — Modrinth projects named “Apex” are unrelated namesakes, do not substitute |
| FlameGems 0.0.2 | FlameMC's own product line | Unknown — supply docs/config if available |
| FlameHoppers | FlameMC's own product line | Unknown |
| MyPayments | Unconfirmed storefront (likely BuiltByBit) | Payment gateway config untestable offline; jar still wanted for lifecycle |
| HexoMiniMap | Unconfirmed storefront (likely BuiltByBit) | Possibly a client/resource component — supply both parts if split |
| PhenomenalGates | Unconfirmed | No public listing found under this name |
| PSAddon | BuiltByBit (premium ProtectionStones add-on) | ProtectionStones (already in inventory) |
| VillagerOverhaul | SpigotMC premium, **archived** (delisted) | Only a previously purchased copy can supply this; realistically unacquirable otherwise — disposition may stay "untestable, source withdrawn" |

## Priority order for the next pack

1. MythicCrucible + MythicHUD (MythicMobs itself is already player-tested;
   these complete the Mythic line).
2. Ax family (6 jars, one vendor, shared AxAPI surface — high coverage
   per investigation hour).
3. BattlePass + BountyHunters + CustomNameplates (large user bases).
4. ~~PlayerWarps + PlayerAuctions~~ — received 2026-12-21 (Mamtak 2.1, MinekartaStudio 3.1.0); also BattlePass (ResistanceCore 1.3.0), ChatBubbles (TheTealViper 1.21.0.a.1), CombatLog for SMPCombat (Nikey 1.21), Anti-Silverfish-Farm (vn.hano 1.0), osNewbie for aNewbie (Origin Studios 1.9.6, native Folia), Badwords for Badword (GFelberg 1.0), SetModelData (Humblebunny123 1.0.0). All 9 were tested on 2026-12-24.
5. Everything else above as convenient.

## Also received 2026-12-21 (not FlameMC labels)

Final premium pack; none appear in `flamemc.csv` or the broader
`plugins.csv`, so they extend the general compat inventory rather than
closing FlameMC gaps. All queued behind the saturation chain.

| Plugin | Build received | Declaration | Notes |
| --- | --- | --- | --- |
| Actions (eco) | 2026.51 (`70c90205…`) | folia-supported: true | Auxilor eco line; depends eco |
| GUIAdminToolsPremium | 9.0.20 (`10e49df7…`) | folia-supported: true | Soft Vault/Essentials/WG/WE/LP/PAPI |
| LiteFarm | 4.0.2 (`4397eb32…`) | folia-supported: true | NekomaDev; claim-plugin soft-depends |
| LiteFish | 5.10.22 (`b1eb1c17…`) | Legacy, api 1.16 | Same author as LiteFarm but no Folia declaration |
| AdvancedItems | 1.14.8 (`6705a105…`) | Legacy, api 1.13 | AdvancedPlugins (GC); distinct from AdvancedEnchantments |
| Relics | 1.0 (`ae08f131…`) | Legacy, api 1.13 | org.shimado; WorldGuard soft-depend |
| MMOEconomy | 1.0.3 (`fa8fc050…`) | Legacy, api 1.13 | Phoenix (Ka0rX); hard-depends Vault + MythicLib + PlaceholderAPI |
| GriefPrevGUI | 4.14.1 (`4d6997ef…`) | folia-supported: true | ToonyStank/Edward (BuiltByBit); hard-depends GriefPrevention + PlaceholderAPI; runtime `libraries:` (adventure 4.25.0) need pre-caching offline |
| McmmoGuiV2 | 2.9.4 (`c397015c…`) | folia-supported: true (paper-plugin) | Hyronic Studios; hard-depends mcMMO (2.3.003 in inventory, two-boots) + PlaceholderAPI |

## Not on this list

- **Aliases (2):** `Essentials` (= EssentialsX jar, already tested) and
  `Jobs` (provisionally grouped with Jobs Reborn). Kept separate from
  genuine gaps.
- **Tested on 2026-12-24:** PlaceholderAPI, Kingdoms, NotBounties,
  HeadDatabase, InteractionVisualizer, InteractiveChat, Oraxen,
  UltimateAutoRestart and UltraCosmetics all pass. See the
  [results](../../dev/compat/README.md#plugins-from-the-flamemc-list-on-canvas-2641).
- **Needs another build (6):** ModelEngine R4.1.1 refuses 26.4.1, so a newer
  one is needed. FancyHolograms 2.11.0+193, FancyNpcs 2.11.0 and ViaBackwards
  4.2.0 are the exact versions on the list, and none of them supports 26.4.1.
  EssentialsLite 5.0.4 has script errors with Skript 2.17.2. OkTreasures
  1.0.2-beta could not finish a search.
