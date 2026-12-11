# Travel planner

The travel layer (`automation/travel`) moves a bot's player by walking, etherwarping (sneak + click: teleport onto the
targeted block) and instant transmission ("AOTV": 12 blocks forward). `TravelPlanner` plans the trips on one
background thread (`xclipsen-travel-planner`) against one shared, incrementally filled snapshot of the world
(`WorldSnapshot`); a `TravelExecutor` per bot runs the steps on the client thread. The Hideonleaf bot was the first
caller and drives its executor through a host; other bots use `TravelTrip` (see "Using the travel layer from another
bot"). This page describes the search (`RouteSearch`), its cost model (`TravelTiming`), how both are measured offline
and in a headless client, and what came out of it. Until the extraction (December 2026) these classes lived in
`hideonleaf/` with a `Hideonleaf` prefix (`HideonleafPathPlanner`, `HideonleafRouteSearch`, `HideonleafTiming`, …);
the results below name that code by its current names.

## Contract with the host

- `TravelPlanRequest` is built on the client thread (`TravelExecutor.buildRequest`) and read-only afterwards:
  start position and cell, goal (`ETHER_ONTO` a block, `NEAR` a cell, `NEAR_COLUMN`), ranges, Etherwarp and mana
  costs of the AOTV in the hotbar (`AotvItems`), cells to avoid (`blocked`: the Hideonleaf bot's shulkers, another
  bot's mobs), banned edges, mana state (`ActionBarStats`), route seed and variation, camera rotation, movement speed
  (without the sprint modifier: the planner adds sprinting), the host's look speed, its no-go columns and its
  teleport surcharge. Without an AOTV (or with both teleport kinds off) the request only walks.
- `TravelPlan` carries the steps (`WALK` per cell, `ETHER` with target block and click rotation, `AOTV` with
  rotation and predicted landing), `complete`, `ticks` (planned travel time without the variation's noise share),
  `expanded`, `millis`, vantage stats and `note` (`direct`, `goal`, `goal(unproven)`, `best-h`, `nearest`, `none`,
  followed by search counters). `scripts/sim-autotest-report.py` reads the first word as the plan end. A start that
  already is a goal cell plans no step at all; the executor counts an empty plan as "no path", so a host checks
  arrival first (`TravelTrip` uses the planner's own cell test).
- Safety: every landing is standable (feet and head passable, support below), dry, outside the blocked cells (only
  the final etherwarp of an `ETHER_ONTO` goal may land on the goal's cell), not reached over a banned edge
  (`TravelPlanner.edgeKey`: from-cell plus etherwarp target block or transmission landing cell), and every
  etherwarp edge is confirmed with the executor's own `EtherwarpRays.aimAt` before a plan can use it. Transmission
  landings are never beside a void gap and never after a fall of more than 3 blocks. Walks end (before a teleport or
  at the end of a plan) and turn only where the run's coast, about a block on in its direction, stays on its feet: a
  block too high to step onto (collision top above 0.6) or a blocked cell stops it, or dry ground at most one block
  lower catches it; water and harmful blocks (fire, lava, magma, cactus, berry bushes, cobwebs, powder snow,
  campfires, wither roses) never do, and no walk ends in water. A diagonal step needs such ground under both cells it
  cuts past as well.
- Walking (executor side, `WalkModel`, which the benchmark's coast replay shares): forward is held only while
  one more tick of it keeps the run's coast within 0.4 blocks of the leg it is on, within 0.4 blocks of a turn's
  next leg (towards the old direction) and at most 0.45 blocks past the last cell's centre, so the feet stay on the
  columns the planner checked. A press counts as a sprint with the sprint key, while the run sprints and on
  vanilla's double tap (a fresh press within the sprint window of the previous one). Braking into the last cell
  before an etherwarp sneaks once the feet are level with it, so vanilla's edge protection stops the coast; the
  sneak then stays down until the walk ends and carries into the aim, and the presses after it are priced crouched
  (the sneaking speed, 0.3). The last cell counts as reached within 0.4 blocks of its centre, or at rest anywhere in
  its column.
- Variation (`routeVariation`, the Hideonleaf bot's `HideonleafVariation`; `RouteNoise`): every teleport landing (not
  the goal shot) costs up to `routeNoiseShare(v)` more, drawn from the request's `routeSeed` only (no shared
  `Random`); variation 0 is the deterministic optimum per seed, the macro default 0.5 gives slightly varied
  near-optimal routes. The heuristic's hop cost rises by the mean noise (`RouteSearch.noiseCompensation`), so a
  higher variation does not make the search less greedy.
- Budget: `DEFAULT_BUDGET_MS` = 250 ms (the Hideonleaf bot's scouting legs 200 ms with weight 3; short moves of
  another bot 60–100 ms, `TravelTrip.SHORT_BUDGET_MS`). Searches that run out return a partial plan towards the goal;
  the host replans from where it ends.
- Teleport surcharge (`teleportSurchargeTicks`, default 0, at most 200): ticks added to every etherwarp and
  transmission edge and to the heuristic's hop rate, so a host that first swaps away from the item in its hand only
  teleports for a real gain. At 0 every cost is unchanged. A search with both teleport kinds off bounds the rest of
  the way with the walk rate instead.

## Using the travel layer from another bot

A bot without travel states of its own (the farm bot) runs its trips through a `TravelTrip`; a bot whose own states
interleave with travel (the Hideonleaf bot: target choice, decision pause, the final etherwarp into a shulker)
implements `TravelExecutor.Host` itself.

```kotlin
private val travel = TravelTrip(MyBotDebug.sink)   // AutomationDebug.Sink: the bot's own trace prefix
// on start: travel.reset("start"); travel.options = TravelTrip.Options(budgetMs = TravelTrip.SHORT_BUDGET_MS, ...)
// every client tick while the bot runs:
travel.goTo(player, mob.x, mob.y, mob.z, radius = 3.0, allowTeleports = true, label = "mob ${mob.id}")
when (travel.tick(client, player)) {
	TravelTrip.Status.RUNNING -> return
	TravelTrip.Status.ARRIVED -> fight(mob)
	TravelTrip.Status.FAILED -> giveUp(travel.failure)
	TravelTrip.Status.IDLE -> Unit
}
```

- **Goals.** `goTo(player, x, y, z, radius, allowTeleports, label)` (feet within `radius` of the point) and
  `goToColumn(player, x, z, radius, allowTeleports, label)` (horizontally, at any height) start a trip or retarget
  the running one; false for a non-finite goal or a negative radius.
- **Moving goals.** `goTo` is cheap every tick: a goal that moved less than its radius or `retargetDistance` (1.5
  blocks) from the goal the route was planned for keeps the route. A larger move replans with at most one plan
  request in flight, never while a clicked teleport is in the air, and at most every `minReplanTicks` (10) ticks
  unless the route ended, failed or the player fell. A goal already reached keeps `ARRIVED` without a new trip.
- **Status.** `tick(client, player)` every client tick while the bot runs, also between trips (it fills the shared
  world snapshot around the player and samples the Autostep talisman), returns `RUNNING`, `ARRIVED` or `FAILED`
  (`failure`: repeated teleport failures, planning failed three times in a row, more than `maxReplans` failed
  routes, 15 s without progress, or the planner unavailable). It replans by itself after a finished partial route, a
  stalled walk, a failed aim, a landing off the plan, a lost AOTV (then on foot) and a fall after a teleport (once the
  feet stand again).
- **Arrival.** The feet within the radius of the goal point. The plans aim at cells whose whole column lies within the
  radius (`planRadius`: the radius less half a block's diagonal and the point's offset from its cell centre), because a
  walk ends anywhere in its last cell; with no route left, standing on such a cell counts too. When no plan gets closer
  (those cells are out of reach), a feet cell within the full radius by the planner's own cell test counts. Before,
  the cell test counted while the walk was still entering the cell: in the Hub sim two trips stopped 1.7 and 2.0
  blocks out instead of within 1.5 and 2.
- **Progress.** A block gained on the goal is progress. On a complete route, and on a leg of a walking guide, so is
  every walk cell reached and every teleport landed (the executor's `Host.onProgress`), even while the straight
  distance grows: the way into the crypt starts at its entrance, a mountain path winds. On a partial route only gaining
  on the goal counts.
- **Walking guide.** A teleport search straight at a far goal can end in a local minimum (above or beside the crypt)
  and find nothing better than standing still. After such a failed plan, or after 5 s without a block gained on the
  goal, the trip plans a complete walking route to the goal (the guide; 400 ms budget, 150 000 expansions) and
  teleports along it leg by leg. A leg ends at the farthest guide cell within etherwarp range (48 blocks) whose way
  there is about straight (walked at most 1.4 times the straight line plus 4 blocks), so a route straight at it falls
  into no trap; the last leg goes to the goal itself. A leg whose teleport route fails is walked. A player more than
  6 blocks off the guide gets a new one, so does a goal that moved more than 4 blocks from its end; an incomplete
  guide, or none within 2 s, sends the trip straight at the goal again. Trips whose direct teleport routes work never
  plan a guide.
- **Stop.** `cancel(reason)` drops the route, the plan request, the movement keys and the camera target (`IDLE`); a
  failure does the same, an arrival leaves the camera to the bot. `reset(reason)` also forgets edge bans, the shared
  snapshot and the Autostep state (bot start and stop, world change).
- **Teleports.** `allowTeleports` enables etherwarps (when the AOTV has Etherwarp) and transmissions; ranges and mana
  costs come from the AOTV in the hotbar (`AotvItems`), mana from the action bar. Without an AOTV the trip walks.
  `Options.allowEther` / `allowAotv` switch one kind off, `manaReserve` keeps mana back for the bot (dipping into it
  is priced like waiting for it), `teleportSurchargeTicks` prices the swap back to the weapon.
- **Inputs.** The bot owns the inputs while it runs (`AutomationControl.acquire(owner)` and
  `MovementInput.activate()`, both released when it stops) and sets `HumanRotation.speedFactor` to
  `Options.lookSpeed`. The executor presses only what the Hideonleaf bot presses: movement keys through the
  `KeyMapping` overrides, the hotbar key of the AOTV before a teleport (`AutomationInput.selectHotbar`), the use key
  behind `AotvClickGuard`, and the camera through `HumanRotation`. After a teleport the AOTV stays selected: the bot
  selects its weapon again with `AutomationInput.selectHotbar` before it attacks (one slot change per tick, never in
  the tick of a click).
- **Performance.** Every caller shares the one planner thread and the one snapshot, and a trip has at most one
  request in flight. The thread's queue (`PlannerQueue`) holds one waiting route request (a newer one replaces it)
  and one waiting path-time request of the farm bot's target choice (`TravelPlanner.submitPathTimes`, a `PathTimes`
  flood over the farm area): a path-time request is skipped while a route request waits or runs, never displaces one,
  and runs only when no route request waits. `TravelPlanner.queueCounts()` counts both kinds. Short moves take a small budget
  (`TravelTrip.SHORT_BUDGET_MS`, 80 ms) and may raise `heuristicWeight` (3 for rough goals). `render(context)`, called
  from the bot's world render callback, only replays the cached path geometry. Walk-only searches (no AOTV, teleports
  off, guides) may expand 150 000 nodes instead of 30 000 (`TravelPlanRequest.maxExpansions`): they are cheap per node
  and otherwise end partial on long winding routes.
- **Trace.** The sink receives the `PLAN#<id> request …` and `PLAN#<id> complete|partial …` lines (the sim report reads
  them for plan times and teleports; a guide's line ends `guide=walk`), the executor's WALK, AIM, TP and EDGE lines and
  the trip's `TRIP` lines (start, phase changes, retarget, guide request and legs, arrived, failed, cancelled).
  `statusLine()` suits a `/xclipsen dev <bot> status` command; its `guide=` field shows the guide cell and leg.

**Own host.** The executor's phases (`PLANNING`, `WALK`, `TELEPORT_PREPARE`, `TELEPORT_WAIT`, `IDLE`) mirror the
host's travel states. The host supplies its state clock (`phaseTicks`, `clock`), takes the executor's transitions
(`onPhase`; `onEnd` with `ROUTE_DONE`, `PLAN_FAILED`, `PLANNER_UNAVAILABLE`, `NO_AOTV`, `REPLAN`, `TELEPORT_FAILED`,
`FALLING`, `FINAL_LANDED`), reports its own state changes back (`syncPhase`) and may veto or extend steps:
`beforeStep`, `dropsTeleport`, `isFinalHop`, `holdsFirstStep`, a shortcut (`tryShortcut`, `shortcutPreTurnAim`),
click safety (`clickSafe`, `clickGuard`), telemetry (`onTeleportClick`, `onPlanReceived`, `onProgress`) and the
fall and mana-wait policies. `HideonleafBot.travelHost` is the full example, `TravelTrip` the minimal one. A host may
also plan ahead: `buildRequest` + `TravelPlanner.submit`, then `adoptRequest` and `onPlan` once it wants the route
(the Hideonleaf pre-plan, `PREPLAN#<id> ready` in its trace).

## Walk profiles

`TravelExecutor.Options.walkProfile` and `TravelPlanRequest.walkProfile` (`TravelTrip.Options.walkProfile` forwards
it) pick how a route's walk runs are planned and walked (decision 24 in `docs/spot-farming.md`).

- **`CAREFUL`** (the default): the walk follows the cells one by one and lets go of forward wherever its coast could
  leave the cells the planner checked (`WalkModel.forward`). The Hideonleaf bot and the planner benchmark use it, and
  it plans and walks byte for byte as before the follow profile: `CarefulProfileGoldenTest` holds fingerprints of 14
  plans on a synthetic course (terraces, drops, cliffs, holes, walls, water, lava; with and without teleports and the
  Autostep Talisman) and of `WalkModel.forward`'s decisions over a grid of walk states.
- **`FOLLOW`** (Spot Farming): the run is walked along long straight legs instead of cells.
  - *Planner thread* (`FollowWalks.build`, shipped in `TravelPlan.followWalks`). Each walk run is string-pulled into
    the longest legs (up to 24 blocks) whose body corridor, 0.35 to each side and sampled every 0.2 blocks, stays on
    standable dry columns: level, or one block down where the whole body has left the upper column. Rises, longer
    drops and water are legs of their own. A corner is cut (up to 3 blocks before and after it) only where every chord
    of the cut passes the same corridor test. The columns beside the corridor and within the coast distance of each
    corner and of the end (`FollowWalks.coastReach`: the coast of a sprinting run plus one more press and half a
    block, about 3 blocks at Speed 400) are classified: walls and ground at most a block lower *hold*, falls of at
    most 3 blocks and water are *harmless*, longer falls, lava, void and unknown cells are *harmful*. Harmful columns
    stay out of the walk's coast set, and one in the overshoot past a corner marks that corner's brake.
  - *Search.* For a moving run each 45° turn costs 0.25 ticks (straighter routes; in `FollowWalkTest` the follow
    routes turn 36 times where the careful ones turn 92 over 24 open-ground routes). With the Autostep Talisman a
    diagonal step-up is an edge when both corners are open with head room or are steps themselves. No step-up is
    planned while the sneak may still hold the step height down (`TravelPlanRequest.sinceSneakTicks`, from
    `Autostep.unsneakedTicks`; the planned arrival must lie `Autostep.SETTLE_TICKS` after the last sneak).
  - *Executor.* Pure pursuit: the camera aims at a point `1.0 + 1.6 × speed` blocks (0.5..3.5) ahead along the
    legs, never further past a corner than its cut and only as far as the straight way there stays in the corridor;
    `HumanRotation.follow` keeps one continuous pursuit (a new goal only for course changes above 0.5°, no per-cell
    re-aims). The keys come from `SteerKeys`: forward alone within 20° of the course, forward and a strafe up to 80°,
    the strafe alone up to 120°. A key is dropped only when the predicted coast after one more press
    (`WalkModel.coastStays`) would leave the walk's coast set; then forward alone, the strafe alone or nothing is
    tried. Sprint, jumps, swimming out and Autostep step-ups follow the next walk cell as on the cell path.
  - *Descent guard* (`WalkModel.descentSafe`). At Speed 400 a run down a staircase flies over several steps and
    lands as one long fall (two falls of 4 blocks in the first Hub sim). Each tick the walk predicts the run's
    flights over the walk cells' feet heights ahead (one more press, then released; ground drag 0.546, air drag
    0.91, gravity; a tick keeps the drag of where it started) and holds the keys only while every landing stays
    within 2.5 blocks, or within the largest drop the plan itself makes between take-off and landing (at most 3,
    still without damage). When even a released run would fall further it sneaks at the edge (edge protection).
    A run below 0.1 blocks per tick on the ground always gets its press: no slower start exists, and holding still
    stalled the walk at the top of planned 2- and 3-block drops.
  - *Ends.* A run that ends in a teleport, or ends the route with `Options.endBrake` (the default), hands its last
    stretch to the careful rules: rest on the cell, `HOLD_END`, the end sneak before an etherwarp. It slows first
    (`FollowSteer.end`): once the run's coast with one more press would reach that stretch, forward is let go while
    the pursuit keeps steering, and the careful rules take over only at 0.3 blocks per tick or less, or on the last
    cell (`WALK slowing for the careful end`, `WALK slowed to …`). Handing over at 0.5 blocks per tick overshot the
    careful rules sideways off the path (the Galatea fall of part 1). `TravelTrip.Options.followsMob` turns `endBrake` off: an arrived trip leaves the keys held
    for the bot's fight, which settles without letting go at full speed.
  - *Moving goals.* With `FOLLOW` a retarget does not stop the route: the trip keeps walking the old legs while the
    new plan computes (`TravelExecutor.requestSplice`) and splices it in at the current cell (`onSplice`); a
    `followsMob` trip also replans ahead once fewer than 3 blocks of the route are left. A new trip resets the request
    throttle, so its first plan is requested at once.
  - *Diagnostics.* `WALK leg <n>/<m>`, `WALK careful end`, `WALK brake … (a harmful drop ahead)`; the executor's
    `WALK off path in column` and `WALK unplanned drop of … blocks` lines (both profiles) read the walk's coast set or
    checked cells. The sim reports moving / released / brake ticks per leg and run (`AutoTestWalk`).

## Search

A* over standing cells in two modes:

- **Rest** nodes: the start and every teleport landing. The camera points where the teleport was clicked, and most
  of the turn to the next hop happens during the teleport: 2 ticks after the click the bot turns to the next hop's
  own varied aim, computed from the expected landing with the seed that hop keeps, and the landing keeps that
  rotation when it passes the click's own check from where the feet are (else it aims afresh, one more settle).
- **Moving** nodes: cells reached by walking. The next teleport waits for the feet to come to rest (8 ticks); the camera
  turns meanwhile. A moving node is not created where the resting node of the same cell is already cheaper by a walk
  start-up and that resting node's landing is verified (dominance). At Speed 350 the run coasts on about a block after
  forward is released (further when it drops), so a cell whose next cell in the walk's direction is an edge (two or more
  blocks down, or unknown) is only walked through: no teleport starts there, and no walk turns or ends there. In the sim
  a walk that stopped at a shaft's rim coasted in. A diagonal step also needs ground (at most a block lower) under both
  cells it cuts past, not only room for the body: the run drifts into a corner it cuts, more right after a turn or a
  drop. In the sim a walk fell four blocks into such a corner.

Each node is expanded in stages and re-queued with a larger key for the next stage, so the expensive edges of most
nodes never run:

| Stage | Edges | Re-queue delay (start node) |
|---|---|---|
| 0 | walks to the 8 neighbours (drops up to 3, jumps up 1), the goal shot, aimed etherwarp rays at the goal's vantage cells and along the goal direction (rest nodes) | - |
| 1 | etherwarp fan (fine fan at the start, coarse elsewhere); aimed rays of moving nodes. Skipped when a cell within one block already cast its fan from a start at most 2 ticks dearer | +5 ticks (+1) |
| 2 | instant-transmission fan (129 rays). Skipped where the node's etherwarp rays offered ≥ 24 landings (unless mana runs short) or a neighbour cast it (same rule) | +12 ticks (+3) |

A fan's start is the node's cost plus, for a moving node, the coast to rest, so the fan of a still moving node never
suppresses the fan of the resting node beside it.

Etherwarp edges come from cheap rays; the bot's real aim (`aimAt`, face points) is checked only when a node is about
to be expanded or ends the search. A failing edge is banned for the rest of the search and its node is open again for
any later offer (1.1 % of the checks fail in the benchmark; see the known gaps).

**Vantages.** For an etherwarp goal the search first marches rays backwards from the goal's top face and keeps up to
16 standable, dry cells whose sneaking eye has a verified aim at the goal. Every rest node casts a ray at each
vantage's ground block.

**Heuristic.** `finalShot + hopRate · max(0, d − 1.5) + 0.02 · goalDistance` (plus the coast to rest for moving
nodes), where `d` is the distance to the nearest vantage (without vantages: to etherwarp range of the goal) and
`hopRate` = weight × noise compensation × hop cost ÷ the hop's longest reach. The weight (2 by default, 3 for
scouting) only scales the hop term, so walking is never over-penalised near the goal. Not admissible in general.

**End.** The search stops when the goal node is popped (its etherwarp verified); a goal node whose aim check fails
is dropped, and the next goal cell where the feet rest ends the search. Otherwise (budget, the request's
`maxExpansions` stage expansions, 30 000 by default, or 400 000 nodes) it returns the path to a generated goal node,
to the node with the least heuristic, or to the node nearest the goal (at least 3 blocks closer than the start), after
verifying its etherwarps. When such a path holds an etherwarp the aim check rejects, the best or nearest expanded node
is used instead: the paths of expanded nodes are verified already.

**Memory.** All per-node state lives in primitive arrays and fastutil maps owned by a `SearchArena`, one
per planning thread, reused by every search (cut back to 16 384 nodes / entries after a huge search, about 6 MB at
most). The snapshot view caches sections in a direct-mapped table; rays, aims and transmission predictions write into
scratch arrays. A typical plan allocates under 30 KiB.

## Cost model

Every edge is priced in client ticks of wall-clock time, the way the bot executes it (`TravelTiming`). The
benchmark's replay (`bench/BenchTiming`, "Timing model") uses the same measured numbers but simulates the bot
independently of any planner.

| Item | Ticks | Source |
|---|---|---|
| Teleport latency, click to position packet | 4.8 | Hypixel, n = 41 (2026-12-05) |
| Grounded after the packet | 1.0 | next player tick |
| Etherwarp / transmission click after the camera settled | 0.89 / 1.89 | bot settle ticks + human extra tick |
| Sneak before an etherwarp that does not follow one | 1.0 | next movement packet |
| Camera turn of x degrees | 0 (none), 2.97 (any), 5.0 (45°), 8.0 (90°), 11.5 (180°) | `HumanRotation` at 60 fps, 24 seeds; ÷ look speed |
| At least this much aim delay per hop after a teleport | 2.97 | shortest precise turn; kept as an allowance (see below) |
| Walk | distance ÷ (1.3 · 0.98 / 0.454 · speed): ~1 block/tick at Speed 350; ×3 in water | sprint physics; speed is the attribute without the sprint modifier |
| Walk start-up / coast to rest | 2 / 8 | ground physics at speed 0.35 |
| Jump up / drop down per block | 2 / 0.5 | |
| Fall after a transmission | gravity ticks (1 block: 5, 3 blocks: 9) | `fallTicks` |
| Mana | 0.04 per point, plus waits and reserve dips | see below |

Edge costs:

- **Etherwarp** from a rest node: `max(correction, turn(angle) − 3.8)` (the pre-turn hides 3.8 ticks of the turn) +
  click + latency + ground + mana + route noise. The bot no longer re-settles after a pre-turned teleport (it keeps
  the pre-turned aim, 77–79 % of hops in the benchmark, and an etherwarp that has no robust aim from the real landing
  re-aims to the same rotation, another 19–23 %), but pricing that floor at 0 shortened no benchmark trip
  (38.0 ticks either way) and made the search's size depend more on the variation's route noise (+8 % expansions at
  variation 1 against 0, beyond what `noiseCompensation` offsets); the 2.97 stays as an allowance for the turn a
  typical hop has left. From a moving node the aim waits for rest:
  `max(8, turn(yaw angle))`. From the start: the full turn from the request's camera rotation (45° when unknown).
- **Goal shot**: like an etherwarp, but a robust aim (the bot's direct check accepts it from four offsets) gets no
  floor, and it carries no route noise.
- **Transmission**: aim as above + click + latency + fall + ground + mana + route noise.
- **Walk**: per cell from the node's position; from a rest node add the start-up and half of any camera turn beyond 50°
  before forward is held.
- **Mana**: with known mana, every node carries its mana balance on arrival: the parent's balance minus the hop's
  spend, plus the regeneration over the edge's real ticks, capped at the maximum. A hop that needs more than the
  balance pays the wait; one that dips into the reserve kept for the escape pays the ticks to regenerate the dip.
  Without known mana only the flat price applies.

Known gaps: the cost of correcting into the planned cell after an off-centre landing, aim failures and the
transmission landing spread are not priced (the replay shows them as "other"), nor is the rare second settle of a
pre-turned hop whose aim from the real landing differs from the pre-turned one (0.3–2.2 % of them). An etherwarp the
aim check rejects also discards the dearer offers that reached its node before it (the node can still be reached
from nodes expanded later); checking every offer at once would cost far more than the 1.1 % failures lose.

## Target choice

The bot picks the next Hideonleaf by its expected time to the next fight (`HideonleafTargetScore`): travel, the wait
for the mana the travel and the escape need, and 60 ticks per earlier failure at the spot. Travel comes from one of
three sources, all in wall-clock ticks on the scale of the bot's trip, so a planned candidate and an estimated rival
compare fairly:

| Source | Travel ticks | Numbers from |
|---|---|---|
| Complete plan (pre-plan or approach plan, started within 1.5 blocks, at most 15 s old) | (plan ticks − mana surcharge − 0.04 × mana spent) × 0.95 | the plan's own cost without its mana prices; 0.95 calibrated |
| Direct etherwarp (in range and the bot's aim check finds an aim) | max(turn ÷ Look Speed, sneak 1) + click 0.89 + latency 4.8 + ground 1 | `TravelTiming`, with the real turn from the camera to the aim |
| Estimate (anything else) | plan latency 5 + the first hop like a direct shot (turn towards the block) + (hops − 1) × (shot 6.69 + 4.4), hops = ⌈distance ÷ (0.37 × range)⌉ | latency: the 250 ms budget; 0.37 and 4.4 calibrated |

Transmission-only routes (no etherwarp) use the transmission's click (1.89), no sneak and 0.6 × its range per hop;
the benchmark has none, so these are not calibrated.

Calibration on the benchmark (`-PbenchLabel=fix6final400`: 400 trips × 2 passes, `new` and `new-v05`): every
trip that ends with an etherwarp onto a shulker's block is also scored from its start the way the bot would score
it, against its replayed travel (trip ticks without mana waits; the estimate against the travel plus the trip's own
first-plan latency, which a pre-planned trip hides). Mean error (score − travel) per configuration:

| Source | Trips | Before (direct 15; 8 + ⌈d ÷ (0.6 × range)⌉ × 18; plan ticks − surcharge) | After |
|---|---|---|---|
| Plan, one complete plan | 683 | +10.6 ticks, ratio 1.30 | −0.1 ticks, ratio 0.99 (p10 0.95, p90 1.06) |
| Direct | 14 | +0.1 ticks | 0.0 ticks |
| Estimate, no direct aim | 698 | +2.4 ticks, ratio median 1.10 | −0.3 ticks, ratio median 1.05 (p10 0.61, p90 1.56) |

- **Plans** cost about 30 % more than the bot's trip. Most of it is the flat mana price (0.04 ticks per mana point,
  8.3 ticks per trip here), which steers the search but is no travel time; the rest of the cost runs 4.5 % above
  the trip (the route noise and the per-hop settle allowance of the cost model). Both mana prices are left out and
  0.95 of the rest is taken. Before, an estimated rival therefore looked 5.0 ticks cheaper than a planned incumbent
  with the same trip (13 % of a trip; 669 trips with both). Now it looks 1.2 ticks dearer than that trip plus the
  plan it still needs: it assumes 5 ticks of plan latency, the benchmark's plans take 2.3.
- **Estimates**: 0.37 × range leaves the estimated hop count unbiased (−0.02 and +0.01 hops at variation 0 and 0.5; 18
  blocks per etherwarp in the median at range 61). Each further hop costs its shot plus the median remainder of the
  multi-hop trips, 4.3–4.4 ticks beyond the first hop as estimated (mean 6.3–6.5: walks and replans make a long tail).
  With the plan latency at the budget (5 ticks; the benchmark's own first plans take 2.3 on average, 1.6 in the median)
  the estimate is unbiased on average. Its spread stays wide (p10 −20, p90 +18 ticks against a 37-tick trip): the
  straight distance says little about how a route winds.
- **Direct shots** match by construction: the replay times them with the same `TravelTiming` and turn table.
- **Switching** (`pick`): the best candidate replaces the incumbent (the pre-planned target, or the current one during
  the approach) only when it is better by one estimated hop (11.1 ticks, the step an estimate takes when the straight
  distance crosses a reach boundary) or by 25 % of the incumbent's score, whichever is more; it was 40 ticks. Trips
  from a common start (64 starts) give the choice at a kill: the best-scored candidate is pre-planned and one rival
  appears. Loss against the better of the two, per choice: never switching 2.3 ticks, 40 ticks 2.3 (3 switches in
  650), one hop 2.0, the 25 % alone 1.9. The old scores with 40 ticks lost 2.4. The floor of one hop costs 0.1 ticks
  per choice here and keeps a reach boundary from switching by itself during an approach (re-evaluated every 5 s),
  which the benchmark does not model.

## Offline benchmark

`./gradlew plannerBenchmark` (tag `benchmark`, never part of `test`) replays a travel corpus on a dumped Galatea
terrain with each planner configuration and writes `summary.txt`, `trips.csv` and `plans.csv` to
`build/planner-benchmark/<label>/`. On the shared VPS run Gradle under the machine-wide lock
(`flock $XCLIPSEN_GRADLE_LOCK ./gradlew ...`).

```bash
./gradlew plannerBenchmark --tests '*replay the travel corpus*' -PbenchConfigs=legacy,new,legacy-v05,new-v05 \
    -PbenchCases=120 -PbenchPasses=3 -PbenchLabel=final
./gradlew plannerBenchmark --tests '*trace one case*' -PbenchDebugCase=17 -PbenchConfigs=legacy,new   # hop-by-hop
./gradlew plannerBenchmark ... -PbenchJfr=build/jfr/bench.jfr     # JFR profile of the benchmark JVM (thread "main")
```

- **Terrain**: `data/galatea-terrain.hltd` (gitignored; `-PbenchTerrain=<file>`), written by the testmod's
  `TerrainDump` during a sim run with `XCLIPSEN_SIM_DUMP_TERRAIN=data/galatea-terrain.hltd`. Without it the
  benchmark is skipped.
- **Corpus** (`BenchCorpus`, fixed seed): 120 trips by default, hops from a fight position 4.5–6 blocks from one
  spawn to the etherwarp onto another spawn 10–80 blocks away, trips from the warp landing, and scouting legs; mana
  levels 1362/900/450/180.
- **Replay** (`BenchExecutor`): executes each plan like the bot (direct check at rest, fresh aims with per-hop seeds,
  pre-turn to the next hop's own aim and keeping it when it passes the click's check, for an etherwarp only when it
  hits robustly, settle, sneak, latency, falls,
  walks, mana waits, replans with their planning latency) and checks every landing for safety independently of the
  planner. Trips are interleaved per configuration so machine load hits all alike; seeds differ per pass.
- **Coast replay** (`BenchWalkReplay`): every walk run is also replayed tick by tick from the trip's real feet and
  camera (ground physics, vanilla's sprint with its double tap, the crouch of a sneak one tick later, the camera on
  `HumanRotation` at 60 fps) under four rule sets: the bot's walk rules before the walk fixes, after the first fix
  (38c41ea), the walk model as first written (9e995a7) and now (`WalkModel`). The summary's `coast replay`
  lines count the columns the feet entered that the planner never checked, ticks without ground under the body, the
  drift off a turn's next leg, the end coast, the ticks to the last cell and to rest next to the walk's timed ticks,
  stalls, sprints the rules did not foresee and the releases of the end sneak before an etherwarp. The replay draws
  its own camera seeds and leaves the trip's timing alone.
- **Target score**: for every trip onto a shulker's block the executor also scores the trip the way the bot's target
  choice would from its start (direct, estimate, and the first plan's travel); the summary sets them against the
  replayed travel (`target score against the replayed travel`), `trips.csv` has them per trip (with the start cell,
  so trips from one start can be compared as rival targets).
- **Configurations** (`PlannerBenchmark.configs`): `legacy` (the planner before this rewrite, kept in
  `bench/LegacyPathPlanner.kt`, 400 ms, weight 2), `new`, both at variation 0.5 (`-v05`), `new-v1`, unbounded
  searches with weight 1 (`legacy-w1`, `new-w1`), other weights (`new-w15`, `new-w3`) and budgets (`new-b150`,
  `new-b400`).

## Headless in-game test

`scripts/sim-autotest.sh [seconds]` runs the bot unattended in the testmod's fake Hypixel (`runTestmodAuto`: Galatea
terrain, spawning Hideonleafs, input latency of a Hypixel round trip) on Xvfb with software rendering, then prints the
run statistics (`scripts/sim-autotest-report.py`). It takes the machine-wide Gradle lock itself (set
`XCLIPSEN_GRADLE_LOCK`; never wrap it in `flock`), needs 3.5 GB of free RAM and kills only its own Xvfb and client.

```bash
export XCLIPSEN_GRADLE_LOCK=/path/to/shared/gradle.lock
XCLIPSEN_SIM_LABEL=new-a XCLIPSEN_SIM_JFR=1 scripts/sim-autotest.sh 300       # macro default variation
XCLIPSEN_SIM_LABEL=new-v0 XCLIPSEN_SIM_VARIATION=0 scripts/sim-autotest.sh 300
scripts/sim-autotest-report.py build/sim-autotest/new-a/client.log build/sim-autotest/new-b/client.log
```

Output goes to `build/sim-autotest/<label>/` (`client.log`, `gradle.log`, `report.txt`, `client.jfr`). The first run
builds the test world from Galatea region files and saves it as a template for later runs.

**Terrain.** The testmod imports Galatea from one Bobby world cache. On a machine without that cache, merge the
Bobby folders of several Galatea lobbies (copied from a client) into `data/galatea-region`, which the script then uses:

```bash
scripts/merge-bobby-regions.py data/galatea-region ~/bobby/lobby-a ~/bobby/lobby-b   # first source wins per chunk
scripts/merge-bobby-regions.py --box -1041,-376,-159,244 OUT SRC...                   # other block box
XCLIPSEN_SIM_FRESH_WORLD=1 XCLIPSEN_SIM_DUMP_TERRAIN=data/galatea-terrain.hltd scripts/sim-autotest.sh 60
```

## Results

Measured on 2026-12-07 on the shared VPS (8 cores; other services running). `legacy` is the planner before this
rewrite (`bench/LegacyPathPlanner.kt`: its algorithm with the allocation-free ray and aim helpers, 400 ms budget);
`new` is `RouteSearch` with its 250 ms budget.

### Offline benchmark

120 trips × 3 passes per configuration, same trips, seeds and terrain for all (`-PbenchLabel=final6`: the final
code with the follow-up fixes, terrain dump version 2):

| | legacy | new | legacy, variation 0.5 | new, variation 0.5 |
|---|---|---|---|---|
| Trip ticks mean / p50 / p95 | 41.5 / 39.6 / 69.4 | **38.0** / 37.8 / 62.3 | 41.6 / 40.0 / 69.6 | **37.8** / 37.4 / 62.3 |
| Against legacy on the same trips: mean ratio, faster / slower | - | 0.934, 222 / 44 | 1.005, 15 / 29 | 0.932, 227 / 41 |
| Ticks per trip: aim / click / flight / walk | 15.8 / 2.9 / 17.4 / 4.6 | 14.2 / 2.6 / 16.0 / 4.7 | 15.9 / 2.9 / 17.2 / 4.9 | 14.1 / 2.5 / 16.0 / 4.7 |
| Teleports per trip (transmissions) / walks (blocks) | 2.78 (0.45) / 0.54 (1.7) | 2.73 (0.14) / 0.44 (2.7) | 2.77 (0.42) / 0.57 (1.7) | 2.71 (0.13) / 0.45 (2.7) |
| Trips reaching the goal / unsafe landings | 100 % / 0 | 100 % / 0 | 100 % / 0 | 100 % / 0 |
| Complete plans (partial / plans) | 96.2 % (14 / 373) | 95.9 % (15 / 369) | 96.0 % (15 / 374) | 95.9 % (15 / 369) |
| Planner wall ms p50 / p95 / max | 26.7 / 390.2 / 400.7 | **6.8** / 250.1 / 250.3 | 28.0 / 387.4 / 400.6 | **7.4** / 250.1 / 250.6 |
| Allocation per plan KiB p50 / p95 / max | 1020 / 5611 / 6476 | **26** / 946 / 1458 | 1030 / 5652 / 6602 | **26** / 922 / 1819 |
| Nodes expanded p50 / p95 | 190 / 2786 | 195 / 4490 | 194 / 2850 | 209 / 4309 |
| Cell reads p50 / p95 (thousands) | 1594 / 23971 | 457 / 16634 | 1704 / 24573 | 508 / 15832 |

- Routes are 8–9 % faster (3.5 ticks per trip at variation 0, 3.8 at 0.5; 4.0 and 4.3 in the `corner` run before
  the follow-ups, where the replay still re-settled every pre-turned hop: keeping the pre-turned aim saves the old
  planner's routes 0.8 ticks, the new one's 0.4): less turning (turns are priced with the pre-turn during the
  flight), fewer transmissions (0.45 → 0.14 per trip) and shorter flights; a few more blocks are
  walked where a walk saves a hop. The weighted search loses nothing against an almost exhaustive one: weight 1 with
  a 5 s budget (`new-w1`) gave 38.7 ticks against 38.3 for the default in the same run. The walk rules for coasting
  and corners (see Search) left the trip times unchanged (38.7 before them, 38.6 after).
- The planner at af8ea95 allocated 6.2 MB per plan (p50; p95 63 MB, `-PbenchLabel=baseline-af8ea95`); the
  allocation-free helpers brought that search to 1.0 MB, the arena the new one to 28 KiB. The p95 is the arena
  growing during a large search (it keeps what it grew, up to its retain limit).
- 7 % of the new planner's searches run to its budget (the p95 wall time is the budget), 4 % of the old one's
  (400 ms); about 4 % end with a partial plan in both. The new search expands 2.6 times as many nodes per
  millisecond. 250 ms keeps the completeness of 400 ms: 150 / 250 / 400 ms gave 38.2 / 38.2 / 38.4 ticks per trip
  with 94.7 / 95.9 / 95.9 % complete plans (`budget`, before the walk rules).
- Variation (coordinator's audit): the route noise raises the cost of every teleport edge on average, which makes the
  old heuristic relatively less greedy. In the new search the hop term of the heuristic grows by the mean noise
  (`noiseCompensation`). Paired per trip (first plan of each trip, same seeds), variation 0.5 expanded 5.4 % more
  nodes than variation 0 without the compensation (geometric mean; `noise-before`) and 2 % fewer with it (`corner`),
  with 15 partial first plans each. The old planner shows the effect at 4.6 % more nodes and 18 against 19 partial
  first plans. The pooled medians in the table move by ±10 % between runs either way.
- The first baseline (`baseline-af8ea95`) measured 45.7 ticks per trip for the old planner. The replay then learned
  two things the bot really does (it aims while the feet still coast after a walk; the plan's goal shot goes ahead
  right after a walk), which brings the same planner to 42.5–42.6. All comparisons above use the final replay.

### Headless in-game runs

300 s per run (`scripts/sim-autotest.sh 300` with JFR; Speed 400, Look Speed 100 %, 10–14 fps). All runs in the first
table use the bot code before the follow-up fixes of the next section (`fin3-*` also has the macro branch's last review
fixes, which touch alerts, disconnects, the trip to Galatea and settings, not travel). For the old planner's runs
(`oldfin-*`), `bench/LegacyPathPlanner.kt` (400 ms budget) was swapped into `TravelPlanner` for the run only.
`fin2-*` ran the new planner before the corner rule, `fin3-*` the code the follow-ups start from. Every run starts at
the same spot with the same first target; which Hideonleafs spawn after that differs from run to run.

| Run | Planner, variation | Kills/h | Travel s per kill | Teleports per kill | Aim ticks per teleport | Plans (partial) | Plan ms p50 / p95 / max | Aim failures | Falls | Planner thread: CPU samples / MB allocated |
|---|---|---|---|---|---|---|---|---|---|---|
| oldfin-v05-a | old, 0.5 | 218.8 | 3.5 | 4.3 | 13.2 | 31 (0) | 15 / 72 / 107 | 0 | 1 | 70 / 29 |
| oldfin-v0-a | old, 0 | 195.6 | 4.0 | 5.0 | 12.9 | 37 (1) | 7 / 180 / 400 | 6 | 0 | 134 / 38 |
| fin2-v05-a | new, 0.5 | 218.3 | 4.1 | 4.6 | 12.2 | 36 (4) | 8 / 250 / 250 | 2 | 1 | 150 / 9 |
| fin2-v05-b | new, 0.5 | 193.3 | 3.8 | 5.8 | 12.5 | 35 (1) | 4 / 62 / 250 | 0 | 1 | 50 / 8 |
| fin2-v0-a | new, 0 | 218.3 | 3.3 | 4.6 | 11.0 | 35 (3) | 5 / 250 / 250 | 2 | 0 | 106 / 12 |
| fin3-v05-a | new, 0.5 | 207.2 | 4.0 | 4.9 | 12.8 | 37 (1) | 7 / 223 / 250 | 1 | 0 | 99 / 11 |
| fin3-v0-a | new, 0 | 207.0 | 3.6 | 4.9 | 12.7 | 35 (2) | 5 / 137 / 251 | 2 | 0 | 79 / 6 |
| **Old, pooled** | 2 runs, 36 kills | 207.2 | 3.96 | 4.64 | 13.0 | 68 (1) | | 6 | 1 | 102 / 34 per run |
| **New, pooled** | 5 runs, 91 kills | 208.8 | 3.85 | 4.95 | 12.2 | 178 (11) | | 7 | 2 | 97 / 9 per run |

Aim failures: times the bot found no aim for a planned etherwarp from where it stood (it tries for 3 ticks, bans the
edge and replans). Falls: fall-guard starts, without re-entries.

- **Kill rate and travel time are equal within the sim's noise.** One kill more or less moves a run's rate by 11.5
  per hour. At 10–14 fps a teleport's aim phase takes 11–13 ticks (5–6 in the benchmark's model) and dominates the
  trip; it is 0.8 ticks (6 %) shorter per teleport with the new planner, in line with its smaller turns. The new
  runs met the hardest target below four times; the old runs never did.
- **Planner cost on the client.** Per run the planner thread allocated 9 MB against 34 MB (JFR's sampled allocation;
  155 MB for the planner at af8ea95) at about the same CPU (97 against 102 samples at 10 ms, about a second in five
  minutes). Median plan times are 4–8 ms against 7–15 ms. The client thread shows no planner frames apart from the
  plan callback (0–2 samples per run).
- **Partial plans.** All 11 of the new planner's partial plans were etherwarp goals with 0–1 vantage cells, 7 of them
  the same spot (`ETHER_ONTO[-596,111,-39]`, seen from one cell only) that never came up in the old runs. The bot
  reached it each time after 2–4 plans (6–8 s of travel). In the benchmark, with the same trips for both, the new
  planner ends fewer plans partial (15 against 20).
- **Aim failures** mostly follow landings on a half-height block such as a bottom slab: the feet settle half a block
  below the planned cell, and an aim planned from the higher eye can miss (4 of the new planner's 7 events, 5 of the
  old planner's 6). Three followed the bot's false landing detection and one a walk that ended off the cell's
  centre. Both the slab landings and the false landings are fixed since (next section).
- **Falls.** The old planner's fall (`oldfin-v05-a`) was a one-cell walk that stopped at an edge; the feet coasted
  off while the bot aimed. The coast rule forbids that walk. Before the rule, `fin-v05-a`'s walk stopped at a
  shaft's rim and coasted in, and the fall guard looped for about 100 s (9 re-entries; 139.5 kills/h); `fin-v0-a`
  fell twice after walks overshot. With the coast rule, `fin2-v05-b` cut a diagonal corner and fell four blocks into
  it, which the corner rule now forbids, and `fin2-v05-a` drifted a block sideways over a gap beside the path while
  jumping up a step before a turn (at Speed 400 the walk headed for the next cell once it was within about 0.9
  blocks of the current one, so it cut the inside of turns; fixed since). The fall guard caught both within 11
  ticks. The `fin3-*` runs and all runs after the follow-up fixes had no falls.

Earlier runs on older code, for reference:

| Run | Code | Kills/h | Travel s per kill | Plans (partial, failed) | Plan ms p50 / p95 / max | Falls (guard loops) | Planner thread: CPU samples / MB allocated |
|---|---|---|---|---|---|---|---|
| base-a1 | af8ea95 (old planner and bot) | 218.6 | 3.7 | 36 (1, 0) | 10 / 73 / 400 | 0 | 103 / 155 |
| old-v05 | old planner, bot at 8796ce5 | 218.4 | 3.9 | 33 (1, 0) | 17 / 195 / 400 | 1 | 134 / 41 |
| old-v0 | the same, variation 0 | 195.6 | 4.1 | 40 (2, 0) | 8 / 162 / 400 | 1 | 164 / 41 |
| new-v05-a | new planner, bot at 8796ce5 | 218.5 | 3.7 | 38 (4, 2) | 4 / 160 / 250 | 0 | 82 / 6 |
| fin-v05-a | new planner before the walk rules | 139.5 | 3.9 | 22 (0, 0) | 10 / 32 / 74 | 3 (9) | 31 / 4 |
| fin-v05-b | the same | 229.8 | 3.5 | 32 (0, 0) | 7 / 118 / 250 | 0 | 69 / 7 |
| fin-v0-a | the same, variation 0 | 218.6 | 3.6 | 35 (1, 0) | 5 / 113 / 250 | 2 | 77 / 7 |

The two failed plans of `new-v05-a` started on a shulker inside a pit (see the open risks).

### Follow-ups after the in-game runs

The bot-side problems the runs above showed, and the findings of the PR review (R1–R8), are fixed in their own commits,
each checked before and after in the sim and, where it applies, in the benchmark. Sim runs as above (300 s, default
variation unless `-v0`): `fin3-*` are the runs above without the fixes, `walk-before` and `walk-after` have fixes 1 and
2 and straddle the first walk fix (38c41ea), `fin4-*` have fixes 1–4 and the review fixes, `fix5-*` adds fix 5, `fix6-*`
has all follow-ups, and `fix7-v05-a` is the final code with the final review's fixes (next section).

| Run | Variation | Kills/h | Travel s per kill | Teleports per kill | Prepare ticks per teleport | Pre-turned aims kept | Aim failures (slab) | False landings | Unchecked walk columns / cells | Falls |
|---|---|---|---|---|---|---|---|---|---|---|
| fin3-v05-a | default | 207.2 | 4.0 | 4.9 | 12.8 | - | 1 (1) | 4 | - | 0 |
| fin3-v0-a | 0 | 207.0 | 3.6 | 4.9 | 12.7 | - | 2 (1) | 4 | - | 0 |
| walk-before | default | 207.0 | 3.4 | 4.6 | 11.8 | - | 0 (0) | 0 | 5 / 45 | 0 |
| walk-after | default | 207.2 | 4.3 | 4.9 | 12.2 | - | 0 (0) | 0 | 18 / 48 | 0 |
| fin4-v05-a | default | 184.0 | 4.2 | 6.1 | 12.9 | - | 1 (0) | 0 | 0 / 17 | 0 |
| fin4-v0-a | 0 | 241.8 | 3.3 | 3.6 | 11.9 | - | 1 (1) | 0 | 3 / 23 | 0 |
| fix5-v05-a | default | 218.5 | 3.4 | 4.8 | 10.9 | 59 / 59 | 2 (0) | 0 | 0 / 24 | 0 |
| fix6-v05-a | default | 218.3 | 3.1 | 4.5 | 11.5 | 50 / 50 | 0 (0) | 0 | 2 / 33 | 0 |
| fix6-v0-a | 0 | 218.7 | 3.9 | 5.1 | 11.3 | 62 / 62 | 1 (0) | 0 | 5 / 35 | 0 |
| fix7-v05-a | default | 218.7 | 3.7 | 5.0 | 12.0 | 51 / 61 | 0 (0) | 0 | 0 / 21 | 0 |

Pre-turned aims kept: landings that kept the pre-turned aim, of all pre-turned hops (logged since fix 5; in `fix7-v05-a`
the other 10 re-aimed to the same rotation, see final review fix 4). Aim failures:
as above (the bracket counts those with the feet at .50, on a half-height block). False landings: `TP landed` more than
5 blocks off. Unchecked walk columns: columns a walk's feet entered that are no walk cell, a cut diagonal corner, a
checked turn overshoot or the end coast (`-`: before the walk trace, 4111d8e).

1. **False landings** (646481a). The bot counted position packets on the network thread, which reads a packet up to
   a frame before the client thread applies it. The teleport wait then saw the count change while the player still
   stood at the click position, took that as the landing and replanned from the old spot; the new plan's first aim
   failed three times. Before: 3–9 of them in each of the 8 runs since af8ea95 (1–7 more than 5 blocks off). After:
   none in any run since (the count now comes from `ClientPacketListener.handleMovePlayer`, after the move). No unit
   test: the cause was the thread, not a decision.
2. **Fall guard loops** (a2eac70). A guard that gave up after its 10 s while the player still fell started again on
   the next tick; in a narrow shaft (`fin-v05-a`) it re-entered 9 times over 98 s. The bot now stops (failsafe) after
   20 s of guarding without the player standing or swimming in between, or on the fifth guard start within 60 s and
   16 blocks of the first (`HideonleafFallLoops`, `HideonleafFallLoopsTest`; since 4f413f0 only starts outside
   fights whose guard did not end with the player standing count, see the final review fixes); the guard's click and
   turn code is unchanged. From the shaft's rim the guard rescued in both runs (161 ticks before, 39 after: the loop
   needs a longer bad streak than these runs had). Started at y 300 with no landing in range (`high-after`) the guard
   gave up after 201 ticks, started again and the bound stopped the bot at 20 s.
3. **Walks at Speed 350+** (38c41ea, 9e995a7; benchmark replay 4d0af75, review R1/R7). The walk headed for the next cell
   from 0.9 × the blocks per tick before a turn, cut the inside corner and coasted a block into the outer column; a
   walk's end could coast off an edge before the aim's sneak. The first fix braked into turns on the coast from the
   current speed; its sim (`walk-after`) entered more unchecked columns than before (18 of 48 cells against 5 of 45 in
   `walk-before`), and a tick-by-tick replay showed why: one more tick of forward moves the coast end by about a block
   at Speed 400, the camera still swung round while forward was held, and the end braking let the run coast up to 1.8
   blocks past the last cell at Speed 500. The walk model (see the contract) replaced it. Coast replay of the
   benchmark's walks (`final6`, `new`, 159 walks over 896 cells): unchecked columns per 100 cells 6.0 before, 7.6 after
   the first fix, 0 now; turn drift max 1.22 → 1.05 → 0.46 blocks; end coast max 1.24 → 1.21 → 0.51. The synthetic walks
   of `WalkModelTest` (turns of 45, 90 and 135°, a U-turn, stairs, a diagonal, a straight; Speed 350–500)
   never leave the checked columns or stall. In the sims since (`fin4`, `fix5`, `fix6`): 10 unchecked columns in 132
   walked cells, the feet 0.01–0.10 blocks over the column's edge where the trace logged them, at 0.03–0.31 blocks per
   tick: six on one walk at variation 0 (two columns beside a jump onto a step at (-577, 14–15), in three runs of it),
   three after a step down, one after a 45° turn; no falls. The price: a walk with turns is slower (16.7 ticks to the
   last cell in the replay against 11.0 under the old rules).
4. **Half-height floors** (0a570f6). `TravelRays.feetY` took `max(floor, y + layer)` with the layer of an empty
   feet cell at 0, so a bottom slab or mud under it never counted: every landing on a slab was planned with the eye
   half a block too high, and the bot's aim from the real eye found none. Before: 14 such aim failures in the 17 runs
   before the fix (14 of their 24 aim failures). After: none from a landing on a slab; one walk ended 0.2 blocks off
   its cell's centre with 0.02 blocks of the body over a neighbouring slab and stood on its edge (`fin4-v0-a`, see the
   open risks).
5. **Aim re-settle after a pre-turned teleport** (9c8a169). The bot pre-turned to the next hop's planned rotation,
   then aimed afresh on the landing and settled again (about 3 ticks per hop). The pre-turn now goes to the next hop's
   own varied aim, computed from the expected landing with the seed the hop keeps, and the landing keeps that rotation
   when it passes the same check the click runs from where the feet are; the click still checks the real camera.
   Sim (`fin4-v05-a` → `fix5-v05-a`): pre-turned hops prepare in 7.5 ticks instead of 9.9 (median 7 instead of 9),
   none of them starts a new camera move after the landing (7 % of the planned and 11 % of the direct ones before),
   every pre-turned aim passed its check (59 of 59, no fresh aim needed, no click rejected). Benchmark: 98.2–99.7 % of
   the pre-turned hops keep their aim; trips 38.4 → 38.0 ticks (`new`), 42.2 → 41.4 (`legacy`). Since 191627b an
   etherwarp keeps it only when it hits robustly (final review fix 4).
6. **Target scores** (0431cf0, review R2): see "Target choice". The sims show the benchmark's shift with 8–11 picks per
   source and run: a pick's score against the travel that followed went from 0.75 to 0.59–0.61 for plans and from 0.75
   to 0.67–0.73 for estimates (medians, `fix5-v05-a` → `fix6-*`; estimates spread from 0.3 to 2.0 between p10 and p90).
   Both stay below 1 because the sim's camera turns slowly (see the sim limits), so the sims cannot set the scale.
   `fix6-v05-a` switched once from a pre-planned target to an estimated rival 18.6 ticks cheaper (13.1 needed);
   `fix5-v05-a` kept its incumbent once against a rival 26.5 ticks cheaper (40 needed).

Review fixes on the planner side, each with a test that fails on the previous code: harmful and low blocks are no
walls for a coast (R1, 836ae1a), walks never end in water or coast into it (R4, 2e39fee), a failed aim check no
longer hides the next goal node (R5, a18172c), walks into cells whose landing is unverified are kept (R6, 993be24).
R7 gave the route search tests their own coast model and an arena test that floods more nodes than it retains and
throws mid-search (f750053), and the benchmark its coast replay (4d0af75). R3 narrowed the `data/` ignore pattern to
the repository root (d68b986), R8 makes `merge-bobby-regions` count only the chunks it wrote (a51101c).

### Fixes after the final review

The final review (at 149cbbf) found five more problems in the bot's walk, fall guard and aim. Each is fixed in its own
commit with tests; the benchmark (120 trips × 3 passes, the four configurations of the table above: `rev3` after
fixes 1–3, `rev4` after fix 4, `rev5` after fix 5) and one sim run (`fix7-v05-a`, below) check them. The branch also
merged the macro branch up to 19bb34f (2851b84). Trip times in `rev5`: 41.5 / 37.9 / 41.6 / 37.8 ticks (`legacy` /
`new` / `legacy-v05` / `new-v05`), the same as `final6` within 0.1.

1. **Double-tap sprint** (542633c). Vanilla starts a sprint on a fresh forward press within the sprint window (7
   ticks by default) of the previous fresh press, with or without the sprint key. The walk brakes and presses again
   within that window at every turn or end it brakes for, so near a walk's end (where the sprint key is up) the press
   sprinted at 1.3 × the push the walk model assumed. The bot now reads vanilla's trigger (`LocalPlayerSprintAccessor`)
   and the model counts such a press as a sprint. Coast replay (`rev5`): the model as first written sprinted
   unforeseen in 80 / 82 / 90 / 89 of 195 / 157 / 205 / 161 walks, with turn drift up to 0.54 / 0.47 / 0.54 / 0.47
   blocks; now in none, with drift up to 0.35 / 0.46 / 0.35 / 0.46. A late turn at Speed 400 and 500 drifted 0.53
   and 0.51 past the turn cell, within 0.4 now. The debug line `WALK sprint the walk model did not foresee` reports
   any sprint the model still misses.
2. **Fall loop bound in fights** (4f413f0). The start bound stopped the bot on the fifth guard start within 60 s and
   16 blocks however the guards ended. A shulker perched more than 8 blocks above known ground sends every levitation
   hit into the guard, so a normal fight there ended in the failsafe on its fifth hit. A start now counts only outside
   the fight states (FIGHT, ESCAPE*, ENTER_*, LEVITATION) and the 60-tick levitation grace, and it stops counting
   once its guard ends with the player standing or swimming. The 20 s time bound still covers every guard, so the
   shaft loop still stops (`HideonleafFallLoopsTest`).
3. **Walks stuck beside their last cell** (58f0c48). The last cell counted as reached only within 0.4 blocks of its
   centre when standing, and a standing step from beside the centre crosses the leg's centre line by the side offset
   × (step coast ÷ distance − 1). At rest 0.30 before and 0.40 beside the centre at Speed 500, the step was held for
   the leg allowance, and the walk stalled for 40 ticks and replanned. A run at rest anywhere in the last cell's column
   now counts as arrived. Within the leg allowance every such stuck rest lies in that column. The synthetic walks from
   nine starts across the start cell (Speed 350–500, three facings) never stall or leave the checked columns.
4. **Pre-turned etherwarp aims** (191627b). The landing kept a pre-turned rotation that hit the target exactly from
   the real landing. A transmission lands up to half a block off the expected point, so that hit could sit on the
   block's edge, where a little rotation or position error on the server misses. An etherwarp now keeps it only when
   it also passes `aimAt`'s robustness test from the live eye (`EtherwarpRays.hitsRobustly`); otherwise it aims
   afresh with the same seed. Benchmark: kept 98.4 / 99.5 / 98.0 / 99.7 % → 78.1 / 78.2 / 78.9 / 77.2 %, and another
   19.8 / 21.2 / 18.9 / 22.5 % re-aim to the identical rotation (no robust aim exists from there, so `aimAt` falls
   back to the same exact hit and the camera does not move). Trip and aim ticks per trip stay within 0.1 (37.9–38.0
   and 14.2 for `new`, 41.4–41.5 and 15.8 for `legacy`), so 9c8a169's gain stays. The AIM debug line says
   `preTurn=kept`, `same`, `fresh` or `none`.
5. **End sneak flips** (dfd6b2e). The sneak at a walk's end before an etherwarp was down only on the ticks held for
   the end. Every press between them released it and the next brake pressed it again, and a walk that ended on a
   press ended with it up, so the aim pressed it once more. The press after a sneak tick also moved crouched (vanilla
   crouches on last tick's shift key), at 0.3 × the push the model assumed. The sneak now stays down once pressed
   until the walk ends and carries into the aim, and the walk model scales a crouched press and step by the sneaking
   speed (no sprint starts crouched). Coast replay (`rev5`): the old rule released the sneak 20 / 17 / 22 / 24 times
   in 20 / 16 / 22 / 23 walks and ended 10 / 5 / 10 / 7 walks with it up; now never, with no stalls, unchecked
   columns or unforeseen sprints. The end coast mean went from 0.24 / 0.25 / 0.24 / 0.26 to 0.20 / 0.23 / 0.20 /
   0.23 blocks, at 0.3–0.5 ticks more to rest per walk. Over 3456 synthetic walks before an etherwarp: 1219 releases
   in 946 walks before, none now; 0.2 ticks per walk slower on average.

Sim `fix7-v05-a` (the final code, default variation; its variation-0 twin was not run): 218.7 kills/h, 3.7 s of
travel and 5.0 teleports per kill, 12.0 prepare ticks per teleport. Of 61 pre-turned hops 51 kept their aim and 10
re-aimed to the same rotation, so none moved the camera again. No aim failures, false landings, falls, walk stalls,
unchecked walk columns (21 walked cells) or unforeseen sprints; 4 of 7 walks ended with the sneak carried into the
aim.

### Hub travel legs (spot farming)

`XCLIPSEN_SIM_WORLD=hub XCLIPSEN_SIM_MODE=travel XCLIPSEN_SIM_LEG_MODES=both scripts/sim-autotest.sh 1800` on
2026-12-08: the seven Hub legs of `docs/simulation.md`, each once with teleports and once walking, through a
`TravelTrip` like the farm bot's. Three runs, each fixing what the one before showed:

| Run | Code | Arrived | Teleports | Falls | Failures |
|---|---|---|---|---|---|
| `hub-travel-1` | `207bfcc` | 10/14 | 54 | 1 | legs 1, 3 (teleports): planning failed, the teleport search found nothing from above and beside the crypt; legs 4, 14 (walking): 15 s without progress on complete routes that first lead away from the goal |
| `hub-travel-2` | `a7d896f`: walking guide, progress along routes | 12/14 | 59 | 3 | legs 5, 10 stopped 1.7 and 2.0 blocks out (radius 1.5 and 2): arrival by the planner's cell test at the far corner of a goal cell |
| `hub-travel-3` | `ea9c67f`: exact arrival | 14/14 | 60 | 0 | none |

Run 1 already had the early arrival on leg 10 (reported at 2.45 blocks for radius 2), but the run coasted into the
radius before the scenario looked. What the teleports save in run 3 (ticks with teleports vs walking):

| Leg | With teleports | Walking | Saved |
|---|---|---|---|
| Hub spawn → crypt entrance | 245 | 707 | 65 % |
| Hub spawn → Golden Ghoul A (into the crypt) | 288 | 750 | 61 % |
| Golden Ghoul A → B (through the tunnels) | 66 | 217 | 69 % |
| Golden Ghoul B → Graveyard | 141 | 403 | 65 % |
| West hills → east dock (460 blocks) | 258 | 2198 | 88 % |
| North edge → south edge (390 blocks) | 212 | 1547 | 86 % |
| South edge → mountain top (107 blocks up) | 56 | 1896 | 97 % |

Performance in run 3 (software rendering on the VPS): client tick p50 1.9 ms, p99 4.6 ms, max 30.5 ms, no tick over
50 ms; plans p50 40 ms, p95 and max 250 ms (the long-trip budget).

### Follow walk profile (Hub, Speed 400, Autostep Talisman)

2026-12-11 on netcup, `XCLIPSEN_SIM_AUTOSTEP=true` (step height 1.0) and Speed 400, the same 14 legs through a
`TravelTrip`: `base2-travel` on `188ac5c` (careful profile, the walk metrics already in) against `follow6-travel` on
`58b6295` (follow profile). Ticks per leg (teleports on / walking):

| Leg | Careful on | Follow on | Careful walking | Follow walking |
|---|---|---|---|---|
| Hub spawn → crypt entrance | failed (no path) | 195 | 597 | 373 |
| Hub spawn → Golden Ghoul A | 283 | 273 | 698 | 512 |
| Golden Ghoul A → B | 60 | 42 | 221 | 132 |
| Golden Ghoul B → Graveyard | 130 | 146 | 396 | 218 |
| West hills → east dock | 261 | 253 | 1718 | 1048 |
| North edge → south edge | 180 | 188 | 1294 | 849 |
| South edge → mountain top | 57 | 55 | 1263 | 790 |

The walking legs take 37 % fewer ticks (6187 → 3922), the teleport legs about the same (971 → 957 without leg 1).
Over the run: forward released in 14.2 % of the moving ticks (52.4 %), 186 brakes (938), 0 columns off the checked
ones (20), 11 unplanned drops (16; all of at most 3 blocks, the careful run had drops of 4, 5 and 7) and 0 falls (2);
14/14 legs arrived (13/14). Client tick p50 2.7 ms, p99 8.3 ms, no tick over 50 ms (careful 2.6 / 8.1 / 0).

Five follow runs before it each showed something to fix: a strafe key left down by the careful end (the player
circled its last cell), a last cell below the feet counted as reached on the edge above (15 replans in a row), two
staircase flights of 4 blocks (the descent guard), the guard stalling at the top of planned drops (standing runs,
planned drops), a 5.7-block fall past the end of a walk (flights past the end, the careful end guarded) and an
exception when the careful end started on the walk's first tick. Three of the non-JFR runs also had 30 to 41 client
ticks over 50 ms (p99 34 to 40 ms) that neither the JFR runs nor the final run showed; their cause is open.

## Open risks and what to test on Hypixel

The benchmark and the sim share the planner's assumptions about Hypixel; these need real runs:

- **Cost model calibration.** The teleport latency (4.8 ticks) comes from 41 teleports on one day; the turn table from
  `HumanRotation` at 60 fps. Lag, another ping or a low frame rate shift the balance between turning, walking and
  hopping. Check on Hypixel: the planned ticks of complete plans (`TARGET plan cost … t` in the debug log) against
  the travel time the run statistics show.
- **Speed attribute.** Walks are priced from the movement speed attribute without the sprint modifier. If Hypixel's
  Speed stat reaches the client differently (other modifiers, a lagging attribute update), walks are mispriced. Check:
  a few walked legs against their planned ticks with Speed 350+.
- **Mana.** Waits and reserve dips depend on `ActionBarStats.manaRegenPerTick`; a wrong estimate makes the planner
  wait or switch to transmissions too early or too late. The sim never ran short of mana (no mana waits), so this
  path is only covered by unit tests and the benchmark's low-mana trips.
- **Look Speed.** Turn costs are divided by the Look Speed; whether `HumanRotation` really slows down linearly at 0.5 is
  untested.
- **Budget on slower clients.** About 4 % of searches end at the 250 ms budget with a partial plan (the bot replans
  from its end). A slower CPU or a busy client raises that share; the plan log (`PLAN#… end=… stages=… nodes=…`)
  shows how far a search got. Most of them are etherwarp goals with only 1–3 vantages (11 % of those plans end
  partial in the benchmark, 1 % of those with more); in the sims every partial plan had 0–1 vantages.
- **Aim check failures.** 1.1 % of the etherwarp aim checks fail; such an edge also discards dearer offers into its
  node (see the known gaps), which can make a plan longer or partial.
- **Aims after a walk.** The search checks an etherwarp's aim from its cell's centre, while a walk may rest up to 0.45
  blocks past its last cell's centre (the walk model). Three of the five aim failures in the sims since the fixes
  (`fin4-v05-a`, `fix5-v05-a`, `fix6-v0-a`) are the same hop: after the same two-cell walk from a fight the feet come to
  rest 0.25 blocks off `[-714,119,81]`'s centre (z 81.70 in all three), and the aim onto `[-720,134,41]` that the search
  found from the centre misses. Each costs the three aim ticks and a replan. Checking a walk's last aim from where its
  coast rests would catch it.
- **Standing in a pit on the shulker.** Both planners find no plan from some cells right on a shulker inside a pit
  towards some goals (`end=none` after the start node alone): 2 of 38 plans in `new-v05-a`, reproduced offline with the
  old planner, and 2 of 36 in `fix6-v0-a`, both right after a kill at `[-592,95,39]`; towards other goals the same start
  plans fine. Not a regression, but two such failures skip the target and close its spot for 90 s: in `fix6-v0-a` the
  only visible Hideonleaf then sat on that spot for 8 s of scouting. A failure with no edge from the start says more
  about the start than about the target; not closing the spot for it would avoid the wait.
- **Walk time.** Walks are priced at sprint speed (about a block per tick at Speed 400) plus the start-up and the coast
  to rest. In the sim the bot's walk phase took 3.4–6.5 ticks per cell: it turns the camera towards every next cell
  and holds forward only within 30–50° of it, does not sprint on the last three cells and brakes at the end, at 10–14
  fps. The benchmark's coast replay measures the same with the bot's own rules at 60 fps: 16.7 ticks to the last
  cell per walk (5.6 cells, 1.8 turns on average) against the 10.6 the walk is priced at, 11.0 under the rules before
  the walk fixes, which now brake into every turn. Walking was only 0.1–0.6 s of the 3.3–4.1 s of travel per kill in
  the sim, but the planner likes walks more than the bot's execution justifies. Check `walk t/cell` in the run report
  on Hypixel; if it stays above about 2, price turns inside a walk and the slower last cells, in the search and in
  the benchmark's timed walk alike.
- **Walking at Speed 350+.** The walk model keeps the ground coast on the checked columns (replay at Speed 350–500, the
  benchmark's walks, no falls in the sims since). It does not model the air: the bot jumps when the feet hit a block's
  side with forward held (`horizontalCollision`), and a jump carries the run on under air drag (0.91 per tick against
  0.546 on the ground). In `fix5-v05-a` a walk along a step's side jumped in its last cell and the feet came down 2.6
  blocks past it, on top of the step; the aim from there failed and the bot replanned (16 ticks). The other unchecked
  columns since (10 in 132 cells, follow-up 3) are the feet half a block off the leg at walking speed, next to a step up
  or down or after a turn, at most 0.1 blocks deep where logged. Jumping only towards a higher next cell, not on any
  collision, would remove the overshoot. On Hypixel at Speed 350+, check the `WALK off path` lines and the coast before
  the click.
- **Walk model limits.** Two synthetic cases still leave the checked columns, which the benchmark's walks never
  produce. A walk that turns on its first cell, started at rest off the start cell's centre with the camera facing
  away, takes the standing turn shortcut and presses at up to 50° off the walk direction: 138 of 1568 such runs
  entered an unchecked column and 12 stalled. From the start cell's corners the camera keeps turning during the tick
  after the decision, which the model, deciding on the yaw at that moment, does not see: turn drift up to 0.51 blocks
  in 4 of 20384 runs (0.4 allowed). On Hypixel, check the `WALK off path` lines after short walks from a landing, and
  that `WALK sprint the walk model did not foresee` never appears.
- **Half-height floors.** Fixed for landings (0a570f6). A walk that ends off its cell's centre can still stand on a
  neighbouring slab's edge: in `fin4-v0-a` 0.02 blocks of the body hung over a smooth sandstone slab beside sand,
  the feet rose to 109.50 and the aim planned from 109.0 found nothing (8 ticks and a replan).
- **Target scores** are calibrated on the benchmark's replay (its timing model, the camera at 60 fps), not on Hypixel,
  and the estimate's spread is wide (p10 −20, p90 +18 ticks). Check on Hypixel: the chosen candidate's `travel=` in
  the `TARGET candidates` line against the ticks until the etherwarp onto it, for planned and estimated choices
  alike (both should be off by the same factor if the timing model is off).
- **Fall guard and false landings** only ran in the sim. The fall guard's loop bound is a failsafe stop (20 s without
  standing, or five guard starts within 60 s and 16 blocks that came outside a fight and did not end with the player
  standing), which on Hypixel also sends the alert; the landing
  detection now reads the position packet on the client thread after the move, which a real connection's packet
  order should not change. Check that `TP landed` lines never report the click position.
- **Sim limits.** The headless client runs at 10–14 fps with software rendering, so turns there take more ticks than
  on a real client (`HumanRotation` advances at most 0.05 s per frame, so at 12 fps the camera moves at about 60 % of
  its speed: a teleport's prepare phase takes 11–13 ticks there against 5–6 in the benchmark), and a 300 s run has
  only 16–21 kills: kill rates differ by 5–15 % between identical runs. The sim shows that the bot works with the
  planner, not Hypixel's kill rate.
