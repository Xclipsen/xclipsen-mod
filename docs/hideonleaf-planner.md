# Hideonleaf route planner

The Hideonleaf bot travels between shulkers on Galatea by walking, etherwarping (sneak + click: teleport onto the
targeted block) and instant transmission ("AOTV": 12 blocks forward). `HideonleafPathPlanner` plans those trips on
one background thread (`xclipsen-hideonleaf-planner`) against a snapshot of the world (`HideonleafWorldSnapshot`);
the bot executes the steps on the client thread. This page describes the search (`HideonleafRouteSearch`), its cost
model (`HideonleafTiming`), how both are measured offline and in a headless client, and what came out of it.

## Contract with the bot

- `HideonleafPlanRequest` is built on the client thread (`HideonleafBot.buildPlanRequest`) and read-only afterwards:
  start position and cell, goal (`ETHER_ONTO` a block, `NEAR` a cell, `NEAR_COLUMN`), ranges, shulker cells
  (`blocked`), banned edges, mana state, route seed and variation, camera rotation, movement speed (without the
  sprint modifier: the planner adds sprinting) and the macro's Look Speed.
- `HideonleafPlan` carries the steps (`WALK` per cell, `ETHER` with target block and click rotation, `AOTV` with
  rotation and predicted landing), `complete`, `ticks` (planned travel time without the variation's noise share),
  `expanded`, `millis`, vantage stats and `note` (`direct`, `goal`, `goal(unproven)`, `best-h`, `nearest`, `none`,
  followed by search counters). `scripts/sim-autotest-report.py` reads the first word as the plan end.
- Safety: every landing is standable (feet and head passable, support below), dry, outside shulker cells (only the
  final etherwarp may land on the goal shulker's cell), not reached over a banned edge
  (`HideonleafPathPlanner.edgeKey`: from-cell plus etherwarp target block or transmission landing cell), and every
  etherwarp edge is confirmed with the bot's own `EtherwarpRays.aimAt` before a plan can use it. Transmission landings
  are never beside a void gap and never after a fall of more than 3 blocks. Walks end (before a teleport or at the
  end of a plan) and turn only where the run's coast, about a block on in its direction, stays on its feet: a wall or
  a shulker stops it, or ground at most one block lower catches it. A diagonal step needs such ground under both
  cells it cuts past as well.
- Variation (`HideonleafVariation`): every teleport landing (not the goal shot) costs up to `routeNoiseShare(v)` more,
  drawn from the request's `routeSeed` only (no shared `Random`); variation 0 is the deterministic optimum per seed,
  the default 0.5 gives slightly varied near-optimal routes. The heuristic's hop cost rises by the mean noise
  (`HideonleafRouteSearch.noiseCompensation`), so a higher variation does not make the search less greedy.
- Budget: `DEFAULT_BUDGET_MS` = 250 ms (scouting legs 200 ms with weight 3). Searches that run out return a partial
  plan towards the goal; the bot replans from where it ends.

## Search

A* over standing cells in two modes:

- **Rest** nodes: the start and every teleport landing. The camera points where the teleport was clicked, and most
  of the turn to the next hop happens during the teleport: 2 ticks after the click the bot turns to the next hop's
  own varied aim, computed from the expected landing with the seed that hop keeps, and the landing keeps that
  rotation when it passes the click's own check from where the feet are (else it aims afresh, one more settle).
- **Moving** nodes: cells reached by walking. The next teleport waits for the feet to come to rest (8 ticks); the
  camera turns meanwhile. A moving node is not created where the resting node of the same cell is already cheaper by
  a walk start-up (dominance). At Speed 350 the run coasts on about a block after forward is released (further when
  it drops), so a cell whose next cell in the walk's direction is an edge (two or more blocks down, or unknown) is
  only walked through: no teleport starts there, and no walk turns or ends there. In the sim a walk that stopped at
  a shaft's rim coasted in. A diagonal step also needs ground (at most a block lower) under both cells it cuts past,
  not only room for the body: the run drifts into a corner it cuts, more right after a turn or a drop. In the sim a
  walk fell four blocks into such a corner.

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

**End.** The search stops when the goal node is popped (its etherwarp verified). Otherwise (budget, 30 000 stage
expansions or 400 000 nodes) it returns the path to a generated goal node, to the node with the least heuristic, or to
the node nearest the goal (at least 3 blocks closer than the start), after verifying its etherwarps. When such a path
holds an etherwarp the aim check rejects, the best or nearest expanded node is used instead: the paths of expanded
nodes are verified already.

**Memory.** All per-node state lives in primitive arrays and fastutil maps owned by a `HideonleafSearchArena`, one
per planning thread, reused by every search (cut back to 16 384 nodes / entries after a huge search, about 6 MB at
most). The snapshot view caches sections in a direct-mapped table; rays, aims and transmission predictions write into
scratch arrays. A typical plan allocates under 30 KiB.

## Cost model

Every edge is priced in client ticks of wall-clock time, the way the bot executes it (`HideonleafTiming`). The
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
  the pre-turned aim, 98–99.7 % of hops in the benchmark), but pricing that floor at 0 shortened no benchmark trip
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
pre-turned hop whose kept aim fails its check from the real landing (0.3–1.8 % of them). An etherwarp the
aim check rejects also discards the dearer offers that reached its node before it (the node can still be reached
from nodes expanded later); checking every offer at once would cost far more than the 1.1 % failures lose.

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
  pre-turn, settle, sneak, latency, falls, walks, mana waits, replans with their planning latency) and checks every
  landing for safety independently of the planner. Trips are interleaved per configuration so machine load hits all
  alike; seeds differ per pass.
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
`new` is `HideonleafRouteSearch` with its 250 ms budget.

### Offline benchmark

120 trips × 3 passes per configuration, same trips, seeds and terrain for all (`-PbenchLabel=corner`, the final
code):

| | legacy | new | legacy, variation 0.5 | new, variation 0.5 |
|---|---|---|---|---|
| Trip ticks mean / p50 / p95 | 42.6 / 40.3 / 71.2 | **38.6** / 37.9 / 63.8 | 42.8 / 40.9 / 72.9 | **38.5** / 37.5 / 63.1 |
| Against legacy on the same trips: mean ratio, faster / slower | - | 0.932, 222 / 44 | 1.006, 16 / 29 | 0.929, 224 / 41 |
| Ticks per trip: aim / click / flight / walk | 16.6 / 3.0 / 17.6 / 4.7 | 14.7 / 2.6 / 16.1 / 4.7 | 16.7 / 2.9 / 17.4 / 4.9 | 14.7 / 2.5 / 15.9 / 4.8 |
| Teleports per trip (transmissions) / walks (blocks) | 2.81 (0.47) / 0.54 (1.7) | 2.73 (0.14) / 0.44 (2.8) | 2.79 (0.44) / 0.56 (1.7) | 2.71 (0.13) / 0.46 (2.8) |
| Trips reaching the goal / unsafe landings | 100 % / 0 | 100 % / 0 | 100 % / 0 | 100 % / 0 |
| Complete plans (partial / plans) | 94.7 % (20 / 375) | 95.9 % (15 / 369) | 94.7 % (20 / 377) | 95.9 % (15 / 369) |
| Planner wall ms p50 / p95 / max | 28.7 / 400.1 / 400.9 | **7.8** / 250.1 / 250.3 | 29.7 / 400.1 / 401.0 | **8.3** / 250.1 / 250.4 |
| Allocation per plan KiB p50 / p95 / max | 1023 / 5639 / 6877 | **28** / 948 / 1458 | 1038 / 5693 / 6699 | **27** / 922 / 1292 |
| Nodes expanded p50 / p95 | 196 / 2782 | 206 / 4438 | 203 / 2873 | 225 / 4285 |
| Cell reads p50 / p95 (thousands) | 1666 / 24864 | 531 / 16701 | 1816 / 25133 | 570 / 16130 |

- Routes are 9–10 % faster (4.0 ticks per trip at variation 0, 4.3 at 0.5): less turning (turns are priced with the
  pre-turn during the flight), fewer transmissions (0.47 → 0.14 per trip) and shorter flights; a few more blocks are
  walked where a walk saves a hop. The weighted search loses nothing against an almost exhaustive one: weight 1 with
  a 5 s budget (`new-w1`) gave 38.7 ticks against 38.3 for the default in the same run. The walk rules for coasting
  and corners (see Search) left the trip times unchanged (38.7 before them, 38.6 after).
- The planner at af8ea95 allocated 6.2 MB per plan (p50; p95 63 MB, `-PbenchLabel=baseline-af8ea95`); the
  allocation-free helpers brought that search to 1.0 MB, the arena the new one to 28 KiB. The p95 is the arena
  growing during a large search (it keeps what it grew, up to its retain limit).
- 7–8 % of the searches run to the budget in both planners (the p95 wall time is the budget), 4–5 % end with a
  partial plan. The new search expands 2.6 times as many nodes per millisecond. 250 ms keeps the completeness of
  400 ms: 150 / 250 / 400 ms gave 38.2 / 38.2 / 38.4 ticks per trip with 94.7 / 95.9 / 95.9 % complete plans
  (`budget`, before the walk rules).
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

300 s per run (`scripts/sim-autotest.sh 300` with JFR; Speed 400, Look Speed 100 %, 10–14 fps). All runs in the
first table use the final bot code (`fin3-*` also has the macro branch's last review fixes, which touch alerts,
disconnects, the trip to Galatea and settings, not travel). For the old planner's runs (`oldfin-*`),
`bench/LegacyPathPlanner.kt` (400 ms budget) was swapped into `HideonleafPathPlanner` for the run only. `fin2-*` ran
the new planner before the corner rule, `fin3-*` the final code. Every run starts at the same spot with the same
first target; which Hideonleafs spawn after that differs from run to run.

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
  old planner's 6). Three followed the bot's false landing detection (bot side, below) and one a walk that ended off
  the cell's centre.
- **Falls.** The old planner's fall (`oldfin-v05-a`) was a one-cell walk that stopped at an edge; the feet coasted
  off while the bot aimed. The coast rule forbids that walk. Before the rule, `fin-v05-a`'s walk stopped at a
  shaft's rim and coasted in, and the fall guard looped for about 100 s (9 re-entries; 139.5 kills/h); `fin-v0-a`
  fell twice after walks overshot. With the coast rule, `fin2-v05-b` cut a diagonal corner and fell four blocks into
  it, which the corner rule now forbids, and `fin2-v05-a` drifted a block sideways over a gap beside the path while
  jumping up a step before a turn (bot side: at Speed 400 the walk heads for the next cell once it is within about
  0.9 blocks of the current one, so it cuts the inside of turns). The fall guard caught both within 11 ticks. The
  final runs had no falls.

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

## Open risks and what to test on Hypixel

The benchmark and the sim share the planner's assumptions about Hypixel; these need real runs:

- **Cost model calibration.** The teleport latency (4.8 ticks) comes from 41 teleports on one day; the turn table from
  `HumanRotation` at 60 fps. Lag, another ping or a low frame rate shift the balance between turning, walking and
  hopping. Check on Hypixel: the planned ticks of complete plans (`TARGET plan cost … t` in the debug log) against
  the travel time the run statistics show.
- **Speed attribute.** Walks are priced from the movement speed attribute without the sprint modifier. If Hypixel's
  Speed stat reaches the client differently (other modifiers, a lagging attribute update), walks are mispriced. Check:
  a few walked legs against their planned ticks with Speed 350+.
- **Mana.** Waits and reserve dips depend on `HideonleafItems.manaRegenPerTick`; a wrong estimate makes the planner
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
- **Standing in a pit on the shulker.** Both planners find no plan from some cells right on a shulker inside a pit
  (`none` in the plan log; 2 of 38 plans in one sim run); the bot then recovers on its own. Not a regression.
- **Walk time.** Walks are priced at sprint speed (about a block per tick at Speed 400) plus the start-up and the coast
  to rest. In the sim the bot's walk phase took 3.4–6.5 ticks per cell: it turns the camera towards every next cell
  and holds forward only within 30–50° of it, does not sprint on the last three cells and brakes at the end, at 10–14
  fps. Walking was only 0.1–0.6 s of the 3.3–4.1 s of travel per kill there, but the planner likes walks more than
  the bot's execution justifies. Check `walk t/cell` in the run report on Hypixel; if it stays above about 2, price
  turns inside a walk and the slower last cells, in the search and in the benchmark replay alike.
- **Walking at Speed 350+.** In the sim the run coasted about a block past a walk's last cell, overshot corners by
  one to two blocks (two after a jump) and drifted up to a block sideways while turning or jumping. The coast and
  corner rules cover a block of overshoot and cut corners; a longer overshoot, or a sideways drift beside a drop
  (`fin2-v05-a`), can still reach an edge. Sneaking as soon as a walk ends before an etherwarp would let vanilla's
  edge protection stop the coast, and heading for the next cell later before a turn (the walk switches within about
  0.9 blocks of a cell at Speed 400) would stop the drift (bot side).
- **Landing on slabs.** The planner puts the feet on the cell's floor at a whole block. On a bottom slab (or another
  half-height block) they settle half a block lower, and an etherwarp aimed from the planned eye can miss (most of
  the sim's aim failures, with both planners). The bot's aim check catches it (3 ticks and a replan); modelling the
  floor's collision height in the snapshot would remove it.
- **Bot side (follow-ups, not in this branch).** The target choice (`TargetScore` constants DIRECT 15, ETHER_HOP 18,
  PLAN_LATENCY 8 ticks) was sized for the old planner's plans and timing; the bot re-settles on a fresh aim after
  every pre-turned teleport (about 3 ticks per hop) even when the pre-turned rotation would hit. In a narrow shaft
  the fall guard looped for about 100 s: each transmission up found an etherwarp target, but the player fell back
  below the rim before the click. The landing check sometimes reports a teleport 2 ticks after the click while the
  player still stands at the old position (in every run, also at af8ea95); the bot then replans from there, and the
  new plan's first aim fails three times.
- **Sim limits.** The headless client runs at 10–14 fps with software rendering, so turns there take more ticks than
  on a real client, and a 300 s run has only 17–19 kills: kill rates differ by 5–10 % between identical runs. The
  sim shows that the bot works with the planner, not Hypixel's kill rate.
