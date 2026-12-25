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

The walk itself (`Walk…`, `HopScan`, `PlayerCells` below, and `EtherwarpHops` and `EtherwarpStep`, the warps) is in
`src/main/kotlin/de/xclipsen/ircbridge/automation/travel/`, shared by every bot that walks; what belongs to the ore is in
`autominer/walk/`. Pure parts are unit-tested in the same packages under `src/test/kotlin`.

| Piece | API | What it does |
|---|---|---|
| `WalkCells` | `move(cells, x, y, z, dir, out, physics)` → `NONE`/`WALK`/`JUMP`/`DROP` with the target feet; `standable`, `passable`, `penalty`, `lineWalkable`, `standingCell` | Walkable cells over the shared `WarpCells` view (`EtherwarpRays.levelCells`): 2 blocks of room, a solid floor (slabs, stairs and snow layers by their collision top), rises walked where every single one on the way is within the step height (a stair from its low side is two of half a block, from any other side one of a whole block), else jumped up to the jump apex less 0.05; up to a block down is the next step of a slope and walked (`SLOPE_STEP`), deeper a drop of up to 2 blocks (by the safe fall distance), all from `WalkPhysics` (vanilla: step 0.6, jump 1.2); lava, fire, magma, powder snow, cobwebs, cactus and water in the body are never entered. Penalties: next to a wall 0.12, at an edge 0.5, next to harm 3.0. `lineWalkable` is the straight line of a body (floor under it all along, up and down stairs and slopes, head room) and gives the ground below it. `standingCell` hanging over an edge is the block that carries the body, not a lower floor beside it. |
| `WalkPhysics` | `WalkPhysics(stepHeight, gravity, jumpStrength, safeFallDistance, fallDamageMultiplier, speed)`; `read(player, stepHeight)`, `jumpHeight`, `jumpReach`, `maxDrop`, `maxFall`, `runSpeed`, `movesDiffer` | The player's movement attributes and Jump Boost (+0.1 jump strength and a block of safe fall per level), read live instead of vanilla's constants: the Autostep talisman's step height (1.2, kept through a sneak by `Autostep.Tracker.planned`) walks up a full block, the Gravity Talisman's gravity lowers the jump apex (`jumpApex`: 1.25 at 0.08, 0.93 at 0.12, so no full-block jump). |
| `WalkMotion` | `tick(inputX, inputZ, jump, yaw, sneak)`; `x/y/z`, `vx/vy/vz`, `onGround`, `stepHeight`, `speed`, … | Vanilla's body movement for one tick on `WarpCells`: acceleration by speed and friction, collisions axis by axis, stepping up, gravity, the sneak at an edge. The steering looks ahead with it, and the tests walk with it. |
| `WalkSearch` | `WalkSearch(cells, start, goal = NO_GOAL, maxNodes, maxCost, bannedEdges, floorCost, physics)`; `run(budget)` per tick → `RUNNING`/`FOUND`/`EXHAUSTED`; `pathTo`, `partialPath`, `forEachSettled`, `costOf` | Grid Dijkstra (no goal: every cell within `maxCost`) or A* (with a goal, admissible octile heuristic) in slices, 8 directions without corner cutting. Costs in blocks of a flat run at the player's speed: length + 8 ticks per jump + 1.5 ticks per block down, up a stair at least 2 ticks and up a full block or slab 1, + penalties + `floorCost` (the walker prices ice floors 0.4). Banned edges let a replan go around a step it stalled on. |
| `WalkPath` | `WalkPath.smooth(cells, raw)`; `length`, `gridLength`, `jumps`, `drops`, `segmentKind`, `pointX/Z/Feet`, `arcs`, `pointAt`, `cellAt`, `cellArc`, `tail` | Pulls the grid path taut: a waypoint is dropped while the straight line to a later one is walkable for the body (`lineWalkable`, stairs and slopes included, with the step height the way was planned with), segments at most 16 blocks; jumps and drops stay waypoints. Points and cells by arc length for the look-ahead and the warps, the ground at every arc (`groundAt`) and its slope without the single steps (`slopeAt`, for the camera). |
| `WalkFollower` | `WalkFollower(cells, path, ahead, slippery, physics)`; `update(x, y, z, vx, vz, onGround, friction)` → `Steer(targetX/Z, lookX/Y/Z, groundY, sprint, jump, brake, clear, arrived, progress, offPath, segment, way)`; `onWay(x, y, z)` | Pure pursuit: the feet head for the furthest point up to 4 to 6 blocks ahead on the path (drawn per walk) that a straight walkable line reaches, over stairs and slopes too, so corners come out round; in the air simply that far ahead; without a clear line back onto the path. The look point moves along the path the same way, its height along the slope. Jump only at a planned jump (what the body does not step up), on its axis; brake in time to coast into the end or on slow ice (coast = v / (1 − 0.91·friction): 2.2 blocks of glide per block/tick on stone, 9.2 on packed ice), arrival within 0.3 (0.6 when standing) once the coast stays on the ground. `onWay`: feet that land there are on the path further on or a straight walk beside it. |
| `WalkSteering`, `WalkEdges` | `update(steer, body, release)` → `forward/left/sprint/jump/sneak/lost`; `slide(cells, body, from, way)` → `STAYS`/`LANDS`/`FALLS`, `supported`, `centred`, `staysOn` | The keys for the next tick. They go down only while one more tick of them, for the camera now and where it turns to, and none after it still ends on the ground or, after a fall of up to 11.5 blocks, on the way (`WalkMotion`, `WalkFollower.onWay`): stairs, slopes and drops are run down at full speed over several steps at once, and the run slows down just in time at a hole, lava or a tight turn behind them. Otherwise the keys go up, and sneak goes down where even that would leave the ground; vanilla then stops at the edge by itself. |
| `WalkFalls` | `update(…)`, `depth`, `stopReason(blocks, harmful, sinceLast)` | An unplanned fall: depth from the last ground, and whether it ends the run (below). |
| `HopScan` | `HopScan(cells, path)`; `step(…)`, `best(progress, pace, usable)`, `prepareTicks` | Looks ahead along the path (20 blocks, a launch point every 2.5) for the warp that covers the most path per tick, a few tries per tick. |
| `OreIndex` | `OreIndex(familyOf)`; `tick(level, x, y, z, now, budget)`, `covered`, `ores(level, wanted, box, keep)` | Ore positions by chunk section around the player (4 chunks, ±2 sections), a few sections per tick, refreshed every 300 ticks; `ores` re-checks the live block. No full-world scans. |
| `OreSpots` | `OreSpots.choose(Request(cells, search, ores, ticksPerOre, ticksPerBlock, overheadTicks, reach, maxEvaluated, excluded))` → `Choice(cell, ores, walkTicks, rate, …)` | The next mining spot: among the cells the search settled, the one with the best goal rate `n / (walk · ticksPerBlock + overhead + n · ticksPerOre)`, `n` = goal ores in reach (4.5 from the eye) and visible from it; upper bounds first, at most 48 cells scored exactly. |
| `PickobulusPolicy` | `decide(valueNow, readyTicks, cooldownTicks, state, options, aheadValue, aheadTicks)` → `THROW`/`HOLD`/`NONE`; `blastValue(strengths, goal, miningSpeed)`; `State.observeThrow` | When a ready Pickobulus is worth throwing (below). |
| `CommissionWalker` | `CommissionWalker(familyOf, stepsRotation, log)`; `start(Settings)`, `tick(client)`, `requestSpot()`, `pause(reason)`, `resume()`, `retarget(Settings)`, `stop()`; `phase`, `trip`, `listener`, `statusLine()` | The driver: SEARCHING (index, Dijkstra in slices of 3000 nodes per tick within cost 90, once more within 400, `OreSpots`; spots within `Settings.playerRadius` of another player, excluded and outside `Settings.allowed` skipped, ore behind a player not counted), WALKING (`WalkFollower`, camera along the path through `HumanRotation`, the nearest WASD direction through `WalkKeys`), recovery (below), ARRIVED, NO_SPOT (retried after 100 ticks), PAUSED. |
| `WalkKeys` | `activate`, `deactivate`, `forward/back/left/right/jump/sprint`, `playerPressing()` | The movement key states while a bot walks (also the Auto Miner's short steps while it mines, `AutoMinerBodyMoves`, never while the walker searches or walks) (`KeyMappingMixin`, after the Hideonleaf bot, before `AutomationInput`); `playerPressing` reads the player's real keys (`KeyMappingAccessor.xclipsenRawDown`). |

### Recovery ("never stuck")

- No progress along the path for 25 ticks is a stall. Within 1.3 blocks of the end on the last walk segment it counts
  as arrived. Otherwise: stall 1 backs off for 6 ticks and replans, stall 2 replans with the stalled step banned, stall 3
  excludes the spot for 2 minutes and searches again.
- A stall with another player's hitbox within 0.8 blocks ahead (event `PLAYER`) plans the way around them instead: their
  body's cells count as walls (`PlayerCells`) until the next spot search, straight on when there is no way around. It is
  no stall of the three above; `PlayerInWay` stops the run after 10 s (`docs/bot-safety.md`).
- Off the path by more than 1.6 (2.6 on ice, 4 with a clear line onto the path ahead: a cut corner), a fall more than 1.5 below the path, or a trip far over its planned time
  replans from where the feet stand (A* in slices, 40000 nodes); without a walkable cell under the feet it waits up to
  8 × 10 ticks. More than 6 replans give the spot up.
- Attributes: the walker reads step height, gravity, jump strength, safe fall distance and fall damage multiplier every
  tick (`WalkPhysics`); the Autostep talisman's full step counts for planning through sneaks
  (`Autostep.Tracker`: Hypixel drops it while sneaking, so every etherwarp would otherwise switch it off).
  Right after a sneak the feet walk against such a step until the height is back, without the jump key; an etherwarp that
  would land right in front of one counts 4 ticks more (`HopScan`). Only 10 unsneaked ticks without the height count the
  talisman as off: one new plan, which jumps.
  A change of the moves they allow searches or plans the way again at once, without a restart.
- A fall deeper than a planned drop allows (`WalkPhysics.maxDrop`) that does not end on the way (`WalkSteering.lost`; a hop
  down a slope does): keys up until the feet land, then the way is planned again from there. In both mining modules ([`MinerWalk`](#miner-walk)) the run stops only when it falls 12 blocks or more,
  lands in something harmful, finds no way back, or falls again within 60 s (`WalkFalls.stopReason`). Each fall logs one
  INFO line ("Walk fall (walking on|stop)") with position, start, segment, camera, speed and landing.
- Three walks given up in a row or 15 s without moving while walking also stop the run as a failsafe (guard `walk`). Every other failsafe stays on while walking (forced
  rotation, teleport, held slot, island, chat).

## In the Commission Macro

`CommissionMacro`, the driver of the mining engine `AutoMinerBot` (engine state `WALKING`, "Walking to ore"; until
2026-12-20 this lived in the Auto Miner's Commissions preset):

- `AutoMinerCommissions.choose(…, walkable, ticksLeft)`: ore of another commission in reach still comes first; with
  none in reach it picks an open commission whose ore the walker may still look for (`walkable`) instead of waiting.
  Fastest first (la 2026-12-20, `CommissionMacro.ticksLeft`): within each group the one with the fewest estimated ticks
  left wins: its amount left (one drop per block assumed) × the ore's mining ticks, plus the way to its best listed spot
  (`GlaciteSpots`, straight distance × 1.4 at the walk's pace; none with its ore in reach). The current one stays within
  10 % of the fastest; a commission without a known amount comes after the estimated ones, by progress.
- Far trips (`Settings.farSpots`, on in the macro): when even the wide search finds none of the goal in the loaded
  area, the walker travels to the best listed spot of it (`GlaciteSpots.best`: ores over the way there plus their
  mining, at least 48 blocks away, not excluded or by another player, z ≥ 208). It plans an A* towards that spot as far
  as the loaded world goes (`partialPath`) and walks (and warps) that leg; at each leg's end a normal spot search runs
  first (ore that came into the loaded area on the way ends the far trip, outcome "ore on the way"), else the next leg
  plans. Within 3 blocks of the spot it arrives (that listed spot then rests for 6000 ticks, so two mined-out ones
  never send it to and fro); two legs in a row that bring it less than 4 blocks closer, or 24 legs,
  give the spot up (excluded like a stuck spot). The trip-time check runs per leg; legs are not replans.
- `GlaciteSpots` loads `assets/xclipsen/data/glacite-spots.json` once (`[x, y, z, ores]` per ore family, best first).
  `scripts/glacite-spots.py` builds it from a Bobby cache of the tunnels (`python3 -I scripts/glacite-spots.py
  data/glacite-region src/main/resources/assets/xclipsen/data/glacite-spots.json --source "…"`): feet cells at z ≥ 208
  and y ≤ 175 (higher up stand the Dwarven Mines' houses, whose terracotta counts as Umber), ranked by exposed ores of
  the family within the walker's 4.5-block reach, 10 blocks apart, at most 48 per ore. From the Bobby cache of
  2026-12-19: Glacite 48 spots (best 94 ores), Umber 48 (55), Tungsten 48 (61), Aquamarine 20 (46), Citrine 30 (51),
  Peridot 18 (44), Onyx 24 (43). Line of sight is not checked there; on arrival the live search picks the real spot.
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
  (rotation, teleport, chat) plus guard `walk`: a fall `WalkFalls.stopReason` stops for, 15 s without moving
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
- AOTV travel (`warpGear`, the AOTV Travel option, la 2026-12-20; on the run since 2026-12-25). In steps:
  1. `HopScan` looks along the path ahead for launch points: an etherwarp (`EtherwarpHops.find`, sneaking eye) that saves
     at least 12 blocks, or an instant transmission (`EtherwarpHops.findTransmission`, 8 + Tuned Transmission blocks, a
     landing under both of Hypixel's close-floor outcomes) that saves at least 7, each only when faster than running.
  2. `EtherwarpStep.beginRunning` starts as many ticks before the launch point as hand, turn and sneak need
     (`HopScan.prepareTicks`). The keys go on along the path; the camera follows the aim, a random robust point drawn per
     warp. A transmission clicks at full run without sneak; an etherwarp sneaks at the end and clicks while creeping.
  3. It clicks once the ray from the exact eye hits robustly with both the rotation the server has and the camera's, after
     0 to 3 ticks (`clickDelay`) and at least 5 to 8 ticks after the last warp's click (`clickGap`). The crosshair guard
     checks once more when vanilla consumes the click. The feet stand only when the creep does not get there: 10 ticks
     without a hit, a dropped click, or the next steps would lose sight of the target.
  4. In flight the next warp is planned from the landing cell; the camera turns to it at once and sneak stays down between
     two etherwarps. Passed its launch point (2.5 blocks for a transmission, 4 for an etherwarp) a warp is dropped.
  A landing on another path cell is fine for a transmission; one off its cell but within its range + 2 blocks plans the
  walk on from there (`elsewhere`), and so does an etherwarp that lands on another block along its click's ray
  (`EtherwarpRays.landingOffRay`); anything else is a foreign teleport and a failsafe stop. A click the walk gave up keeps
  explaining its teleport for 30 ticks (`CommissionWalker.lateWarp`), and "There are blocks in the way!" ends a
  transmission's wait only after 12 ticks: Hypixel says it for a shortened transmission too, before the teleport (live
  2026-12-20). Events: `WARP` (etherwarp), `AOTV` (transmission).
- Snow (live 2026-12-20 and 2026-12-24, four failsafe stops): Hypixel's etherwarp ray stops on every snow layer, a single
  one without collision too, and the player lands on top (feet at snow y + 1.05) and drops onto it. `WarpBlocks` therefore
  lets no snow layer pass, and `EtherwarpHops.floorTarget` aims at the snow itself (`EtherwarpRays.coverOf`) when the walk
  cell holds one or two layers.
- The way back (`beginReturn`): at 85 Cold (`LocationTracker.currentCold`, the sidebar's "Cold: -N❄") it warps to the
  Base Camp (`AutoMinerBot.travel`, `WarpCommand`), whose campfire resets the Cold, and walks back in; the next cold
  return waits until the Cold fell to 50. A freeze to death ("You froze to death", or the Cold at 95+ just before the
  teleport) is an expected teleport and goes on the same way. After Hypixel announced a restart ("[Important] This
  server will restart soon", or the sidebar's "Server closing: m:ss", `LocationTracker.serverClosingSeconds`) the
  evacuation's world change is expected (`MinerDriver.expectsWorldChange`): the run waits for SkyBlock (90 s at most),
  3 s more for the location, then warps to the camp and walks in. Any other world
  change or far teleport still stops the run.
- `/xclipsen dev commissionmacro status` shows the live `attributes(step= gravity= jump= …)`, `walk=on|off trips=
  arrived= giveUps= warps= (transmissions=) pickobulusAverage=`, `cold=`, `returns(…)`, `restart=` and the walker's `statusLine()` (with `autostep=` and the `planning(…)`
  attributes); the debug trace (`[AMDBG]`) logs `WALKER …` lines and one `WALK TRIP …` line per trip.

## Miner walk

`autominer/walk/MinerWalk` drives a `CommissionWalker` for a module on the mining engine: the waiting and walking
ticks above, the player's own input (`playerActive`, 2 s), the tool in hand, the walk failsafes, the trip counts and the
throw's wait after an arrival. The driver gives when the walk may run (`allowed`), what to walk to (`settings`) and
what happens without a spot (`onNoSpot`); warps (`walker.warpGear`, the `WARP`/`AOTV` events through `listener`), far
spots and the camp stay the Commission Macro's.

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

## The standing line of a Mithril vein

First step of the Mithril miner that sneaks along its vein (la 2026-12-25): the line is planned and drawn, nothing walks
it yet. All in `autominer/vein/`, pure and unit-tested, except the overlay.

| Piece | API | What it does |
|---|---|---|
| `VeinMap` | `flood(cells, ores, budget)`, `onBlockChanged(pos, kind, cells)`, `indexOf`, `kind`, `isAlive` | The exposed Mithril and Titanium joined to the crosshair block (26 neighbours, at most 24 blocks away), by position. Mined ore stays on the map and only stops being alive; ore that was mined before the flood joins when it grows back beside the vein. Bedrock is never vein: the world's own would join nearly all of them. |
| `VeinCells` | `enter`, `grow(budget)`, `see(budget)`, `waysFrom(cell)` | The cells the player reaches from where they stand by `WalkCells.move`, on the level or over one block up or down, and only by ways that work back too. Per cell the ore in reach (4.4) and in sight (`OreSpots.visibleFrom`, one ray per face) of the sneaking eye as bits, and a cost: the wall nearer than 2.5 or further than 3.5 blocks, little ore, open sides; a step costs 4 blocks. |
| `VeinLinePlanner` | `run(budget)` per tick → `RUNNING`/`FOUND`/`NO_ORE`/`NO_GROUND`/`OUT_OF_REACH`, `line`; `steps = false` for level ground only | Stations by the most new ore per extra way (until 200 blocks or 9 stations), joined by the cheapest ways; stations, loops and ends that bring little leave; more than 3 cells in a row with fewer than 8 blocks in reach cut the line and the piece with more ore stays; corners are rounded where the ground carries the body. |
| `VeinLine` | `length`, `x/z/feetY(s)`, `steps`, `along(block)`, `along(x, z)`, `tangentAt(s)`, `canReach(s, block)` | The line by arc length. |
| `VeinPass` | `direction`, `ahead(s)`, `behind(s)`, `shouldTurn(s)`, `turn()` | Turns at the end, or with fewer than 6 live blocks ahead and at least 12 and three times as many behind. |
| `VeinLineOverlay` | `/xclipsen dev miner line show`, `show level`, `off`, `status` | Plans for the vein under the crosshair at 1000 sight checks per tick and draws the line (pink), its steps (amber), ore in reach (green), out of reach (red) and mined (grey). |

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
| s3-portal | `XCLIPSEN_SIM_PORTAL_AT=60` | Stop at Mineshaft: stopped at the portal line |

The start at the camp warp point itself (`XCLIPSEN_SIM_START_AT=0.5,128,200.5`) once let a slow client fall through
the not yet loaded camp before the server put it back (a teleport failsafe); `AutoTest` now waits up to 400 ticks for
the player to stand at the start position before it starts the miner.

### Phase 4: travel on the run (2026-12-25, speed 350, 14 fixed trips)

The sim did not refill the food bar then: from the tenth trip on foot the player could not sprint, so the on-foot ticks
are too high for both versions.

| Run | Arrived | Ticks, all trips | Still before a click (median, max) | Gap between chained clicks (median) | Failed warps | Falls | Camera max per tick | Turn per block |
|---|---|---|---|---|---|---|---|---|
| warps, old | 14/14 | 2695 | 5, 27 | 10.5 | 8 | 1 | 51° | 21.8° |
| warps, new | 14/14 | 1656 | 0, 4 | 9 | 0 | 0 | 41° | 17.0° |
| on foot, old | 14/14 | 3536 | – | – | – | 2 | 90° | 14.0° |
| on foot, new | 14/14 | 3370 | – | – | – | 0 | 26° | 7.9° |

One run each; the warp runs vary (an earlier run of nearly the same code took 1553 ticks with 1 failed warp). 11 of 98
warps were given up before their click, mostly transmissions that ran past their launch point.

The ledge fall of 2026-12-25 ("fell 4.8 blocks while walking"), 2000 random walks from half over an edge on the old code:
34 falls at speed 0.25, none with the camera already turned or from the middle of the cell. So the keys pushed off the
line while the camera still turned. A one-block landing with a hole behind it was a second defect: overshot at 0.25 and up
with a run-up. The new code falls in none of these (`WalkLedgeTest`).

## Not verified in game

- Travel on the run: Hypixel's latency, refusals and mana, a teleport that resets the camera's rotation, and how the edge
  sneak and a walk back after a fall feel in the Auto Miner.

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
