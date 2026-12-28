# Walk to Ore: the commission walker

The Commission Macro (`autominer/CommissionMacro`, a driver of the shared mining engine `AutoMinerBot`) mines the ore
of the most advanced open mining commission in reach. In the Glacite Tunnels, when none of that ore is in reach, it
walks to the next good spot for it, mines there, and throws Pickobulus by a rule. la's brief (2026-12-19): "Commission
macro that walks to the next ore, gemstone or Glacite, and mines it, and has good rules for when to use Pickobulus and
when not. No unnecessary paths, never stuck." Until 2026-12-20 this was the Auto Miner's Commissions preset with its
Walk to Ore setting; la split it into its own module then. Glacite Tunnels only; never in the Dwarven Mines or a
Glacite Mineshaft. The Auto Miner walks with the same pieces, on foot within 6 blocks of its start
([In the Auto Miner](#in-the-auto-miner)).

## Pieces

The walk itself is the shared `automation/travel` ([travel.md](travel.md)): search, steering, camera, warps, recovery and falls.
What belongs to the ore is in `src/main/kotlin/de/xclipsen/ircbridge/autominer/walk/`, pure parts unit-tested in the same
package under `src/test/kotlin`.

| Piece | API | What it does |
|---|---|---|
| `OreIndex` | `OreIndex(familyOf)`; `tick(level, x, y, z, now, budget)`, `covered`, `ores(level, wanted, keep)` | Ore positions by chunk section around the player (4 chunks, ±2 sections), a few sections per tick, refreshed every 300 ticks; `ores` re-checks the live block. No full-world scans. |
| `OreSpots` | `OreSpots.choose(Request(cells, search, ores, ticksPerOre, ticksPerBlock, overheadTicks, reach, maxEvaluated, excluded))` → `Choice(cell, ores, walkTicks, rate, …)` | The next mining spot: among the cells the search settled, the one with the best goal rate `n / (walk · ticksPerBlock + overhead + n · ticksPerOre)`, `n` = goal ores in reach (4.5 from the eye) and visible from it; upper bounds first, at most 48 cells scored exactly. |
| `PickobulusPolicy` | `decide(valueNow, readyTicks, cooldownTicks, state, options, aheadValue, aheadTicks)` → `THROW`/`HOLD`/`NONE`; `blastValue(strengths, goal, miningSpeed)`; `State.observeThrow` | When a ready Pickobulus is worth throwing (below). |
| `OreTrips` | `OreTrips(familyOf, stepsRotation, log)`; `start(Settings)`, `tick(client)`, `requestSpot()`, `pause(reason)`, `resume()`, `retarget(Settings)`, `stop()`; `phase`, `choice`, `failure`, `traveler`, `listener`, `statusLine()` | The driver of the ore part: SEARCHING (index, a `Traveler.survey` within cost 90, once more within 400, `OreSpots` on the planner's thread; spots within `Settings.playerRadius` of another player, excluded and outside `Settings.spotAllowed` skipped, ore behind a player not counted), TRAVELLING (the survey's way handed to `Traveler.goTo`), ARRIVED, NO_SPOT (retried after 100 ticks), PAUSED. A goal the traveler gives up is excluded for 2 minutes, a finished spot for 30 s, and the next one searched. |

The run stops as a failsafe (guard `walk`) after a bad fall (`Traveler.Failure.FALL`), when no way leads back after one, after
three walks given up in a row or 15 s without moving while walking. Every fall logs one INFO line ("Walk fall: …"). Every
other failsafe stays on while walking (forced rotation, teleport, held slot, island, chat).

## In the Commission Macro

`CommissionMacro`, the driver of the mining engine `AutoMinerBot` (engine state `WALKING`, "Walking to ore"; until
2026-12-20 this lived in the Auto Miner's Commissions preset):

- `AutoMinerCommissions.choose(…, walkable, ticksLeft)`: ore of another commission in reach still comes first; with
  none in reach it picks an open commission whose ore the walker may still look for (`walkable`) instead of waiting.
  Fastest first (la 2026-12-20, `CommissionMacro.ticksLeft`): within each group the one with the fewest estimated ticks
  left wins: its amount left (one drop per block assumed) × the ore's mining ticks, plus the way to its best listed spot
  (`GlaciteSpots`, at the walk's pace; none with its ore in reach). The current one stays within
  10 % of the fastest; a commission without a known amount comes after the estimated ones, by progress.
- Far trips (`Settings.farSpots`, on in the macro): when even the wide search finds none of the goal in the loaded
  area, the walk goes to the best listed spot of it (`SpotList.best`: ores over the way there plus their
  mining; the way is 1.4 × the straight line to the nearest listed spot of any ore and the listed ways from there on; at least 48 blocks away, not excluded or by another player, z ≥ 208), leg by leg as the world loads
  ([travel.md](travel.md#how-a-trip-works)). On the run a normal spot search looks every 40 ticks for ore that came into the
  loaded area; the feet turn to it and the far trip ends (outcome "new goal"). Within 3 blocks of the
  spot it arrives (the listed spots within 10 blocks then rest for 6000 ticks, so two mined-out ones never send it to and fro).
- `GlaciteSpots` loads `assets/xclipsen/data/glacite-spots.json` once: per ore family its spots, best first (`[x, y, z,
  blocks]`), and the ways between them (`[spot, spot, blocks walked]`). `scripts/glacite-spots.py` builds it from the merged
  Bobby caches of the Dwarven Mines (command in its head; two to four minutes): feet cells at z ≥ 208 and y ≤ 175 (higher up
  stand the Dwarven Mines' houses, whose terracotta counts as Umber) that lead to the Base Camp and back on foot, without Jump Boost, and are no ore themselves. Per ore the
  cell that yields most is taken and its blocks count as gone, then the next one, so no block counts at two spots; "yields"
  is mined out by hand in the script (reach 4.5, a face in sight, Mining Spread) until a break brings less than half a full
  one. 444 spots: Glacite 60 (best 224 blocks), Umber 57 (60), Tungsten 60 (72), Aquamarine 17 (74), Citrine 29 (55), Peridot
  27 (52), Onyx 23 (52), the six other gemstones 171. The 942 ways are the ones no detour over other spots replaces within a
  fifth; `SpotList.walkFrom` adds up the rest. On arrival the live search still picks the real spot.
- `RoutePlanner` makes a closed round over these spots for the Route Miner ([route-miner.md](route-miner.md)): 1.4 times the
  slowest regrowth long, about the same mining time for every ticked ore.
- `tickWaiting` → `MinerWalk.tickWaiting`: after 12 ticks without a pick, 2 s without the player's own input (`playerActive`:
  their movement keys by the real key state, or the bot's `lastPlayerInputTick`: a turn of the free mouse, an own key
  or button press, an own hotbar change or a deliberate mouse turn against the lock) and with the run's tool in hand
  (never with the AOTV or another item the player took), the walker starts (`start`, `requestSpot` after a finished
  spot, `resume`, or `retarget` for another commission's ore); the bot switches to `WALKING` once the walker walks, so
  the mouse is locked again. A claim trip (`State.CLAIM`) runs before this in `tickWaiting`, so no walk starts during
  one. NO_SPOT marks that ore for 60 s and chooses again at once (another commission whose ore it can reach); with
  none left the bot waits and Idle Timeout ends the run ("none found within walking distance").
- `tickWalking` → `MinerWalk.tickWalking`: attack key up; the player's movement keys pause the walker at once and hand over to `MINING`; an own
  hotbar change or mouse turn hands over to `WAITING` (`handOver` pauses the walker). Arrival hands over to `MINING`.
  A walk keeps its commission until that one is done or gone (`walkGoalOpen`); on arrival the choice runs again, ore in
  reach first. (Choosing on the way flipped between two commissions whenever the other's ore came into reach.) Failsafes while walking: every shared one
  (rotation, teleport, chat) plus guard `walk`: a bad fall, 15 s without moving
  while the walker drives the keys, or three walks given up in a row.
- Settings: goal families = the plan's (the commission's ore), `ticksPerOre` from the known Mining Speed per family,
  spots at least 2 blocks from other players (`MinerWalk.SPOT_PLAYER_RADIUS`; players nearby do not matter otherwise, la
  2026-12-25), spots (`spotAllowed`) and the ores they count
  (`oreAllowed`) only at z ≥ 208 (where the Mithril rows of the Dwarven Mines end, Bobby cache of 2026-12-19).
- A block the miner gives up on (`exclude`) is left alone for 400 ticks, for 6000 once given up again in the same run:
  in the sim run from the tunnel entrance three blocks of packed ice in front of the tunnels (which the sim, like the
  Base Camp, never breaks) kept the miner busy for 12 minutes, so it never ran out of targets and never walked on.
- Pickobulus with Walk to Ore goes through `PickobulusPolicy` (value = commission-ore blocks in the aim's prediction ×
  their mining ticks; cooldown measured from the last use to the next ready).
- AOTV Travel (the option, la 2026-12-20; on the run since 2026-12-25): the traveler may warp along the way
  ([travel.md](travel.md#warps)); `MinerWalk` takes the tool back in hand afterwards.
- The way back (`CampReturn`, shared with the Auto Miner): at 85 Cold (`LocationTracker.currentCold`, the sidebar's "Cold: -N❄") it warps to the
  Base Camp (`AutoMinerBot.travel`, `WarpCommand`), whose campfire resets the Cold, and walks back in; the next cold
  return waits until the Cold fell to 50. A freeze to death ("You froze to death", or the Cold at 95+ just before the
  teleport) is an expected teleport and goes on the same way. After Hypixel announced a restart ("[Important] This
  server will restart soon", or the sidebar's "Server closing: m:ss", `LocationTracker.serverClosingSeconds`) the
  evacuation's world change is expected (`MinerDriver.expectedWorldChange`): the run waits for SkyBlock (90 s at most),
  3 s more for the location, then warps to the camp and walks in. Any other world
  change or far teleport still stops the run.
- `/xclipsen dev commissionmacro status` shows the live `attributes(step= gravity= jump= …)`, `walk=on|off trips=
  arrived= giveUps= warps= (transmissions=) warpFails= gear= pickobulusAverage=`, `cold=`, `returns(…)`, `restart=` and the walker's `statusLine()` (with `autostep=` and the `planning(…)`
  attributes); the debug trace (`[AMDBG]`) logs `WALKER …` lines and one `WALK TRIP …` line per trip.

## Miner walk

`autominer/walk/MinerWalk` drives an `OreTrips` for a module on the mining engine: the waiting and walking
ticks above, the player's own input (`playerActive`, 2 s), the tool in hand, the walk failsafes, the trip counts and the
throw's wait after an arrival. The driver gives when the walk may run (`allowed`), what to walk to (`settings`) and
what happens without a spot (`onNoSpot`) and whether it may warp (`warps`); far spots and the camp stay the Commission Macro's.
The walk counts its warps, takes the tool back in hand once no further one is near, and tells the driver which teleports are its own
(`expectsTeleport`).

## In the Auto Miner

`AutoMinerDriver` walks for its vein (la 2026-12-20): with none of it in reach it walks to the best spot for more of it
whose feet stay within 6 blocks of where the run started (`spotAllowed`, 3D distance from the start feet); the ores a
spot counts may lie anywhere in its reach. No warps, no far spots; the search stops at a path cost of 40 blocks (90 in
the wide one). With no spot there it waits with the mouse free (the walker looks again every 5 s) until the vein grows
back. That wait does not end the run (la 2026-12-20): `VeinRegrowth` keeps every block of the plan's ore mined within
10.5 blocks of the start (6 plus the 4.5 reach; by the run, its Pickobulus, spread or other players, seen through
`LevelChunkMixin` → `MinerDriver.onBlockChanged`) until it is ore again or its regrowth time plus 30 s has passed, and
while one is due (`MinerDriver.regrowthDue`) the engine holds the idle timer at 0; the HUD shows "Waiting for regrowth
(n due)". Regrowth times: the Glacite Tunnels by the wiki (Glacite and gemstones 3 min, Umber and Tungsten 2 min,
Mithril 15 s), the rest of the Dwarven Mines ≤ 20 s (measured in game), other islands none.
With nothing due (nothing mined there, or the regrowth is overdue) Idle Timeout ends the run as before ("none within 6
blocks of the start"); Max Runtime and the failsafes run during the wait too. The walk follows the plan's ore, so during the
Mithril Gourmand it walks to Mithril and with Mineshaft Hunting to the tunnel ores. `/xclipsen dev miner status`
shows `regrowthDue=` and `walk(on|off start= radius= trips= arrived= giveUps= walker(…))`. The engine's step out from under a block over the head
(the ready Pickobulus finds no throw there, `AutoMinerBot.throwStepWanted`) keeps to the same area
(`MinerDriver.allowsStandingAt`).

### Away from the vein and back

The Auto Miner leaves its vein only for a while (la 2026-12-25) and comes back to the feet cell it left (`home`):

- Portal while hunting Mineshafts (`PortalTrip`, pure): the alarm, then `MinerWalk` goes to the hologram of the player's own portal
  (`MineshaftPortals.own`) and lets go within 3 blocks of it (it slides on a little), hands and mouse free. It never goes in: a portal takes a click, and
  nothing here clicks. Only a known way counts; without one the run says so and waits where it stands. A world change now is the player going in
  (`MinerDriver.expectedWorldChange`): the engine stays in `TRAVEL` and touches nothing until they are back in the tunnels or at the
  camp for 3 s; anywhere else the run ends. A portal out of sight for 2 s is gone. Then the run goes back.
- 85 Cold in the tunnels (`CampReturn`): the warp to the Base Camp, there until the Cold is at 5 or below (10 s at most), and back. A
  freeze to death goes on the same way.

Both ways back may warp with the AOTV (Warps on the Way Back, `autoMinerWarpsBack`, on by default, la 2026-12-28); without the item, the
mana or where abilities are off the walk goes on foot, and no warp starts within 12 blocks of `home`. The way to the portal stays on foot: it is short and ends beside something a click enters.

The walk to a fixed place is `OreTrips.place`: while it is set, every search of the walker (a start, a resume, a retry) leads there
instead of to a spot. With a `reach` (the portal) it is searched for around the player first and leads to the walkable cell nearest to
it; without (`home`, a few hundred blocks away after the camp) the traveler finds the way in legs. No picks meanwhile. Back at `home`
the feet take the line again, towards where more ore stands; after the shaft or the camp it is planned anew.

## The standing line of a Mithril vein

The Mithril miner that sneaks along its vein like a player (la 2026-12-25): the Auto Miner plans the line of its vein while it
mines, then its feet work back and forth along it in short bursts, sneak and attack held all the time. All in
`autominer/vein/`, pure and unit-tested, except the survey, the keys (`VeinFeet`) and the overlay.

| Piece | API | What it does |
|---|---|---|
| `VeinMap` | `flood(cells, ores, budget)`, `onBlockChanged(pos, kind, cells)`, `indexOf`, `kind`, `isAlive` | The exposed Mithril and Titanium joined to the crosshair block (26 neighbours, at most 24 blocks away), by position. Mined ore stays on the map and only stops being alive; ore that was mined before the flood joins when it grows back beside the vein. Bedrock is never vein: the world's own would join nearly all of them. |
| `VeinCells` | `enter`, `grow(budget)`, `see(budget)`, `waysFrom(cell)` | The cells the player reaches from where they stand by `WalkCells.move`, on the level or over one block up or down, and only by ways that work back too. Per cell the ore in reach (4.4) and in sight (`OreSpots.visibleFrom`, one ray per face) of the sneaking eye as bits, and a cost: the wall nearer than 2.5 or further than 3.5 blocks, little ore, open sides; a step costs 4 blocks. |
| `VeinLinePlanner` | `run(budget)` per tick → `RUNNING`/`FOUND`/`NO_ORE`/`NO_GROUND`/`OUT_OF_REACH`, `line`; `steps = false` for level ground only | Stations by the most new ore per extra way (until 200 blocks or 9 stations), joined by the cheapest ways; stations, loops and ends that bring little leave; more than 3 cells in a row with fewer than 8 blocks in reach cut the line and the piece with more ore stays; corners are rounded where the ground carries the body and no higher block stands in the way, except around its steps: through those the line leads from middle to middle. |
| `VeinLine` | `length`, `x/z/feetY(s)`, `steps`, `along(block)`, `along(x, z)`, `tangentAt(s)`, `canReach(s, block)` | The line by arc length. |
| `VeinPass` | `direction`, `ahead(s)`, `behind(s)`, `room(s)`, `shouldTurn(s)`, `turn()`, `endBefore(s)`, `open()` | Turns at the end (standing 1.2 blocks before it), or with fewer than 6 live blocks ahead and at least 12 and three times as many behind. A place the feet do not get past ends the pass there for 20 s. |
| `SneakStride` | `tick(ahead, inReach, behind, room)`, `steer(yaw, dx, dz)` → `forward`, `left`, `reroute(...)`, `rest(ticks)`, `breathe()` | When the movement keys go down (crosshair 1.0 to 1.9 blocks ahead, less the longer the feet stood, whatever it does after 1.8 s beyond the pause; or fewer than 4 blocks in reach) and up (the feet caught up, 6 blocks about to stay behind, 0.4 to 0.8 s), all drawn per burst. With 6 blocks more in reach than would stay behind, the ones behind no longer hold it; and which: W, A, D or W with a side key, whatever leads along from where the camera looks, never S. |
| `VeinWalk` | `tick(body, target, hold, settle, blind)` → `forward`, `left`, `jump`, `sneak`; `s`, `isOff`, `nextOre()` | The feet on the line: bursts, turns and the one-block steps. A step is tried out with `WalkMotion` first: down, sneak goes up for one or two ticks at the edge once the body then lands on the floor below, the keys down again in the air at the latest; up, a sneaked jump. It has to come to rest beside the line also when the look turns 20 degrees otherwise on the way or the first tick takes it a little further or less far; no step begins while the look swings fast, and one is called off when it jumps away before the body has left the edge. No keys go down that would bring the body to rest more than 0.8 blocks beside the line: the next best pair that stays there takes over, or the burst ends. Hanging (sliding along a wall is no progress), it steps aside twice, then turns. Beside the line or on another floor it is `isOff` and leaves the keys alone. Sneaking holds it at every edge, and no key goes down that would carry it into something harmful or a cell closed by `PadGuard` (the line itself keeps a block away from both). |
| `VeinThrows` | `ahead(walk, now, lossPerTick)`, `best(s)` | The live ore a Pickobulus takes from a place on the line (the blast around the best block in sight within 12 blocks), and the densest place among the next 3 blocks of way, the way back after a turn included. `AutoMinerDriver.throwHoldMs` asks `PickobulusPolicy` with it (a throw's worth in blocks): a ready throw waits for a spot whose extra blocks outweigh the delay of the cooldown, at most 3 s. For the throw itself the feet stand still. |
| `VeinOrder` | `extraTicks(pos)` | The order of the ore in reach for `AutoMinerTargeting` (`TargetRequest.order`): what falls behind next first, Titanium always, single blocks and what is behind already last. |
| `VeinFeet` | `tick(...)`, `leadOn(player)`, `letGo()`, `needsWalk` | The player's keys (`WalkKeys`, `AutomationInput.sneak`) for the walk. Without ore in reach, or with none of it in sight, the eyes turn to the next ore ahead (first to the way, when it lies behind the look) and the feet go on; in an empty vein they stand and the eyes wait on the block due back first (`VeinRegrowth.next`). The player's own keys or hands rest it for 2 s; from beside the line `MinerWalk` goes back to one of its cells. |
| `VeinSurvey` | `begin(client, ore, steps)`, `tick()`, `onBlockChanged(pos, state)`, `map`, `line`, `clear()` | A vein of the world with its planner, at most 1.5 ms of it per tick. `AutoMinerDriver.survey` is the run's: begun at its first Mithril or Titanium block (again after 5 s when no line came of it, or once the player is 24 blocks away), fed with every block change, gone with the run. `/xclipsen dev miner status` shows it under `line(...)`, the trace writes a `LINE` line once it is planned. |
| `VeinLineOverlay` | `/xclipsen dev miner line show`, `show level`, `off`, `status` | Draws the running Auto Miner's line, else one planned for the vein under the crosshair (always with `show level`): the line (pink), its steps (amber), ore in reach (green), out of reach (red) and mined (grey). |

Three veins cut from cached terrain (`src/test/resources/veins`, block classes only) against the research's prototype,
which casts five rays per face and has no cut:

| Vein | Ore | Reached (prototype) | Length (prototype) | Steps (prototype) | Slices |
|---|---|---|---|---|---|
| Tunnels 173 | 157 | 128, 82 % (129, 82 %) | 7.0 (7.0) | 4 (4) | 14 |
| Tunnels 80 | 262 | 201, 77 % (204, 78 %) | 17.2 (15.0) | 5 (5) | 26 |
| Dwarven Mines 122 | 200 | 153, 77 % (173, 86 %) | 11.2 (20.0), cut at 5 cells without ore | 0 (0) | 25 |

A plan took 7 to 11 ms in all on the test grid, about 0.5 ms per slice; the time in the game shows in `status`.

## Pickobulus

Facts:

- Blast: the exposed SkyBlock ores within −3..+2 blocks of the impact on each axis (the mod's Pickobulus Helper rule,
  checked against "Your Pickobulus destroyed N blocks!"); the wiki says "mining ores within a 3 blocks radius", with
  "Ores" covering blocks, ores, gemstones and Dwarven Metals. Mining Spread and Gemstone Spread do not apply to it.
  ([Core of the Mountain](https://hypixelskyblock.minecraft.wiki/w/Core_of_the_Mountain))
- Cooldown: 60/50/40 s by level (wiki, same page); reductions stack multiplicatively (Tier 4 daily buff −20 %, Tier 8
  Glacite Mineshafts −25 %). la's trace of 2026-12-19 measured 35.5 to 36 s (45 s earlier that day). An Alpha changelog
  of 2024 mentions a 2.5 block radius ([Changelog/2024/August 20](https://hypixelskyblock.minecraft.wiki/w/Changelog/2024/August_20));
  the mod keeps the measured −3..+2 rule.
- Regeneration in the Glacite Tunnels: Glacite and gemstones 3 minutes, Umber and Tungsten 2 minutes, Hard Stone and
  Mithril 15 s ([Glacite Tunnels](https://hypixelskyblock.minecraft.wiki/w/Glacite_Tunnels)). Pickobulus blocks count
  half towards the Mineshaft pity (same page).
- Commissions: the tunnels' collector commissions ask to collect 1,500 of a material (Glacite, Umber, Tungsten,
  Aquamarine, Citrine, Onyx, Peridot) ([Commissions](https://hypixelskyblock.minecraft.wiki/w/Commissions)), so they
  count the material collected, which Pickobulus drops are; no source says otherwise. Players note that Glacite
  commissions go much faster with Pickobulus
  ([forum](https://hypixel.net/threads/why-nerf-commissions-glacite-tunnels.5770253/)).
- Mining ticks: `round(strength · 30 / speed)`, at least 4 (`HypixelOres.miningTicks`): Glacite 6000, Umber and
  Tungsten 5600, the tunnel gemstones 5200, gray Mithril 500. At la's 2466 Mining Speed a Glacite block takes 73 ticks,
  a gray Mithril block 6, so one Glacite block in a blast is worth twelve Mithril blocks.

Rule (`PickobulusPolicy`, value of a throw = commission-ore mining ticks it saves; V = running average of the values
thrown, C = cooldown):

- Throw at once when the throw saves at least 60 % of V (200 ticks before the first throw, about three Glacite
  blocks at 2466 speed).
- A weaker throw is held for at most 300 ticks (15 s): walking on to the next spot may bring a cluster; after that
  anything worth at least 20 ticks goes.
- Hold for a better throw ahead only when it saves more than the delay costs (`ahead − now > h · V / C`; the API takes
  the ahead value, the Auto Miner does not pass one yet).
- No throw without a block of the commission's ore in the blast (other ores count 10 % of their mining time).
- In the Auto Miner the commission's waste rule (`AutoMinerCommissions.pickobulusWaste`: no throw that breaks more than
  the commission still needs, none from 90 % with the amount unknown) goes first; the policy only applies with Walk to
  Ore in the Glacite Tunnels; the throw also waits up to 2 s after a walk until the player stands (a throw while
  still sliding missed in the sim). V and C are measured in the run: C from the use to the next ready (20..120 s).

Evidence, phase-1 walker runs, 10 min each, Glacite goal, start −40.5,146,358.5, 2466 speed, 36 s cooldown, 3 min regen
(details in "Sim results"): rule 57.2 Glacite/min (101 mined + 471 by Pickobulus, 15 throws, average 2298 ticks saved),
always 52.7/min (89 + 438, 17 throws, average 1898), off 16.0/min (160 mined). Pickobulus multiplies the Glacite rate
about 3.6×, so the rule throws on every reasonable cluster; holding weak throws for up to 15 s gave 8.5 % more than
throwing at once (one run each, so within noise, but never worse). Holding longer is not worth it: the cooldown only
starts with the throw, so a 15 s hold at a 36 s cooldown already costs up to 30 % of one throw.

## Offline test world

- Terrain: `python3 -I scripts/merge-bobby-regions.py --box=-272,271,-256,767 data/glacite-region
  <bobby-2026-12-19b>/…/overworld/679 <older bobby>/679` (fresh cache first; every region file parsed). Coverage
  (`scripts/glacite-tunnels-report.py`, 256 tunnel chunks, exposed = a face touching air, y 113..235):

  | Ore | Blocks | Exposed |
  |---|---|---|
  | Glacite (packed ice) | 38534 | 18012 |
  | Umber | 7929 | 4403 |
  | Tungsten | 8120 | 3881 |
  | Aquamarine | 582 | 531 |
  | Citrine | 861 | 778 |
  | Peridot | 477 | 434 |
  | Onyx | 733 | 647 |

- The Bobby folders `802`–`857` of the same cache are single Glacite Mineshaft instances and are not merged.
- Sim: `scripts/sim-autotest.sh` with `XCLIPSEN_SIM_SCENARIO=mining` and the terrain; z ≥ 208 is the Glacite Tunnels
  zone in the sidebar. The regeneration delays default to the wiki's times (docs/testing.md).
- `scripts/sim-walker.sh [seconds]`: the walker alone (`WalkerSim`: walker + `ScriptedMiner` limited to the goal +
  a harness Pickobulus by `rule`, `always` or `off`), report `scripts/sim-walker-report.py` with an unbounded
  reference search per trip for detours (> 1.5 × the shortest path).
- `XCLIPSEN_TRIP_PROFILE=P0 scripts/sim-travel.sh glacite 10,12,13`: the 14 fixed trips through the tunnels without mining,
  as they ran for phase 4 below; the other islands, trips and player profiles are in docs/testing.md ("Travel simulation").
- `scripts/sim-walk-to-ore.sh [seconds]`: the Commission Macro itself (`XCLIPSEN_SIM_MINER=commission`) with the sim's
  Glacite Tunnels commissions (`XCLIPSEN_SIM_COMMISSIONS=glacite`: Glacite, Umber, Tungsten and Onyx Collector) and the
  kit drill's simulated Pickobulus (`pickobulusAbility=true`, `SimPickaxeAbility`: tab line "Pickobulus: Available" /
  "Ns", right click, the three chat lines, 36 s cooldown), report `scripts/sim-walk-to-ore-report.py` (its `travel:`
  line counts etherwarps and transmissions by outcome, and the camp-to-first-ore ticks).
- The way into and back to the tunnels: `/warp camp` in the Dwarven world ("Warping..." and the camp warp point
  0.5, 128, 200.5); `XCLIPSEN_SIM_SET=coldPerMinute=N` makes Cold rise in the tunnels (sidebar line through the
  location override), the Base Camp resets it, and 100 freezes the player back to the camp. A start from the camp:
  `XCLIPSEN_SIM_START_AT=0.5,128,200.5`.

## Sim results

### Phase 1: the walker alone (`scripts/sim-walker.sh 600`)

10 min each, 2466 Mining Speed, 36 s Pickobulus cooldown, the harness miner limited to the goal ore. Detours: trips
whose walked length is more than 1.5 × the unbounded shortest path (reference search per trip; trips of 4+ blocks).

| Run | Start | Goal/min | Mined + Pickobulus | Walk % | Trips (arrived) | Stuck | Replans | Detours / judged | Walked/ref median (p90) | Throws | Avg throw |
|---|---|---|---|---|---|---|---|---|---|---|---|
| glacite, rule | −40.5,146,358.5 | 57.2 | 101 + 471 | 3.7 | 11 (11) | 0 | 2 | 0 / 10 | 1.07 (1.12) | 15 | 2298 t |
| glacite, always | −40.5,146,358.5 | 52.7 | 89 + 438 | 4.9 | 12 (12) | 0 | 2 | 1 / 11 | 1.09 (1.17) | 17 | 1898 t |
| glacite, off | −40.5,146,358.5 | 16.0 | 160 + 0 | 0.9 | 8 (8) | 0 | 0 | 1 / 5 | 1.10 (1.45) | 0 | – |
| umber, rule (2 min regen) | 108.5,122,309.5 | 29.1 | 66 + 225 | 3.4 | 22 (22) | 0 | 0 | 4 / 14 | 1.24 (1.62) | 10 | 1540 t |

- No run got stuck: every trip arrived, no hard stuck, no falls; the planner's path was 1.03–1.49 × the straight line.
- Detours: 6 of 40 judged trips. Four are the same 4.8-block umber trip with a one-block drop (walked 7.8–8.8), one
  is an 11.4-block Glacite trip walked as 20.3, one followed a replan (10.0 vs 6.4). Five of the six coincide with the
  sim server's "standing on air - force-sending blocks below" resync, which also shows on many normal trips, so the
  cause is not proven; `walked` sums the per-tick horizontal moves, so a position correction counts twice.
- The umber run spent 53 % of its time without a spot within walking distance: Umber is scarce around that start
  and regenerates in 2 minutes. The Commission Macro handles this by choosing another commission ([In the Commission Macro](#in-the-commission-macro)).

### Phase 2: the Auto Miner with Walk to Ore (`scripts/sim-walk-to-ore.sh 720`)

Commissions preset with Walk to Ore, the sim's Glacite Tunnels commissions in the tab list (Glacite 60/450, Umber
6/150, Tungsten 3/150, Onyx 0/100, a slayer one), 2466 Mining Speed, simulated Pickobulus (36 s), 3 min regeneration,
12 min each. Trips: walks started (arrived, or ended by another commission's goal); detours: walked > 1.5 × planned
(trips of 4+ blocks); ore/min counts mined and Pickobulus blocks; done: commissions completed.

Final code (`d2373fe` and later; the first four rows `622f469`, without the walk keeping its commission):

| Run | Start | Trips (arrived) | Walk % | Mine % | Walked/planned median (max) | Detours | Stalls | Throws (empty) | Ore/min | Done |
|---|---|---|---|---|---|---|---|---|---|---|
| glacite | −40.5,146,358.5 | 12 (11) | 2.7 | 95.2 | 1.03 (1.25) | 0 | 0 | 11 (0) | 49.1 | 2 |
| entrance | −10.5,121,208.5 | 16 (14) | 4.7 | 92.3 | 1.05 (1.19) | 0 | 1 | 16 (0) | 59.4 | 3 |
| umber | 108.5,122,309.5 | 21 (14) | 4.7 | 92.5 | 1.05 (1.56) | 1 | 0 | 15 (0) | 61.1 | 3 |
| onyx | −72.5,130,404.5 | 70 (13) | 13.2 | 84.0 | 1.09 (1.28) | 0 | 0 | 17 (0) | 56.9 | 3 |
| onyx, walk keeps its commission | −72.5,130,404.5 | 13 (13) | 4.3 | 92.9 | 1.07 (1.22) | 0 | 0 | 16 (0) | 61.4 | 3 |
| umber, walk keeps its commission | 108.5,122,309.5 | 14 (14) | 4.4 | 92.9 | 1.07 (1.25) | 0 | 0 | 14 (0) | 53.4 | 2 |

Earlier code (what the runs found):

| Run | Code | Result | Found |
|---|---|---|---|
| smoke, 3 min | `bfacf45` | 4 trips, 54.3 ore/min, 1 of 4 throws broke nothing | a throw right after a walk, still sliding, missed by 6 blocks: the throw now waits until the player stands |
| glacite, first set (240/60/60/40) | `025d09a`; the first try before the snow fix | first try: NO_SPOT "not standing on a walkable cell" after 2 min, stopped; then all 4 commissions done in 6.2 min, 61.4 ore/min, one 315-block walk to Onyx (27 s, 2 replans) | snow layers of 3–4 were neither floor nor passable; the set was too small for 10 minutes |
| glacite | `7d80812` | 15 trips, 2 detours (2.23: stall + back-off; 1.73: final drop), 52.6 ore/min | a drop onto the spot overshot and walked back: a landed final drop within 1.5 blocks now arrives |
| entrance | `7d80812` | 1 trip, 12.0 ore/min: 12 min re-digging three blocks of packed ice in front of the tunnels | ore in front of the tunnels drew a spot to their edge; a block given up twice now stays out 5 minutes |
| umber | `7d80812` | 25 trips, 58.5 ore/min, 1 fall (2.75 blocks, replanned) | – |
| onyx | `622f469` | 57 of 70 walks ended by a new goal, 13 % walking | the choice flipped between Umber and Glacite on the way: a walk now keeps its commission |

- No run got stuck or gave a walk up; no walk failsafe fired; every Pickobulus throw after the fix broke ore.
- The walker spends 3–5 % of the time walking; the miner mines 92–95 %. Pickobulus brings 69–77 % of the ore.
- The phase-1 umber run again with the snow and drop fixes (`061347b`, `sim-walker.sh`): 47.8 goal ore/min (was 29.1),
  0 % without a spot (was 53 %), 0 of 13 detours (was 4 of 14), walked/ref median 1.08, max 1.17.


### Phase 3: AOTV travel, the way back, far trips (2026-12-20, server at load 20–31, client 1–20 fps)

| run | setup | result |
|---|---|---|
| s2-aotv | tunnel start, 360 s | 74.4 ore/min over 4.45 min; 2 plain teleports and 1 etherwarp landed, 0 refused; stopped by the walk fall failsafe (4.8 blocks) when a 5-jump climb dropped back down |
| s3-cold-return2 | tunnel start, `coldPerMinute=40`, 540 s | 3 returns at 85 Cold, each one `/warp camp`, then out of the camp with the guard resting; camp to first ore 185, 123, 182 ticks; 10/10 trips arrived, 9 etherwarps and 10 plain teleports landed (2 dropped after the stop); 52.6 ore/min. (Before `CampWarp.begin(campOnly)` the return counted the tunnels as arrived, never warped, and the player froze to death each time.) |
| s3-far-peridot | `XCLIPSEN_SIM_COMMISSIONS=peridot`, start 10.5,121,211.5 next to the camp, 300 s | 2 far trips, both arrived (to a listed 44-ore spot, then 175.6 blocks to a 37-ore one, planned as one 275-block leg, 441 ticks); commission done in 3.84 min |
| s3-portal | `XCLIPSEN_SIM_PORTAL_AT=60` | Stop at Mineshaft: stopped at the portal line (the Auto Miner has walked to the portal since 2026-12-27) |

The start at the camp warp point itself (`XCLIPSEN_SIM_START_AT=0.5,128,200.5`) once let a slow client fall through
the not yet loaded camp before the server put it back (a teleport failsafe); `AutoTest` now waits up to 400 ticks for
the player to stand at the start position before it starts the miner.

## Not verified in game

- Walking on Hypixel: the walker only presses vanilla movement keys, but Hypixel's movement checks, other players and
  mobs in the tunnels (Glacite Walkers, Ice Walkers) were not part of any run.
- The tunnels change: the terrain is la's Bobby cache of one day; Hypixel's real ore layout and regeneration differ.
- Packed-ice sliding was tuned on the sim's vanilla physics; Hypixel's lag and corrections were not.
- The Pickobulus blast rule, its exact cooldown at la's level and whether every blasted block counts for the
  commission come from the sources above and la's trace, not from a test with Walk to Ore.
- The yield to the player's keys reads the real key state (`KeyMapping.isDown` field); a toggle-sprint or a
  remapped key was not tried.
- The hand-over paths (the player's own hotbar change or mouse turn while walking, the AOTV while waiting) and a Royal
  Pigeon claim trip next to a walk never ran in the sim: the sim has no player input and its kit no pigeon.
- The zone edge: the sim (and the walker) treat z ≥ 208 as the Glacite Tunnels and the packed ice in front of them as
  unbreakable, from la's Bobby cache; where Hypixel's zone really starts and whether that ice breaks is not checked.
- Snow layers: three or four layers count as floor now (they are all over the tunnels); stepping on and off them was
  only run on vanilla physics.
