# Spot Farming: fluid walking, one-hits and the Revenant slayer

The agreed plan of 2026-12-11 (grilling session with la, checked against the code by a review agent). Its decisions
are 16–37 in [spot-farming.md](spot-farming.md#decisions); this page holds the findings, the design, the tests and the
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
- Settings in the Spot Farming module, new tab "Slayer" in `settings/SkyBlockSettings.kt`: Revenant on/off, tier for a
  fresh quest, miniboss weapon slot, minimum purse; "Patrol When Idle" replaces "Look Around". Shared settings in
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

`docs/spot-farming.md` (decisions 16–37; rewrite decisions 5 and 7, the "only genuine inputs" paragraph, safety and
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
- Headless screenshots for the Slayer tab and the renamed setting.
- In game: la tests every part from the `privat` channel (every `./gradlew jar` uploads there).

## Order

1. Profile plumbing on `TravelExecutor`/`TravelPlanRequest` with the invariance test, then the fluid walk (A) and the
   in-range handover (B), sims, Galatea comparison, privat build: la tests walking first. Research H runs in parallel.
2. One-hit fight, pending hits, target choice with path times, Cleave, patrol (B–F), sims, privat build.
3. Revenant slayer (G), sims, privat build.
