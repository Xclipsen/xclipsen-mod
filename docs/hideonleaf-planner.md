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
  a shulker stops it, or ground at most one block lower catches it.
- Variation (`HideonleafVariation`): every teleport landing (not the goal shot) costs up to `routeNoiseShare(v)` more,
  drawn from the request's `routeSeed` only (no shared `Random`); variation 0 is the deterministic optimum per seed,
  the default 0.5 gives slightly varied near-optimal routes. The heuristic's hop cost rises by the mean noise
  (`HideonleafRouteSearch.noiseCompensation`), so a higher variation does not make the search less greedy.
- Budget: `DEFAULT_BUDGET_MS` = 250 ms (scouting legs 200 ms with weight 3). Searches that run out return a partial
  plan towards the goal; the bot replans from where it ends.

## Search

A* over standing cells in two modes:

- **Rest** nodes: the start and every teleport landing. The camera points where the teleport was clicked, and most
  of the turn to the next hop happens during the teleport (the bot pre-turns 2 ticks after the click).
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
| Re-settle on the fresh aim after a pre-turned teleport | 2.97 | shortest precise turn |
| Walk | distance ÷ (1.3 · 0.98 / 0.454 · speed): ~1 block/tick at Speed 350; ×3 in water | sprint physics; speed is the attribute without the sprint modifier |
| Walk start-up / coast to rest | 2 / 8 | ground physics at speed 0.35 |
| Jump up / drop down per block | 2 / 0.5 | |
| Fall after a transmission | gravity ticks (1 block: 5, 3 blocks: 9) | `fallTicks` |
| Mana | 0.04 per point, plus waits and reserve dips | see below |

Edge costs:

- **Etherwarp** from a rest node: `max(correction, turn(angle) − 3.8)` (the pre-turn hides 3.8 ticks of the turn) +
  click + latency + ground + mana + route noise. From a moving node the aim waits for rest:
  `max(8, turn(yaw angle))`. From the start: the full turn from the request's camera rotation (45° when unknown).
- **Goal shot**: like an etherwarp, but a robust aim (the bot's direct check accepts it from four offsets) needs no
  re-settle, and it carries no route noise.
- **Transmission**: aim as above + click + latency + fall + ground + mana + route noise.
- **Walk**: per cell from the node's position; from a rest node add the start-up and half of any camera turn beyond 50°
  before forward is held.
- **Mana**: with known mana, every node carries its mana balance on arrival: the parent's balance minus the hop's
  spend, plus the regeneration over the edge's real ticks, capped at the maximum. A hop that needs more than the
  balance pays the wait; one that dips into the reserve kept for the escape pays the ticks to regenerate the dip.
  Without known mana only the flat price applies.

Known gaps: the cost of correcting into the planned cell after an off-centre landing, aim failures and the
transmission landing spread are not priced (the replay shows them as "other"); the bot always re-settles on a fresh
aim after a teleport (about 3 ticks per hop), even when the pre-turned rotation would already hit. An etherwarp the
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

120 trips × 3 passes per configuration, same trips, seeds and terrain for all (`-PbenchLabel=coast`, the final
code):

| | legacy | new | legacy, variation 0.5 | new, variation 0.5 |
|---|---|---|---|---|
| Trip ticks mean / p50 / p95 | 42.5 / 40.3 / 71.2 | **38.7** / 37.9 / 65.7 | 42.5 / 40.9 / 71.9 | **38.4** / 37.5 / 63.2 |
| Against legacy on the same trips: mean ratio, faster / slower | - | 0.934, 222 / 46 | 1.004, 18 / 25 | 0.929, 225 / 40 |
| Ticks per trip: aim / click / flight / walk | 16.6 / 3.0 / 17.5 / 4.7 | 14.8 / 2.6 / 16.1 / 4.7 | 16.7 / 2.9 / 17.3 / 4.8 | 14.7 / 2.5 / 15.9 / 4.8 |
| Teleports per trip (transmissions) / walks (blocks) | 2.81 (0.46) / 0.54 (1.7) | 2.73 (0.15) / 0.46 (2.8) | 2.79 (0.43) / 0.56 (1.7) | 2.71 (0.13) / 0.46 (2.8) |
| Trips reaching the goal / unsafe landings | 100 % / 0 | 100 % / 0 | 100 % / 0 | 100 % / 0 |
| Complete plans (partial / plans) | 94.9 % (19 / 375) | 95.9 % (15 / 369) | 95.2 % (18 / 376) | 96.2 % (14 / 369) |
| Planner wall ms p50 / p95 / max | 28.9 / 400.0 / 400.7 | **8.9** / 250.1 / 250.3 | 28.6 / 400.0 / 400.7 | **8.6** / 250.1 / 250.4 |
| Allocation per plan KiB p50 / p95 / max | 1023 / 5752 / 7032 | **28** / 982 / 1462 | 1035 / 5761 / 7160 | **27** / 973 / 1784 |
| Nodes expanded p50 / p95 | 196 / 2807 | 206 / 4564 | 201 / 2889 | 226 / 4535 |
| Cell reads p50 / p95 (thousands) | 1666 / 25610 | 506 / 16834 | 1761 / 25655 | 568 / 16809 |

- Routes are 9–10 % faster (3.8 ticks per trip at variation 0, 4.1 at 0.5): less turning (turns are priced with the
  pre-turn during the flight), fewer transmissions (0.46 → 0.15 per trip) and shorter flights; a few more blocks are
  walked where a walk saves a hop. The weighted search loses nothing against an almost exhaustive one: weight 1 with
  a 5 s budget (`new-w1`) gave 38.7 ticks against 38.3 for the default in the same run. The walk coast rule (see
  Search) left the trip times unchanged (38.7 before and after).
- The planner at af8ea95 allocated 6.2 MB per plan (p50; p95 63 MB, `-PbenchLabel=baseline-af8ea95`); the
  allocation-free helpers brought that search to 1.0 MB, the arena the new one to 28 KiB. The p95 is the arena
  growing during a large search (it keeps what it grew, up to its retain limit).
- About 4 % of the searches run out of budget in both planners (the p95 wall time is the budget). The new search
  expands 2.6 times as many nodes per millisecond. 250 ms keeps the completeness of 400 ms: 150 / 250 / 400 ms gave
  38.2 / 38.2 / 38.4 ticks per trip with 94.7 / 95.9 / 95.9 % complete plans.
- Variation (coordinator's audit): the route noise raises the cost of every teleport edge on average, which makes the
  old heuristic relatively less greedy. In the new search the hop term of the heuristic grows by the mean noise
  (`noiseCompensation`). Paired per trip (first plan of each trip, same seeds), variation 0.5 expanded 5.4 % more
  nodes than variation 0 without the compensation (geometric mean; `noise-before`) and 2 % fewer with it (`coast`),
  with 14 against 15 partial first plans. The old planner shows the effect at 4.7 % more nodes and 17 against 18
  partial first plans. The pooled medians in the table move by ±10 % between runs either way.
- The first baseline (`baseline-af8ea95`) measured 45.7 ticks per trip for the old planner. The replay then learned
  two things the bot really does (it aims while the feet still coast after a walk; the plan's goal shot goes ahead
  right after a walk), which brings the same planner to 42.5. All comparisons above use the final replay.

### Headless in-game runs

INGAME_RESULTS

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
  partial in the benchmark, 1 % of those with more).
- **Aim check failures.** 1.1 % of the etherwarp aim checks fail; such an edge also discards dearer offers into its
  node (see the known gaps), which can make a plan longer or partial.
- **Standing in a pit on the shulker.** Both planners find no plan from some cells right on a shulker inside a pit
  (`none` in the plan log; 2 of 38 plans in one sim run); the bot then recovers on its own. Not a regression.
- **Walk time.** Walks are priced at sprint speed (about a block per tick at Speed 400) plus the start-up and the coast
  to rest. In the sim the bot's walk phase took 3.4–6.4 ticks per cell: it turns the camera towards every next cell
  and holds forward only within 30–50° of it, does not sprint on the last three cells and brakes at the end, at 10–14
  fps. Walking was only 0.1–0.6 s of the 3.3–4.1 s of travel per kill there, but the planner likes walks more than
  the bot's execution justifies. Check `walk t/cell` in the run report on Hypixel; if it stays above about 2, price
  turns inside a walk and the slower last cells, in the search and in the benchmark replay alike.
- **Walking at Speed 350+.** In the sim the run coasted about a block past a walk's last cell and overshot corners
  by one to two blocks (two after a jump). The planner's coast rule looks one block ahead; a longer overshoot can
  still reach an edge. Sneaking as soon as a walk ends before an etherwarp would let vanilla's edge protection stop
  the coast (bot side).
- **Bot side (follow-ups, not in this branch).** The target choice (`TargetScore` constants DIRECT 15, ETHER_HOP 18,
  PLAN_LATENCY 8 ticks) was sized for the old planner's plans and timing; the bot re-settles on a fresh aim after
  every pre-turned teleport (about 3 ticks per hop) even when the pre-turned rotation would hit. In a narrow shaft
  the fall guard looped for about 100 s: each transmission up found an etherwarp target, but the player fell back
  below the rim before the click.
- **Sim limits.** The headless client runs at 10–12 fps with software rendering, so turns there take more ticks than
  on a real client, and a 300 s run has only about 19 kills: kill rates differ by several percent between identical
  runs. The sim shows that the bot works with the planner, not Hypixel's kill rate.
