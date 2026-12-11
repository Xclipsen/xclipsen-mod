# Simulation (testmod)

The dev-only testmod (`src/testmod`, mod id `xclipsen_testmod`) is a fake Hypixel SkyBlock server inside a
singleplayer world: the integrated server plays Hypixel, the main mod runs unchanged on the client. It is never
packaged into the release jar. Two test worlds exist:

| World | Folder | Terrain | Landing | Scenarios |
|---|---|---|---|---|
| Galatea (default) | `galatea_test` | la's Bobby cache, `data/galatea-region` | Galatea spawn | `hideonleaf` (see `docs/travel-planner.md`) |
| Hub | `hub_test` | la's merged Bobby regions, `data/hub-region` (5 region files) | `/hub` spawn (-1.5, 69, -69.5) | `spotfarm`, `travel` |

Both worlds are void flat worlds whose terrain is copied in from the region files on first start, with the same game
rules (no natural mob spawning, keep inventory, no drowning or random ticks; time, weather and fall damage follow the
sim settings); the hub additionally has no vanilla mob drops. The
fake server session (server id, `/warp`, joins, island for the mod's `LocationTracker`) is owned by
`HideonleafSimulation`; the hub session reports `IslandType.HUB` on server `mega7B` or `mega12C`.

## Running

Manually: `./gradlew runTestmodClient` (Galatea) or `./gradlew runTestmodClient -PtestmodWorld=hub`. The world opens
from the title screen by itself (`-Dxclipsen.testmod.autoOpen=false` keeps the title screen).

Unattended (headless on the VPS, Xvfb and Mesa, see [testing.md](testing.md)):

```bash
scripts/sim-autotest.sh 300                                                   # Hideonleaf bot on Galatea
XCLIPSEN_SIM_WORLD=hub XCLIPSEN_SIM_MODE=spotfarm scripts/sim-autotest.sh 600   # farm bot in the crypts
XCLIPSEN_SIM_WORLD=hub XCLIPSEN_SIM_MODE=travel scripts/sim-autotest.sh 1800    # travel legs
XCLIPSEN_SIM_WORLD=hub XCLIPSEN_SIM_DUMP_TERRAIN=data/hub-terrain.hltd scripts/sim-autotest.sh 30
```

Output goes to `build/sim-autotest/<label>/` (`client.log`, `gradle.log`, `report.txt`); screenshots land in
`build/sim-autotest/run/screenshots/`. The first run of a world builds it from its terrain and saves it as the
template (`build/sim-autotest/world-template` for Galatea, `world-template-hub` for the hub); later runs copy the
template, `XCLIPSEN_SIM_FRESH_WORLD=1` builds it again. `runTestmodAuto` also builds the core JAR; the script passes
`-PskipUpload`, so a sim never uploads its build into the `privat` channel.

| Variable | Gradle property | System property | Meaning |
|---|---|---|---|
| `XCLIPSEN_SIM_WORLD` | `-PtestmodWorld` | `xclipsen.testmod.world` | `galatea` (default) or `hub` |
| `XCLIPSEN_SIM_MODE` | `-PautotestMode` | `xclipsen.autotest.mode` | `hideonleaf` (Galatea's default), `spotfarm` (the hub's default), `travel` |
| `XCLIPSEN_SIM_LEGS` | `-PautotestLegs` | `xclipsen.autotest.legs` | travel legs to run, 1-based: `1,3,5-7`, repeats allowed (default all: legs 1–7). Legs 8–13 walk down the chained drops above Crypt Ghoul `crypt-t1` (`HubMap.LEDGE_LEGS`, `8-13,8-13,8-13` with `XCLIPSEN_SIM_LEG_MODES=walk`) |
| `XCLIPSEN_SIM_LEG_MODES` | `-PautotestLegModes` | `xclipsen.autotest.legModes` | `both` (default), `teleport` or `walk` |
| `XCLIPSEN_SIM_LEG_TIMEOUT` | `-PautotestLegTimeout` | `xclipsen.autotest.legTimeout` | seconds per travel trip (default 180) |
| `XCLIPSEN_SIM_START_AT` | `-PautotestStartAt` | `xclipsen.autotest.startAt` | `x,y,z` or, in the hub, a point name (below) |
| `XCLIPSEN_SIM_TERRAIN` | `-PtestmodBobbyRegionDir` | `xclipsen.testmod.bobbyRegionDir` | region folder of a fresh world (default `data/<world>-region`) |
| `XCLIPSEN_SIM_DUMP_TERRAIN` | `-PautotestDumpTerrain` | `xclipsen.autotest.dumpTerrain` | write the planner terrain dump first |

The other variables (latency, variation, settings file, JFR, heap, window, lock) are listed at the top of
`scripts/sim-autotest.sh`. The mode must fit the world: `hideonleaf` needs Galatea, `spotfarm` and `travel` the hub;
otherwise the run logs why and closes.

## Hub ghouls

`MobSimulation` keeps Crypt Ghouls and Golden Ghouls in the Graveyard crypts, a connected tunnel system under the
Graveyard (x -158..-44, y 39..60, z -149..-74). Every spot lies in the farm test template "Hub Crypt" of
`docs/spot-farming.md`, whose boxes are in `HubMap.CRYPT_BOXES`:

| Box | Corner 1 | Corner 2 |
|---|---|---|
| crypt-east | -120, 39, -100 | -78, 48, -74 |
| crypt-west | -138, 42, -149 | -107, 48, -119 |
| crypt-tunnels | -138, 47, -135 | -50, 56, -86 |

Spots (feet cells, checked against the terrain at server start and logged; a spot whose cell is not standable moves
to the nearest standable cell within 3 blocks):

| Kind | Spots |
|---|---|
| Golden Ghoul | golden-ghoul-a (-99, 39, -86), golden-ghoul-b (-128, 42, -138) (SkyHanni's spawns) |
| Crypt Ghoul, east chamber | crypt-a1 (-104, 39, -86), a2 (-96, 39, -90), a3 (-96, 39, -82), a4 (-103, 40, -95), a5 (-100, 39, -75), a6 (-88, 43, -86) |
| Crypt Ghoul, west chamber | crypt-b1 (-133, 42, -138), b2 (-125, 42, -142), b3 (-127, 42, -132), b4 (-119, 42, -136) |
| Crypt Ghoul, tunnels | crypt-t1 (-106, 47, -129), t2 (-134, 49, -113), t3 (-113, 47, -103), t4 (-97, 49, -115), t5 (-83, 47, -105), t6 (-67, 51, -122), t7 (-59, 53, -128) |

How they look and behave:

- Persistent zombies without a name of their own. Crypt Ghoul: chainmail armor and an iron sword; Golden Ghoul:
  golden armor and a golden sword. The gear has no armor value and never drops.
- The name is on a separate invisible marker armor stand spawned right after the mob (entity id + 1) and moved
  0.35 above its head every tick, like Hypixel's: `§8[§7Lv30§8]  §cCrypt Ghoul §a2,000§f/§a2,000§c❤` (plain:
  `[Lv30]  Crypt Ghoul 2,000/2,000❤`, the empty mob-type slot leaves two spaces) and
  `[Lv60] Golden Ghoul 45,000/45,000❤`. The shown health is the real health scaled to the nametag maximum, updated on
  every change; the stand goes with the mob's death.
- Real health is hits times the farm sword's 10 damage: a Crypt Ghoul dies after 3 full hits, a Golden Ghoul after 12;
  vanilla's half-second hurt cooldown stays. Only players, `/kill` and the void hurt ghouls.
- At most one mob per spot, at most 10 Crypt Ghouls and 1 Golden Ghoul at once. A Crypt Ghoul spot spawns again 5 s
  after its mob died; Golden Ghouls roll every 11 s with a 50 % chance (the first spawns with the server start).
- Ghouls chase players (damage off by default), roam at most 12 blocks from their spot and walk back when they stray
  farther or out of the template boxes; one lost far away (or below) is put back.
- The crypt chunks are force-loaded while the server runs; ghouls, nametags, the board and the forced chunks are
  removed before the world is saved, so templates stay clean.

Settings (`/hlt settings mobs`, `/hlt set <key> <value>`, saved per world): `mobs`, `cryptGhoulCap`,
`cryptGhoulRespawnDelay`, `goldenGhoulCap`, `goldenGhoulRespawnDelay`, `goldenGhoulChance`, `cryptGhoulHits`,
`goldenGhoulHits`, `cryptGhoulHealth`, `goldenGhoulHealth`, `shortHealth` (45k/45k), `mobTypeIcon`, `mobsAggressive`,
`mobDamage`, `mobLeash`, `cryptGhoulCoins`, `goldenGhoulCoins`, `cleaveRadius` (blocks, 0 = off: a player's hit on a
Crypt Ghoul also hits the Crypt Ghouls within it, with the full damage; logged as `[MobSim] CLEAVE`).

Commands (hub world only): `/hlt mobs` (status), `/hlt mobs respawn` (all ghouls anew, delays skipped),
`/hlt mobs clear`, `/hlt mobs spawn crypt|golden` (at the free spot nearest to you), `/hlt goto <point>` (any named
hub point), `/hlt status`. `/warp hub` returns to the spawn; `/warp galatea` only works in the Galatea world.

Log lines (`[MobSim]`, at most 12 SPAWN/DEATH lines per second, the rest counted):

```
[MobSim] spot #3 Crypt Ghoul crypt-a3 at -96, 39, -82: east chamber, north-east of the Golden Ghoul spot
[MobSim] SPAWN Crypt Ghoul crypt-a3 id=412 at (-95.50, 39.00, -81.50) health 30/30 shown 2,000
[MobSim] DEATH Crypt Ghoul crypt-a3 id=412 at (-97.12, 39.00, -84.30) after 640 ticks, 3 hits, killer Player512, +20 coins, purse 1,250,020
[MobSim] STATUS alive Crypt Ghoul 10/10 Golden Ghoul 1/1, kills Crypt Ghoul 3 Golden Ghoul 0, credited 3, purse 1,250,060
```

## Sidebar and purse

`SimSidebar` builds Hypixel's board in the hub the way Hypixel does (a `SIDEBAR` objective whose lines are team
prefixes of invisible score holders), so the mod's sidebar readers see what they see on Hypixel:

```
SKYBLOCK
12/08/26 mega7B
 Late Winter 8th
 8:40pm ☽
 ⏣ Graveyard
Purse: 1,250,180 (+20)
Bits: 0
www.hypixel.net
```

During a slayer quest the board adds `Slayer Quest`, the boss line and the progress before the last line
([Revenant slayer](#revenant-slayer)); a quest's cost leaves the purse without a `(+N)`.

The purse starts at 1,250,000 coins and grows by 20 per Crypt Ghoul and 150 per Golden Ghoul killed by a player
(`cryptGhoulCoins`, `goldenGhoulCoins`); `(+N)` shows the gain for 3 seconds. Date and clock follow Hypixel's real-time
SkyBlock calendar; the area line is Graveyard, Mountain, Village or Wilderness by position.

## Revenant slayer

`SlayerSimulation` (hub world) plays Hypixel's side of the Spot Farming slayer (`docs/spot-farming.md`, "Revenant
slayer"), with the texts the mod expects. What the research could not verify is simulated the way the mod handles it
and listed below.

- **Maddox**: `/call maddox` and `/call slayer` ring twice and answer `✆ Hey what do you need? [OPEN MENU]`; the link's
  click event runs `/cb <uuid>` (valid 30 s, once). It opens `Slayer` (4 rows: Revenant Horror at slot 10 with "Click to
  view boss!", the other bosses, Auto-Slayer at 28, Close at 31), then `Revenant Horror` (6 rows: `Revenant Horror I`
  to `V` at 11–15 with "Cost to start: N coins" and "Click to slay!", or "Requires Combat Level N!" above
  `slayerMaxTier`), then `Confirm` (3 rows: Confirm at 11 with "Click to start quest!", Cancel at 15). The menus are
  buttons: a click moves nothing. Confirm takes the cost from the purse (2k/7.5k/20k/50k/100k) and sends `SLAYER QUEST
  STARTED!` and `» Slay N Combat XP worth of Zombies.`. A slain boss's XP is claimed when the link opens the menu
  (`SLAYER QUEST COMPLETE!`). Clicks on anything else (Auto-Slayer, Cancel, a locked tier) are counted as wrong clicks.
- **Quest**: credited ghoul kills fill the Combat XP (`slayerKills` kills per quest); the sidebar shows `Slayer Quest`,
  `Revenant Horror <numeral>` and `(x/y) Combat XP`, then `Slay the boss!` and `Boss slain!`. A full bar spawns the
  boss beside the player with `SLAYER BOSS! The Revenant Horror spawned!`: a zombie in diamond armour with three marker
  stands (`[Lv217] ☠ Revenant Horror IV 1.5M/1.5M❤` with the health scaled from its real health, an `MM:SS` timer,
  `<name>'s SLAYER BOSS`), `slayerBossHits` full sword hits per tier. It chases the player; when its timer
  (`slayerBossTime`) runs out the quest fails (`SLAYER QUEST FAILED!`). The kill sends `NICE! SLAYER BOSS SLAIN!` and
  `» Talk to Maddox to claim your Zombie Slayer XP!`; with `slayerAuto` instead `SLAYER QUEST COMPLETE!` and, 2 s
  later, `Took N coins from your bank for auto-slayer...` and the next quest.
- **Minibosses** (tier 3–5): each credited kill spawns one with `slayerMiniChance` beside the player (Revenant
  Sycophant; Revenant Champion or Deformed Revenant; Atoned Champion or Atoned Revenant) with `SLAYER MINIBOSS! The
  <name> spawned!`; 4 hits, worth 3 kills of XP, gone after 2 minutes.
- **Another player's quest** (`slayerForeign`): once the player is near the crypt spots during a quest, a boss owned
  by `SimRival` and a miniboss without a chat line stand still at crypt spots 6–20 blocks away. A player's hit on them
  does nothing and is logged as `FOREIGN HIT` and counted. Vanilla's sword sweep (the farm sword is an iron sword;
  Hypixel has no sweep) never hurts a slayer mob and is counted apart (`sweep hits ignored`).
- **Tier 5**: every `slayerTntInterval` ticks the floor under the player turns into a circle of terracotta (red centre,
  white, light gray edge; radius `slayerTntRadius`; only full blocks under open air are replaced), which "explodes"
  after `slayerTntFuse` ticks: a hit when the player still stands on its blocks; the floor comes back. Every `slayerBoomInterval` ticks the boss stops with a `Boom!` stand
  3 blocks above it and "explodes" after 5 s: a hit within 7 blocks. Hits are counted, they do no damage.
- `/hlt slayer status` prints the quest and the counters, `/hlt slayer boss` spawns the running quest's boss now.
- `slayerMaddoxName` off leaves `/call maddox` unanswered (the mod then falls back to `/call slayer`).

Log lines (`[SlayerSim]`): `CALL`, `MENU <title> opened`, `QUEST tier <n> started|FAILED`, `CLAIM`, `BOSS`, `BOSS KILL`,
`MINI`, `MINI KILL`, `FOREIGN`, `FOREIGN HIT`, `TNT circle`, `TNT HIT|missed`, `BOOM armed`, `BOOM HIT|missed`,
`UNEXPECTED click`. Run it with `XCLIPSEN_SIM_SLAYER=<tier>` on the `spotfarm` scenario (the slayer settings switch on
for that run; the sim's slayer settings come from `XCLIPSEN_SIM_SETTINGS`); the summary adds `RUN slayer sim: ...`
(the counters) and `RUN slayer bot: ...` (`/xclipsen dev spotfarm slayer status`).

```
XCLIPSEN_SIM_WORLD=hub XCLIPSEN_SIM_MODE=spotfarm XCLIPSEN_SIM_AUTOSTEP=true XCLIPSEN_SIM_SLAYER=5 \
  XCLIPSEN_SIM_SETTINGS=slayer.json scripts/sim-autotest.sh 300
```

Not covered: the real Hypixel texts and menus where the research is uncertain (the `/call` answers and refusals, the
claim, the menu slots and lore, the T5 sidebar line), the TNT's real fuse, radius and blocks (slabs and stairs), Slam
Dunk and the bosses' other attacks and damage, the T5 regeneration and heal ticks, a miniboss's real owner (the sim's
own minibosses always come with their chat line), other players hitting the player's boss, Abiphone or Cookie Buff
being missing, and real latency for the menu clicks.

## Kits

| Kit | Hotbar slot 1 (index 0) | Slot 3 (index 2) | Helmet |
|---|---|---|---|
| Hideonleaf (`/hlt kit` on Galatea, `/hlt kit hideonleaf`) | Moonglade Helix Chopper `MOONGLADE_HELIX_CHOPPER` | Aspect of the Void `ASPECT_OF_THE_VOID` | Cow Helmet `COW_HELMET` |
| Farm (`/hlt kit` in the hub, `/hlt kit farm`) | Undead Sword `UNDEAD_SWORD` (iron sword, 10 damage, no attack cooldown) | Aspect of the Void `ASPECT_OF_THE_VOID` | unchanged |

The AOTV is the same in both kits (Etherwarp merged, Tuned Transmission 4); `AotvSimulation` performs etherwarp and
instant transmission in both worlds. The auto kit gives the world's kit on join and respawn.

## AutoTest scenarios

`AutoTest` runs the unattended part: it waits for the world, gives the kit, sets the Hypixel-like ping, applies the
start position, takes a screenshot every 15 s, restarts a bot that stopped on its own (up to 5 times) and ends after
the run time or when the scenario is complete, logging `[AutoTest] RUN ...` summary lines and one `PERF` line.

- `hideonleaf`: the Hideonleaf bot on Galatea, unchanged.
- `spotfarm`: `SpotFarmBot.start(client)` / `stop(reason)` / `isRunning` / `statusLine()` against the ghouls; the bot
  logs its `[SpotFarm]` lines (`docs/spot-farming.md`), the scenario adds the sim's kills, purse gain and bot time.
  Start in the crypt with `XCLIPSEN_SIM_START_AT=golden-ghoul-a` (or any point), or from the spawn to include the trip.
- `travel`: every leg below once with teleports (AOTV) and once walking only, through the shared travel layer itself
  (`TravelTripDriver`: one `TravelTrip`, `goTo(player, x, y, z, radius, allowTeleports, label)` and `tick(client,
  player)` every tick, also between trips; the inputs are owned while a trip runs). Its trace goes to the log as
  `[Travel] ...` lines (`TRIP`, `PLAN#`, `WALK`, `AIM`, `TP`). The player is moved to each trip's start first; arrival
  means being within the leg's radius of the target's feet.

```
[AutoTest] LEG <i>/<n> <from> -> <to>: <ARRIVED or FAILED reason> in <ticks> ticks, <teleports> teleports, <falls> falls, teleports <on|off>
```

Teleports are AOTV teleports the server performed, falls are landings after at least 4 blocks.

| Leg | From | To | Radius | What |
|---|---|---|---|---|
| 1 | hub-spawn (-2, 69, -70) | crypt-entrance (-163, 63, -110) | 1.5 | spawn to the crypt entrance |
| 2 | hub-spawn | golden-ghoul-a (-99, 39, -86) | 1.5 | into the crypt's east chamber |
| 3 | golden-ghoul-a | golden-ghoul-b (-128, 42, -138) | 1.5 | east to west chamber through the tunnels |
| 4 | golden-ghoul-b | graveyard (-148, 72, -103) | 2.0 | out of the crypt |
| 5 | west-hills (-282, 90, 68) | east-dock (161, 69, -67) | 2.0 | across the island, 460 blocks |
| 6 | north-edge (-26, 69, -205) | south-edge (75, 70, 176) | 2.0 | north to south through the village, 390 blocks |
| 7 | south-edge | mountain-top (-30, 177, 67) | 2.0 | up the hub mountain, 107 blocks up |

Other named points: `village` (-20, 71, -41) and every ghoul spot. All points were picked from the terrain with a walk
flood fill from the landing (standable, reachable on foot) and live in `HubMap`.

The `spotfarm` run applies the "Hub Crypt" template once (`SpotFarmPresets.apply("crypt")`: the Ghoul rules, the crypt
spot as the active Hub spot and the Spot Farming module on, saved in the run directory's config) and then drives
`SpotFarmBot` directly through `AutoTestHooks.farmBot()`, restarting it like the Hideonleaf run when it stops on its
own.

## Reports

`scripts/sim-autotest-report.py <client.log> ...` (run by `sim-autotest.sh`) reports Hideonleaf runs as before and adds,
when the lines are present: Spot Farming (kills per mob, kills/h over bot time, time to first kill, stops with reasons,
states entered and seconds per state), travel legs with what the teleport shortcuts save, the ghoul simulation
(spawns, deaths, lifetimes, hits) and the `PERF` line next to the planner's plan times (see [testing.md](testing.md)).

## Terrain dump

`XCLIPSEN_SIM_DUMP_TERRAIN=<file>` writes the planner benchmark's terrain dump (`TerrainDump`, format in its KDoc)
before the bot starts. In the hub it covers every named point plus 64 blocks (the whole walkable hub) with the hub
landing, and its target list is the floors of the named points.

## Limitations

- The terrain comes from la's Bobby cache: no NPCs, holograms or other players, and chunks la never loaded are void.
- Crypt Ghoul and Golden Ghoul numbers (cap, respawn, coins) are estimates, not measurements; the nametag icons Hypixel
  puts in its font are not reproduced (`mobTypeIcon` only marks the slot).
- No other players fight the ghouls yet (a simulated second player is an open point). The other player's slayer boss
  and miniboss only stand there.
