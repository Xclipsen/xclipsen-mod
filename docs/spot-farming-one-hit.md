# Spot Farming: fluid walking, one-hits and the Revenant slayer

The agreed plan of 2026-12-11 (grilling session with la, checked against the code by a review agent). Its decisions
are 16–38 in [spot-farming.md](spot-farming.md#decisions); this page holds the findings, the design, the tests and the
order of work. It grows with the implementation; `plan.md` tracks the status.

## What la observed in game (Hub Crypt, Crypt Ghouls, high Speed stat, Autostep Talisman)

- The walk "gets stuck at almost every block": it follows the path cell by cell, does not go properly to the target
  and stops in between.
- In range of a mob the bot stands completely still; it should always move a little (and sneak etc.).
- Crypt Ghouls are mostly one-hit kills; with the Cleave enchantment ghouls standing next to the hit one die too.
- Walking must fit the player's Speed and work with the Autostep Talisman.

## Root causes in the code (research agent, checked by the review)

1. `WalkModel` brake allowances are fixed (0.4 / 0.4 / 0.45 blocks, `WalkModel.kt:37-49`, `holds` `:224-249`) while
   the coast grows with speed (2.2·v, about 2.5 blocks at attribute 0.4); every cell step is its own leg; the planner
   (8 directions, no turn cost for a moving player, `RouteSearch.kt:685-705`) makes diagonal/straight zigzags; forward
   is gated every tick (`TravelExecutor.kt:764-779`).
2. A moving goal's replan drops the route and releases the keys (`TravelTrip.kt:230-239`, `stopRoute` `:609-622`):
   3–6 ticks and the sprint each time, every 12–20 ticks for a walking ghoul; every walk brakes into its last cell and
   `ROUTE_DONE` replans (`:502`); `lastRequestTick` survives `cancel` (`:249`, `:339-341`): up to 10 ticks standing after
   a kill, on top of the post-kill `reactionUntilMs` pause (`HideonleafVariation.decisionPauseMs`) spent in SEARCH with
   the keys released.
3. In range the bot ends the trip (`SpotFarmBot.kt:581`) and holds no key while attacking; the trip radius (2.4 feet to
   feet) and the attack range (3.0 eyes to box) disagree.
4. Direct chase (≤ 5 blocks) and planned trip flip every 4 ticks without hysteresis (`SpotFarmBot.kt:664-670`); beyond
   70° the chase presses nothing (`SpotFarmMovement.kt:86`); a 1-block rise fails the knee ray (`walkableLine`) and
   sends the chase to the planner; the chase jumps on `horizontalCollision` even when the talisman steps up.
5. Forward only below a 30°/50° yaw error (`TravelExecutor.kt:778`); the camera re-aims at each cell centre
   (`:746-748`): 2–4 ticks per 90° turn and visible yaw jerks.
6. Autostep: rises are offered only straight on, never diagonally (`RouteSearch.kt:675`, `autostepUp` `:712-717`);
   no step-up right after an etherwarp (`Autostep.plannedStepUp` `:60-63`).

Why the code is cautious: the Hideonleaf bot shares `WalkModel` and `RouteSearch` on Galatea (falls off shaft rims,
`docs/travel-planner.md:32-36, 150-160`); teleport clicks need the feet at rest on checked cells; the planner's
`turnHolds` / `comesToRest` / `coastHolds` / `cornerHolds` (`RouteSearch.kt:725-775`) check about one cell of coast;
`BenchWalkReplay` mirrors `WalkModel`. Hideonleaf drives `TravelExecutor` directly, not `TravelTrip`
(`HideonleafBot.kt:1809`).

## Defaults la confirmed with the plan

- Another slayer type's quest is active at the start: never cancel it; farm without the slayer logic and say so once.
- Boss chase: up to 64 blocks from the spot, teleports per "Teleport Shortcuts", then always back to the spot (also
  with "Return to Spot" off).
- Cleave kills count like any kill (decision 23).

## Design

### A. Fluid walk: a "follow" profile of the travel layer

- The profile lives on `TravelExecutor.Options` and `TravelPlanRequest`; `TravelTrip.Options` forwards it. The default
  is today's careful profile, so Hideonleaf plans and walks byte for byte as before (unit test on plans and
  `WalkModel.forward` decisions). Spot Farming uses the follow profile for all its trips.
- On the planner thread (it has the cells; `TravelPlan` carries only steps): string-pull the walk cells into long legs
  wherever the 0.6-wide body corridor stays on standable cells; check the coast cells out to the speed-scaled coast
  distance (walls hold the coast; mark harmful drops per decision 24); ship legs plus per-leg allowances in the plan.
  Planner turn cost for a moving player and diagonal step-ups with the talisman, follow profile only.
- Executor: look-ahead steering (pure pursuit, speed-scaled look-ahead) with the camera through `HumanRotation`, no
  per-cell re-aims, forward kept during turns below a wide angle, strafe to correct; allowances from the plan.
- Walks that end in a teleport keep today's rest rules (`HOLD_END`, end sneak).
- Moving goals: keep walking the old route while the new plan computes, splice at the current cell; no braking into
  the last cell while following a mob; reset `lastRequestTick` when a new trip starts.
- Chase vs. plan with hysteresis; the chase keeps forward plus strafe while turning, accepts a 1-block rise while the
  step height covers it and does not jump then (`Autostep.stepsUpNow`).
- No step-up planned within `Autostep.SETTLE_TICKS` after a sneak (extends the after-etherwarp rule).

### B. Fight movement (`SpotFarmBot`, `SpotFarmMovement`)

- In range the trip hands over smoothly (no key release at full speed).
- One-hit rule: keep walking the chain, hit as the crosshair passes the mob within reach, pre-turn once the hit is
  sent; a pending-hit list (entity id, time, entity actually under the crosshair) resolves kills and survivals within a
  ping-scaled window, so kills count after the bot has turned away and hits on another mob are not booked on the target;
  dropped clicks never count.
- Multi-hit rule: spacing controller (forward / backwards sneak / strafe).
- Opportunistic hits on a matching mob passing through reach use the same exclusions as the target choice (contested,
  blacklisted, outside the area, another player's boss or miniboss): the attack guard checks them.
- Every fight, dodge and patrol step outside a planned route is checked against `WorldSnapshot` (standable, no harmful
  drop, inside the area or the boss chase radius).

### C. Target choice (`SpotFarmTargeting`)

- Path times from the player's cell over the spot's standable cells: a new request kind of the planner thread that
  never displaces a route request (today's queue of one with `DiscardOldestPolicy`, `TravelPlanner.kt:209-211`, would
  drop it), with its own budget and expansion cap, skipped while a route request is pending, refreshed per scan
  interval; straight-line distance as fallback.
- Look-ahead chain of 2–3 candidates by total time, recomputed per scan, off the client thread; priority first.
- Cleave bonus for neighbours within the Cleave radius.

### D. One-hit detection per rule

Rolling window per rule from the pending-hit list: a rule turns multi-hit after k survivals of the first hit and back
after m clean one-hit kills. Reset on stop and world change.

### E. Cleave

Matching mobs that die within R blocks of our hit target within T ms count as kills (`KILL … (cleave)`); the scanner
keeps the last scan's positions to find them. Mobs within R of our hit are ours for T in `SpotFarmContest`, so cleaved
neighbours are not marked as contested.

### F. Patrol without targets

Bounded memory per spot of recent spawn points (first seen) and death points; patrol between them in the follow
profile; sneaks and strafes only while standing; replaces "Look Around" (decision 21); respects "Return to Spot",
breaks and the area.

### G. Revenant slayer

- Reuse and generalize the existing slayer code (`SlayerFeature`, `BlazeSlayerFeature.SPAWNED_BY_PATTERN`,
  `DeploybleFeature`): one shared quest-state and boss-owner tracker (scoreboard quest lines, chat for start, spawn,
  complete, fail and Auto-Slayer), no spotfarm-local parser.
- Own boss tracker: its own scan around the player every 4 ticks, independent of the spot's boxes; exempt from
  `inArea`, `LEAVE_GRACE_MS` and the chase margin; chase within 64 blocks of the spot; always back to the spot after.
  Never another player's boss or miniboss.
- Minibosses via synthetic rules during a quest (today `seen.rule == null` is ignored everywhere).
- T5: primed TNT near the player triggers a ground-checked dodge out of the blast radius.
- Weapons: the miniboss slot joins `SpotFarmWeapon.slots` (watched by the failsafe) and the Required Item logic; boss
  damage measured over a window of hits per weapon (nametag health is abbreviated; other players, crits and ferocity
  distort single hits).
- Restart: Auto-Slayer wait, then `/call maddox` and the menu clicks through a shared click helper taken from
  `ExperimentationTableFeature.clickSlot` (`GuiRecorder.noteAutomatedClick`, click gap); `BotScreenPolicy` accepts
  exactly the expected Maddox menus by state, title and time window; stop moving first; close the menu on abort.
- Lifecycle: a "boss alive or menu open" gate for breaks, wind-down, kill limit, max runtime and the crowd hop
  (decision 35); quest state survives lobby hops; reset of all new state (one-hit windows, pending hits, patrol memory,
  path-time cache, quest state, weapon measurement, restart phase) on start, stop, world change, warp and hop.
- Settings in the Spot Farming module, new tab "Slayer" in `settings/SkyBlockSettings.kt` (built at the end of the
  Combat tab instead: a fifth tab cut the tab labels short at GUI scale 2): Revenant on/off, tier for a fresh quest,
  miniboss weapon slot, minimum purse; "Patrol When Idle" replaces "Look Around". Shared settings in
  `BridgeConfig` with default, `copy()`, normalization, working copy, settings declaration and searchable descriptions
  together.
- `/xclipsen dev spotfarm status` gains one-hit state, chain and patrol; `/xclipsen dev spotfarm slayer status` shows
  quest state, own boss, minis, weapon measurement and restart phase.
- Stats: boss, miniboss and cleave kills in the existing tallies; quest costs in the profit HUD.

### H. Research (before the slayer part; can change decisions 27 and 32)

Exact Hypixel texts and layouts: scoreboard quest lines, chat messages (start, complete, fail, Auto-Slayer, boss
spawn), "Spawned by" nametag, `/call maddox` (needs an Abiphone with the Maddox contact? what answers: menu or chat
line?), Maddox's menu (titles, slots, tier items, confirm, cost), miniboss names and health, T5 TNT (entity, fuse,
radius). Sources: SkyHanni / Skyblocker source on `lab` (`/home/la/workspace/mods`), the existing slayer code here, the
Hypixel SkyBlock wiki.

### Docs to update

`docs/spot-farming.md` (decisions 16–38; rewrite decisions 5 and 7, the "only genuine inputs" paragraph, safety and
performance), `docs/bot-safety.md` (screen exemption), `docs/travel-planner.md` (follow profile),
`docs/developer-guide.md` where integration points change, `plan.md` status markers, README (settings, commands).

## Tests

- Unit: default-profile invariance (plans and `forward()` unchanged for Hideonleaf), string-pulling with the body
  corridor, coast cells and harmful drops, look-ahead point, route splice, chase/plan hysteresis, autostep in the chase
  and after a sneak, planner queue (path times never displace routes), pending hits and misattributed hits, one-hit
  detection, Cleave credit vs. `SpotFarmContest`, guard exclusions, chain order, patrol memory, slayer parsers, weapon
  measurement window, TNT dodge geometry, Maddox flow as a pure state machine, screen-policy exemption (wrong title,
  timeout), breaks and limits gated during the boss.
- Sim (netcup, Hub terrain): ghouls configurable as one-hit; Speed 0.4–0.5 with Autostep on and off; metrics kills/h,
  ticks between kills, forward-released-while-moving ticks, unplanned drops and off-path columns, falls; the 7 travel
  legs; a second simulated player (contest, foreign boss); Cleave; a simulated Revenant boss with "Spawned by",
  minibosses and T5 TNT; a fake Maddox menu. `BenchWalkReplay` gets a follow-profile entry with walls and drops, or the
  sim covers it (say which).
- Galatea Hideonleaf comparison right after part 1 (decision 25).
- Headless screenshots for the slayer settings and the renamed setting.
- In game: la tests every part from the `privat` channel (every `./gradlew jar` uploads there).

## Order

1. Profile plumbing on `TravelExecutor`/`TravelPlanRequest` with the invariance test, then the fluid walk (A) and the
   in-range handover (B), sims, Galatea comparison, privat build: la tests walking first. Research H runs in parallel.
2. One-hit fight, pending hits, target choice with path times, Cleave, patrol (B–F), sims, privat build.
3. Revenant slayer (G), sims, privat build.

## Status

### Part 1: fluid walk and in-range hand-over (2026-12-11)

- **Done (A):** the follow walk profile as designed (`docs/travel-planner.md`, "Walk profiles"): string-pulled legs
  with the body corridor, coast classification and brake marks on the planner thread, turn cost, diagonal step-ups
  and no step-up right after a sneak; pure-pursuit steering with `HumanRotation.follow` and `SteerKeys`; route splices
  for moving goals; no end brake while following a mob; the trip's request throttle reset per trip. The sims added a
  **descent guard**: at Speed 400 a run down a staircase flew over several steps and landed as one fall of 4 blocks.
- **Done (B, part 1 share):** chase/plan hysteresis (1 block), the chase keeps forward plus a strafe below 80° and walks
  a 1-block rise without jumping while the step height covers it; in range the trip hands its keys to the fight, which
  settles without letting go at full speed; the trip radius sits 0.2 inside the attack range; after a kill a reaction
  of 150–300 ms (scaled by Variation) while the bot keeps moving replaces the `reactionUntilMs` pause.
- **Tests:** `CarefulProfileGoldenTest` (14 plans and 5 walk-decision grids of the careful profile, fingerprinted
  before the change and unchanged after it), `FollowWalkTest` (string pull, corridor, walls and holes, coast
  classification, brake marks, diagonal step-ups follow-only, no step-up after a sneak, turn cost, steering keys, the
  descent guard), `SpotFarmMovementTest` (hysteresis, trip radius, closing in range, reaction bounds). The executor's
  look-ahead and the route splice need a client and are covered by the sims only; `BenchWalkReplay` got no follow
  entry, the sim covers the follow walk.

Sims on netcup with Speed 400 and the Autostep Talisman (`XCLIPSEN_SIM_AUTOSTEP=true`), careful baseline on `188ac5c`
against the follow profile on `58b6295`:

| Hub farm, 300 s from Golden Ghoul A | Careful (`base2-farm`) | Follow (`follow6-farm`) |
|---|---|---|
| Kills (per hour) | 72 (864) | 95 (1140) |
| Kill time p50 | 2362 ms | 1983 ms |
| Forward released while moving | 1217 of 2009 ticks (60.6 %) | 432 of 1332 ticks (32.4 %) |
| Brakes (forward let go above 0.3 b/t) | 386 | 124 |
| Off-path columns / unplanned drops / falls | 1 / 3 / 2 | 0 / 0 / 0 |
| Client tick p50 / p99 | 2.5 / 6.6 ms | 2.6 / 6.6 ms |

The farm counts include the fight's moves in range (the walk metrics sample every tick the bot holds the inputs).
Hub travel legs: the walking legs take 37 % fewer ticks, falls 2 → 0, released 52.4 % → 14.2 % (table in `docs/travel-planner.md`, "Follow
walk profile").

Galatea Hideonleaf comparison (decision 25), 1200 s each with the same settings, `gal-careful` (careful, `d6b8c5e`; the
careful path is the same on `58b6295`) against `gal-follow6` (follow through the dev-only
`HideonleafMacroOptions.devWalkProfile`, `XCLIPSEN_SIM_WALK_PROFILE=follow`, `58b6295`):

| Galatea, 1200 s | Careful | Follow |
|---|---|---|
| Kills (per hour) | 101 (284.3) | 105 (297.0) |
| Lost fights / failed teleports | 0 / 2 | 0 / 1 |
| Falls (bot / sim counter) | 0 / 0 | 1 / 2 |
| Forward released while moving | 80.9 % | 63.9 % |
| Client tick p50 / p99 | 2.6 / 8.3 ms | 2.5 / 6.3 ms |

**Decision: Hideonleaf keeps the careful profile.** The follow run made more kills per hour but fell once: a walk of
seven cells right after an etherwarp landing handed its last cells to the careful rules at 0.52 blocks per tick
(`WALK careful end from cell 5/7`), overshot cell 5 into the column -579,21 beside the path (`WALK off path`) and fell
4 blocks there (`FALL start in WALK` at t=908). The descent guard predicts flights only over the walk's own cells, so
an overshoot off the path at that speed is not covered. `devWalkProfile` stays at its careful default.

Open: a follow walk that reaches its careful end at about 0.5 blocks per tick can overshoot sideways off the path
(the Galatea fall above); everything in game on Hypixel (real latency, the real Autostep
Talisman, ghouls that walk), which la tests from the `privat` channel. Three non-JFR Hub travel runs during the work had 30 to 41 client ticks over 50 ms that the final
run and the JFR runs did not show.

### Part 2: one-hit farming (2026-12-11)

- **Leftovers of part 1:** a follow walk that would reach its careful end faster than 0.3 blocks per tick lets go of
  forward before it (`FollowSteer.end`, log `WALK slowing for the careful end`), so the careful rules take over at a
  speed they can stop from (the Galatea overshoot). The executor's follow steering and the moving-goal splice are
  unit-tested (`FollowSteerTest`).
- **Done (D, B, decisions 16–20):** `SpotFarmPendingHits` books every click on the mob the attack guard found under the
  fresh crosshair, drops clicks that never went out and answers kills and survivals within a hit window of 150 ms plus
  twice the ping and twice the frame time (250–1500 ms); kill credit, the hop backoff reset, the kill limit, the stats
  and the patrol's death points follow it. `SpotFarmOneHit` turns a rule multi-hit after 2 survivals of a first hit
  among its last 6 first hits and back after 3 one-hit kills in a row. One-hit fight: the run goes on, the first hit goes
  out as soon as the crosshair is on the mob, the camera turns to the next mob once the hit is out, a survivor becomes a
  candidate again. Multi-hit fight: `SpotFarmSpacing` keeps 2.1–2.55 blocks at reach 3 (walks in and sneaks back
  straight, strafes sneaking, never stands), every step off a route checked on the snapshot; a left click waits for
  the crosshair on the target, a crosshair falling short walks the spacing in, a one-hit mob in the way is hit. Passing hits on matching one-hit mobs under the crosshair use the target choice's exclusions
  (`SpotFarmGuard`).
- **Done (C, decision 22):** path-time requests (`SpotFarmPathTimes`, `PathTimes`) run on the planner thread through
  `PlannerQueue` (one route slot, one path-time slot; a path-time request waits while a route waits or runs and never
  displaces one), with a 15 ms budget and 4000 expansions, once per scan; `SpotFarmChain` orders the next 3 candidates
  by walk plus turn time, priority first; the straight line stands in without a fresh result.
- **Done (E, F, decisions 21, 23):** `SpotFarmCleave` gives a bonus for matching neighbours within 3.3 blocks and books
  a matching mob that vanishes within 4.5 blocks of our hit target while its zone lasts as our kill (`KILL … (cleave)`);
  the contest tracker never marks it contested meanwhile. `SpotFarmPatrol` keeps up to 24 spawn and death points per
  spot (8 spots) and the bot walks between them with the follow profile, fidgets only while standing and glances
  around; "Look Around" became "Patrol When Idle" (`spotFarmLookAround` is read as an alternate name).
- **Diagnostics:** `/xclipsen dev spotfarm status` prints a `spotfarm fight` line: one-hit state per rule, the chain,
  the pending hits, the hit window, Cleave zones, the patrol target, path-time results and the planner queue counts.
- **Tests:** `SpotFarmHitsTest` (pending hits incl. misattributed, dropped and unseen clicks, one-hit detection, Cleave
  credit and contest), `SpotFarmFightTest` (guard exclusions, chain order, path times around a wall, spacing keys and
  ground checks, patrol memory), `PlannerQueueTest`, `PathTimesTest`, `FollowSteerTest`, `SpotFarmPatrolMigrationTest`
  (old configs keep their Look Around choice), new cases in `SpotFarmTargetingTest`.

Sims on netcup with Speed 400, the Autostep Talisman and one-hit Crypt Ghouls (`cryptGhoulHits: 1`; Golden Ghouls
stay at 12 hits), 300 s from Golden Ghoul A. Before: `39a3292` (end of part 1), two runs; after: `4887850`.

| Hub farm, 300 s | Before (`base-onehit` / `base2-onehit`) | After (`after8-onehit`) |
|---|---|---|
| Kills (per hour) | 155 (1860) / 139 (1668) | 197 (2364) |
| Golden Ghouls killed of spawned, mean life | 9 of 9, 232 ticks / 8 of 8, 272 ticks | 9 of 10, 271 ticks |
| Time between kills | 1.9 / 2.2 s mean | 1.5 s mean, p50 1174 ms |
| Forward released while moving | 989 of 2614 (37.8 %) / 925 of 2766 (33.4 %) | 1997 of 4794 (41.7 %) |
| Brakes | 250 / 238 | 389 |
| Off-path columns / unplanned drops / falls | 1 / 4 / 0, 2 / 5 / 0 | 1 / 7 / 0 |
| Client tick p50 / p99 | 2.9 / 7.6 ms, 2.8 / 16.9 ms | 3.0 / 7.7 ms |
| Path-time requests / results / skipped behind a route | – | 1488 / 1487 / 12 |
| Route requests displaced or superseded | 0 | 0 |

The after run moves almost all the time (4794 moving ticks against about 2700): the fight's spacing and strafes count
as moving ticks, and the sneaking strafe holds no forward, so "released" and the brakes are not comparable one to one.
The Crypt Ghoul rule stayed one-hit throughout (188 one-hit kills, 188 pre-turns); the Golden Ghoul rule turned
multi-hit after its first survivals. With `cleaveRadius: 3.5` (`after8-cleave`): 182 kills (2184/h), 26 of them Cleave
kills credited to our hits, 9 of 9 Golden Ghouls, 0 falls; the sim counted 183 player kills, so no foreign death was
booked as ours.

Hub travel legs on `bb2c697` (the travel layer is unchanged since) against part 1's `follow6-travel`: 14/14 arrived,
0 falls, walking legs 3542 ticks (3922), forward released 14.6 % (14.2 %), 191 brakes (186), 0 off-path columns,
12 unplanned drops (11), client tick p50 2.8 ms, p99 9.7 ms (2.7 / 8.3), 2 ticks over 50 ms (0). The teleport legs took
1305 ticks (1152); all of it is leg 1, spawn to the crypt entrance, at 360 ticks with 15 teleports against 195 (the
other six: 945 against 957).

What the sims changed on the way:

- At 1–2 fps (the machine under another job's load) death notices came after the ping-only hit window, and the Crypt
  Ghoul rule turned multi-hit: the window now adds twice the frame time.
- A spacing band at 2.45–2.9 blocks missed most clicks; the band moved to 2.1–2.55 and a left click waits for the
  crosshair on the target. Then Crypt Ghouls beside a Golden Ghoul held the crosshair (it was dropped and
  blacklisted): a one-hit mob in the way is hit in passing. Then the crosshair fell short of the box at the band's
  distance: a crosshair on nothing walks the spacing in and no longer counts as a dropped click. Then the fight was
  mostly not aimed (`multiHitTicks`: 1408 ticks not aimed against 605 on target): a walking strafe at 2.3 blocks turns
  the mob's bearing faster than the camera follows, so the spacing walks in and backs off straight and strafes
  sneaking (51 not aimed against 822 on target; Golden Ghoul life 632 → 282 ticks).
- A one-hit fight that took a hand-over at 0.37 b/t next to a drop fell 4 blocks: a settling run whose coast would
  leave the ground sneaks at the edge (`SETTLE sneaking at an edge`, 12 and 14 times in the last runs).

Fixed before part 3 (step 0, commit `e536de1`): two runs (`after4-*`) fell 4.8 and 6.6 blocks walking down from the
ledge at Crypt Ghoul `crypt-t1` (y 53). The follow plan dropped 2–3 blocks onto a one-wide post and on below it; at
Speed 400 even a walking start from the edge flies about two blocks while it falls two, so the run passed the post.
The follow planner now offers a walk drop only when every column its flight can reach (two cells on, beside a
diagonal) catches it within 3 blocks of the take-off's feet (slabs count) or a wall stops it, and a nearly standing run
whose sprinting start would fly over a landing starts walking (or holds and replans). The careful profile is
unchanged (golden test). Sim results: the new ledge legs 8–13 (three runs each, walking, Autostep on) went from 6
falls to 18 of 18 arrived, 745 ticks, no fall, no stall; the 14 Hub travel trips (`hub-travel-fix`) all arrive with no
fall (7 walk stalls, most on leg 14 from the south edge up to the mountain top, 951 ticks; no baseline to compare);
the farm run `hub-farm-fix` (300 s, Autostep): 100 kills (1200/h), the first after 4 s, no fall, 3 unplanned drops,
nothing off the path, tick p50 2.8 ms, p99 8.0 ms.

Open: the simulated second player who fights mobs (contest) was not built: the sim has no fake connection for another
player. Everything in game on Hypixel (real latency, real Cleave, ghouls that walk, the hit window at real frame rates),
which la tests from the `privat` channel.

### Part 3: Revenant slayer (2026-12-11)

- **Done (G, decisions 26–35, 38):** as described in [spot-farming.md](spot-farming.md#revenant-slayer-decisions-2635-38).
  Shared pieces in `slayer/`: `SlayerTexts` (sidebar and chat parsers, owner tag, Revenant names, Maddox texts),
  `SlayerQuestTracker` (one quest state for every slayer type, one end per quest), `OwnBossMemory` and
  `SlayerOwnerTag` (also `BlazeSlayerFeature` now, decision 38), `RevenantAttribution` and `RevenantTracker` (own scan,
  boss and miniboss ownership, TNT marks from client block changes, `Boom!`), `MaddoxFlow` (the restart as a pure state
  machine). In `spotfarm/`: `SpotFarmSlayer` (synthetic rules through the scanner's new override, the restart's
  commands, link and clicks, costs, status), `SpotFarmSlayerFight` (boss weapon window, TNT and Thermonuclear escape,
  the decision-35 gate). `automation/MenuClicks` is the click helper the Experimentation Table now shares.
  `BotScreenPolicy.stopCause` takes `expectedMenu`. The profit HUD shows a Costs row.
- **Diagnostics:** `/xclipsen dev spotfarm slayer status`; `[SpotFarm] SLAYER …` log lines.
- **Tests:** `SlayerTextsTest`, `RevenantAttributionTest` (with the boss memory), `SlayerQuestStateTest`,
  `MaddoxFlowTest`, `ThermonuclearBlastTest`, `SpotFarmSlayerFightTest` (weapon window, TNT and flee geometry, the
  circle ahead, gate, multi-hit slayer rules, watched slots), new cases in `BotScreenPolicyTest`, `SpotFarmConfigTest`,
  `SpotFarmSettingsTest`, `TravelTripTest` and `ProfitTallyTest`. All 1161 unit tests green.
- **Simulation** (`SlayerSimulation`, [simulation.md](simulation.md#revenant-slayer); hub, Autostep, 300 s each):

  | Run | Setup | Quests | Bosses killed | Minis killed | TNT hits | Thermonuclear hits | Other player's mobs hit |
  |---|---|---|---|---|---|---|---|
  | `slayer-t1` | T1, Maddox | 9 | 8 of 9 | – | – | – | 3 (sweeps, see below) |
  | `slayer-t5` | T5, Maddox (`/call maddox` unanswered) | 3 | 2 of 3 | 1 of 1 | 45 of 64 | 2 of 9 | 0 |
  | `slayer-t5b` | same, after the first fixes | 4 | 3 of 3 | 2 of 3 | 34 of 65 | 0 of 9 | 29 |
  | `slayer-t5c` | same, after the second fixes | 3 | 2 of 3 | 1 of 1 | 9 of 53 | 0 of 7 | 0 |
  | `slayer-t3b` | T3, Auto-Slayer, minis 50 % | 10 | 9 of 9 | 9 of 10 | – | – | 0 |

  In every run: 0 failed quests, 0 wrong menu clicks, 0 falls, client tick p99 10.0–11.2 ms. The `/call slayer`
  fallback took over when `/call maddox` stayed unanswered and was remembered. The costs booked equal the coins the sim
  took (`slayer-t3b`: 10 × 20,000, 9 of them Auto-Slayer bank payments). Found and fixed on the way:
  - The other player's mobs took hits in `slayer-t1`: vanilla's sweep of the iron farm sword (Hypixel has none). The
    sim now ignores sweeps on slayer mobs and counts them apart (`sweep hits ignored`).
  - TNT: the escape looked only 3.2 blocks for a clear point, too short from the centre of a radius-3 circle under the
    feet (now 6.4). After the escape the approach walked straight back onto the circle (the boss stood on it): clear
    of it, the spacing takes no step onto it and the approach waits at its edge. A circle counts up to two blocks
    below the feet.
  - Thermonuclear: where no key led away (crypt walls) the approach walked back toward the boss; a blocked flight now
    walks to a standable cell 10.5 blocks away and waits there. The blast stayed pending 6.5 s after its stand was
    last seen; now 6.5 s from its first sighting.
  - A foreign miniboss spawned 12 blocks away in the same second as the own one: one `SLAYER MINIBOSS!` line claimed
    both (29 hits). A line now claims one mini, the nearest.
  - The restart at the run's start interrupts the trip to the spot and went on in SEARCH (a ghoul 100 blocks away
    chased for 72 s); it now goes on with the trip.
  - Travel: a walking guide to a wide goal (the spot, radius 25) was dropped and planned again every tick, because its
    end lay more than 4 blocks from the goal; the trip gave up after 15 s. It is now kept while its goal stays.
  - The remaining TNT hits: where Thermonuclear wins (no escape into the blast) and outside the crypt where every step
    off the circle was refused as unsafe. The real circle comes every second, the sim's every 3 s.
- **Screenshots:** `config-spotfarm` with the slayer on. A fifth tab "Slayer" cut "Farming" and "Behaviour" short at
  GUI scale 2, so the four slayer options close the Combat tab instead.
- **Not covered by the sim:** the real texts, menus and timings where the research is uncertain (listed in
  [spot-farming.md](spot-farming.md#revenant-slayer-decisions-2635-38)), Slam Dunk and the bosses' damage, the TNT's
  real fuse, radius and blocks, the real owner of a miniboss, other players hitting the own boss.

