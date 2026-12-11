# Spot Farming

A bot mode that farms chosen mobs in a chosen area: it travels to the area (walking, etherwarp, instant
transmission), picks the best matching mob there, gets into reach, kills it with the configured item and repeats.
This page is the agreed plan (decisions with la on 2026-12-08, 16–38 on 2026-12-11), the design and the contracts
between its parts. Fluid walking, one-hit farming and the Revenant slayer (decisions 16–38) are planned in
[spot-farming-one-hit.md](spot-farming-one-hit.md). It
grows with the implementation; nothing here is final until la has tested it in game.

## Decisions

| # | Topic | Decision |
|---|---|---|
| 1 | Islands | Every SkyBlock island. A spot belongs to the island it was set on; the bot only farms there (plus the testmod's dev world). |
| 2 | Mob list | Own farm list (name/nametag, entity type, armor, priority), matched with the same detection code as Custom ESP, plus "Import from Custom ESP" to turn an ESP rule into a farm rule. |
| 3 | Spots | A spot is a named area of one or more boxes (two corners each); the bot farms in their union. Several spots per island, one active per island. Corners are picked in a freecam editor (freecam only there, no general freecam feature); fallback commands `pos1`/`pos2`. |
| 4 | Weapon | One global hotbar slot and click mode (left-click melee or right-click ability), optionally overridden per mob rule; optional required item name or id in the slot. |
| 5 | Combat | 8–12 CPS by default (configurable). The current kill is finished first; priority only picks the next target. Mobs another player is fighting are left alone. For one-hit rules decision 19 replaces the CPS and the finish-first rule. |
| 6 | Movement | The pathfinder shared with the Hideonleaf macro (walking, etherwarp, AOTV); teleports also inside the area when faster, can be turned off. Auto warp to the spot's island (option, on). Lobby hop when the area stays crowded (option, off; e.g. 3+ players for 2 min). |
| 7 | Empty area | Wait in the area and look around naturally, no time limit. Replaced by the patrol of decision 21. |
| 8 | Safety | Failsafe = stop + alarm sound (server teleport, forced rotation, item gone, death), like the Hideonleaf macro. Random pauses on by default: every 20–40 min for 1–3 min. |
| 9 | HUD and stats | Kills (total, per mob, per hour), coins from the purse, drops valued with Bazaar/AH prices (Instant Sell by default, Sell Offer option). Kept per session, per spot and lifetime, per Minecraft account. |
| 10 | Settings | Own module in the ClickGUI (category SkyBlock); its values are separate from the Hideonleaf macro, the code underneath is shared. |
| 11 | Reuse | The Hideonleaf macro's pathfinder, failsafes, warp/lobby hop, price refresher and profit tracker are generalized and shared instead of copied. |
| 12 | Tests | Unit tests (matching, target choice, slot/item, click timing, stats); simulation in the Hub with Crypt and Golden Ghouls and pathfinder legs across the island; then a build in the `privat` channel. |
| 13 | Preset | A test template "Hub Crypt": the spot below plus the Ghoul mob list, created by a button/command and freely editable afterwards. |
| 14 | AOTV shortcuts | With an AOTV/AOTE in the hotbar the bot teleports wherever it saves time: instant transmission, and etherwarp when merged, on the way to the spot, to far targets inside the area and between its levels (option "Teleport Shortcuts", on; inside the area only beyond a minimum distance, default 10 blocks; mana reserve option for ability weapons). The planner decides by time; without an AOTV the bot walks. |
| 15 | Performance | No noticeable FPS cost and no periodic frame-time spikes; see [Performance](#performance). |
| 16 | Weapon style | The main case is a melee (left-click) weapon that kills a mob with one hit. |
| 17 | One-hit detection | Automatic per mob rule, no setting: start in one-hit behaviour; a rule whose mobs repeatedly survive the first hit (e.g. Golden Ghoul) is fought to the death as a multi-hit rule. |
| 18 | Timing | Like a good player: the camera turns to the next mob while the hit lands, a short jittered reaction (about 150–300 ms) while moving, which replaces today's post-kill decision pause; turns through `HumanRotation`; Variation, breaks and look speed stay. |
| 19 | One-hit fight | Hit while walking past, never stop; turn to the next mob at once; a follow-up hit only when the mob survived. Supersedes decision 5's "finish the current kill" and the CPS for one-hit rules (one click, then the death check); CPS stays for multi-hit rules. |
| 20 | Multi-hit fight | Spacing at the reach edge (about 2.5–3 blocks): sneak backwards when the mob comes closer, step forward when it is out of reach, a little strafing. Automatic for every multi-hit mob (Golden Ghoul, minibosses, the boss). |
| 21 | No target | Patrol the spot: walk to points where mobs recently spawned or died, sneak in short pauses (never while walking: sneaking turns the Autostep Talisman off), strafe briefly, look around; never stand still for long. The setting "Look Around" becomes "Patrol When Idle" (on by default; off = stand and wait). |
| 22 | Target choice | Real path time (walking and turning, walls and levels) plus a look-ahead chain over the next 2–3 mobs; priority still comes first. |
| 23 | Cleave | A bonus for mobs with matching mobs close beside them; matching mobs that die near the hit target shortly after our hit count as our kills (stats, kills per hour, kill limit). |
| 24 | Edges | Walk fluidly and cut corners; brake only before a harmful drop: a fall of more than 3 blocks, lava or void. Stepping down is fine. |
| 25 | Hideonleaf | The fluid walk is a profile of the shared travel layer. Hideonleaf gets it only if the Galatea sim keeps 0 falls and at least the same kills per hour; until then it keeps the careful profile unchanged. |
| 26 | Slayer scope | Zombie slayer (Revenant Horror) only, tiers T1–T5 including dodging the T5 (Atoned Horror) TNT. Islands: wherever the active spot is; tuned and simulated in the Hub. Other slayers are out of scope. |
| 27 | Quest restart | After the boss dies, wait a few seconds for Auto-Slayer's restart. Without it, send `/call maddox`, then pick Revenant and the tier in Maddox's menu and confirm. When the call fails, farm on and say so once. |
| 28 | Quest tier | The tier of the quest that just ended (from the scoreboard); no quest at the start: start one with the configured tier. |
| 29 | Minibosses | During a quest, Revenant minibosses get a high priority without an own rule and are fought with spacing; the own boss always comes first. |
| 30 | Low health | No protection (decision 8 holds); a death triggers the normal failsafe. |
| 31 | Weapons | New setting "Miniboss Weapon" (hotbar slot, la's combat-XP weapon), used automatically for minibosses when it holds an item. Boss: the bot measures the damage of the normal and the miniboss weapon over a window of hits (boss nametag health) and keeps the stronger one. |
| 32 | Menu clicks | Exception to "only genuine inputs", only for Maddox: the `[OPEN MENU]` chat link of the `/call maddox` answer and Maddox's menus (`Slayer`, `Revenant Horror`, `Confirm`); clicks with human gaps, only within a short window after the bot's own `/call maddox`, only on the expected menu titles and on items verified by name and lore; any other screen or a timeout is still a failsafe; documented in `docs/spot-farming.md` and `docs/bot-safety.md`. |
| 33 | Quest cost | New setting "Minimum Purse": below it no quest is started (farm on without); quest costs are booked in the profit HUD. |
| 34 | Quest failure | Restart once; two failed quests in a row stop the bot with the alarm. |
| 35 | Boss priority | While the own boss lives or the bot drives Maddox's menu, breaks, max runtime, kill limit and the crowd lobby hop wait; Stop on Nearby Player and every failsafe act at once. |
| 36 | PR | Everything goes into PR #34 (la's explicit choice). |
| 37 | Sim terrain | `data/hub-region` and `data/galatea-region` are on netcup (copied from ionos on 2026-12-11, SHA-256 checked). |
| 38 | Blaze slayer | The shared boss-owner tracker of the Revenant part also serves `BlazeSlayerFeature`, with Hypixel's `<name>'s SLAYER BOSS` owner nametag (since 2026-10; the old `Spawned by:` pattern no longer matches). |

Only genuine inputs: key presses through the existing KeyMapping overrides (`AutomationInput`, the movement input of the
travel layer) and the camera through `HumanRotation`; no extra or unusual packets. The one exception (decision 32): the Revenant quest
restart clicks the `[OPEN MENU]` chat link and Maddox's menus after the bot's own `/call maddox`, only there, with human
gaps and verified items. The farm bot never runs together
with the Hideonleaf bot.

## Parts

| Part | Package / files | What |
|---|---|---|
| Travel layer | `automation/travel` | The pathfinder extracted from the Hideonleaf bot: planner (A* over standing cells with walk, etherwarp and instant-transmission edges, `docs/travel-planner.md`) and the executor that runs a plan tick by tick, plus input ownership for the mixins. Used by both bots. |
| Safety and island travel | `automation/safety`, `automation/island` | The Hideonleaf bot's failsafe, alarm, screen policy, max runtime, warps and lobby hops, generalized ([bot-safety.md](bot-safety.md)). Used by both bots; see [Safety and island travel](#safety-and-island-travel) for the farm bot's settings. |
| Spot Farming | `spotfarm` | Mob rules and matching, spots, target choice, the bot's state machine, the rule and spot editor (`SpotFarmScreen`, a Nebula sub-screen), HUD, commands. The module's options are declared in `settings/SkyBlockSettings.kt`. |
| Freecam picker | `freecam` | Client-only freecam that picks the two corners of a box; the player stays where it is ([freecam-picker.md](freecam-picker.md)). |
| Loot and profit | `loot` | Coins from the purse, drops (RARE DROP, sacks, inventory), shared Bazaar/AH prices, tallies per session / spot / lifetime, generalized from the Hideonleaf profit tracker (PR #30) ([loot-tracking.md](loot-tracking.md)). |
| Simulation | `src/testmod` | The Hub as a second test world (from la's Bobby cache), simulated Crypt and Golden Ghouls with Hypixel nametags and armor, a purse in the sidebar, unattended farm and travel runs ([simulation.md](simulation.md)). |

## Mob detection

Hypixel shows a SkyBlock mob's name on a separate invisible armor stand above the mob, e.g.
`[Lv30] Crypt Ghoul 2,000/2,000❤` or `[Lv60] Golden Ghoul 45k/45k❤`. A mob rule matches on any combination of:

- **Name**: the associated nametag (label association shared with Custom ESP), formatting codes, level prefix,
  mob-type symbols and health suffix stripped; contains / exact / starts with, case-insensitive.
- **Look**: the entity type id (`minecraft:zombie`); blank matches any living mob (never players, NPCs or armor stands).
- **Armor**: the worn armor's material (leather, chainmail, iron, golden, diamond, netherite), "none", or an item id
  part, with a minimum number of matching pieces.

Each rule has a priority and an optional weapon override. Ghoul preset: Golden Ghoul (zombie, golden armor, higher
priority) and Crypt Ghoul (zombie, chainmail armor).

## Test template "Hub Crypt"

The Graveyard crypts are one connected tunnel system under the Graveyard (3186 standable cells in the Bobby terrain,
x -158..-44, y 39..60, z -149..-74). Both Golden Ghoul spawns (SkyHanni: (-99, 39, -86) and (-128, 42, -138)) lie in its
lower chambers. The template spot (island Hub) has three boxes (block corners, inclusive):

| Box | Corner 1 | Corner 2 | Covers |
|---|---|---|---|
| Crypt east | -120, 39, -100 | -78, 48, -74 | lower chamber around the Golden Ghoul spawn (-99, 39, -86) |
| Crypt west | -138, 42, -149 | -107, 48, -119 | lower chamber around the Golden Ghoul spawn (-128, 42, -138) |
| Crypt tunnels | -138, 47, -135 | -50, 56, -86 | the tunnels between them (feet at y 47..54) |

## Fight and idle time (decisions 16–23)

As built in part 2 of [spot-farming-one-hit.md](spot-farming-one-hit.md); everything here waits for la's test in game.

- **Pending hits** (`SpotFarmPendingHits`): every click goes into a list until the server has answered it. The attack
  guard records, on the fresh crosshair when the click is sent, the mob actually under it (it may be another matching
  mob than the target) or that the click was dropped (no packet). A mob with a sent hit that dies within the hit window
  (150 ms plus twice the ping and twice the frame time, as packets are read once per frame; 250–1500 ms) of our first
  hit is a one-hit kill; one that outlives the window survived; one that dies up to 3 s after our latest hit is still
  ours. Kill credit, the hop backoff reset, the kill limit, the
  stats and the patrol's death points all follow these answers, so a kill counts after the bot has turned away, a hit
  that landed on another mob is that mob's, and a dropped click counts for nothing.
- **One-hit detection** (`SpotFarmOneHit`, no setting): every rule starts as one-hit. Two first hits that the mobs
  survived among the rule's last six turn it multi-hit; three one-hit kills in a row turn it back. Reset on stop and
  world change. `[SpotFarm] RULE <label> fought as one-hit|multi-hit now (…)` logs each change.
- **One-hit fight**: in reach the run keeps going (forward stays down while the coast still ends short of the mob), the
  first click goes out as soon as the crosshair is on the mob, and once the guard has sent it the bot chooses the next
  mob at once (pre-turn) while the answer is pending. A mob with a pending hit is not chosen again; a survivor becomes a
  candidate again when its window ran out (the follow-up hit). The CPS applies to multi-hit rules only.
- **Passing hits**: a matching one-hit mob under the crosshair within reach that is not the target gets a click with the
  weapon in hand (at most one per 150 ms); the guard applies the target choice's exclusions to every mob other than the
  target (`SpotFarmGuard`: blacklisted, contested with Skip Contested Mobs, outside the area).
- **Multi-hit fight** (`SpotFarmSpacing`): the mob is kept near the reach edge, between the reach minus 0.9 and minus
  0.45 blocks from the eyes to its box (2.1–2.55 at reach 3; a band at 2.45–2.9 missed most clicks in the sim, the
  crosshair's ray meets the box farther away): straight forward when it is farther, straight back and sneaking when it
  comes closer, a sneaking strafe in between with the side changing every 8–20 ticks (a walking strafe turned the
  mob's bearing faster than the camera follows; the sim's fight was then mostly not aimed). A left click goes out only
  while the crosshair is on the target; a matching one-hit mob in the way is hit in passing, a crosshair on nothing
  while aimed at the target counts it out of reach (the spacing walks in), and only a block or a mob it may not hit
  counts the held-back click as dropped (on nothing after 3 s). Every step is checked against the world snapshot first:
  a standable cell at the feet's level or one lower, room for the head, inside the area (0.5 blocks of slack), and a
  rise only while the step height walks it up unsneaked. Sneaking turns the Autostep Talisman off: no step-up is
  planned or chased within `Autostep.SETTLE_TICKS` after a sneak.
- **Target choice** (`SpotFarmTargeting`, `SpotFarmPathTimes`, `SpotFarmChain`): once per scan interval a path-time
  request on the travel planner's thread floods the standable cells of the area (the boxes plus 4 blocks) from the
  player's feet and from the best four candidates (4000 cells per flood, 15 ms per request). The queue never lets it
  displace a route request: it is skipped while one waits or runs, and a newer one only replaces a waiting path-time
  request (`PlannerQueue`). A candidate's score uses its walking time to reach instead of the straight distance, and
  the look-ahead chain orders the next three of the best five by walking plus turning time (`TravelTiming.turnTicks`),
  priority first; its first mob is taken while it is eligible and of the top priority. Without a fresh result (three
  scan intervals) the straight line decides as before.
- **Cleave** (`SpotFarmCleave`): a candidate gets 1.5 blocks of bonus per matching mob within 3.3 blocks (at most
  three). Each sent hit opens a zone of 4.5 blocks around the mob it landed on for the hit window plus 400 ms: a
  matching mob that the scanner saw there at its last scan and that is now dead or gone counts as our kill
  (`KILL … (cleave)`), and mobs inside a zone give `SpotFarmContest` no evidence, so a cleaved neighbour is never
  marked contested. Without Cleave a neighbour dying in that window by someone else's hit would be counted too.
- **Patrol When Idle** (`SpotFarmPatrol`, on by default; off stands and waits): the bot remembers per spot (8 spots,
  24 points each, for the session) where matching mobs were first seen inside the area and where they died. After
  1.5–3 s without a target it walks to one of these points at least 4 blocks away (recent and busy points weigh
  more; the follow profile, no teleports, braking into the point), stands 2–5 s there looking around, and now and
  then sneaks or strafes for a few ticks while standing (a strafe only where the step is safe). A target found on the
  way takes the run over. Return to Spot, breaks, warps and hops end a patrol walk.

## Revenant slayer (decisions 26–35, 38)

As built in part 3 of [spot-farming-one-hit.md](spot-farming-one-hit.md); everything here waits for la's test in game.
The Hypixel texts come from the research notes (SkyHanni, Skyblocker, NoFrills and other mods, the wiki); the ones
marked uncertain there are listed at the end of this section.

- **Quest state** (`slayer/SlayerQuest.kt`, `SlayerTexts.kt`): one shared tracker for every slayer type reads the
  sidebar every 10 ticks on SkyBlock (`Slayer Quest`, the boss line with its numeral, `(x/y) Combat XP`, `Slay the
  boss!`, `Boss slain!`; the order of the lines does not matter) and the chat (start, objective, boss and miniboss
  spawn, complete, slain with its `» Talk to Maddox …` line, failed, cancelled, Auto-Slayer's bank payment). A quest
  ends once: a second end line of the same quest (the claim's `SLAYER QUEST COMPLETE!`, a paired line) does not count
  until a new start line or a grinding or boss block on the board. The state survives lobby hops and world changes;
  the quest is the server's.
- **Owner** (`SlayerOwnerTag`, decision 38): Hypixel's `<name>'s SLAYER BOSS` stand (`<name>' SLAYER BOSS` for names
  ending in s; the old `Spawned by: <name>` still matches), anchored, compared with the account name; never a name
  merely contained in a line. `OwnBossMemory` keeps the boss's UUID and position for 20 s when the stand flickers.
  `BlazeSlayerFeature` uses the same two pieces instead of its own pattern.
- **Boss and minibosses** (`slayer/RevenantTracker.kt`, `RevenantAttribution.kt`): an own scan every 4 ticks in 32
  blocks around the player (16 up and down), independent of the spot's boxes, with the nametag pairing shared with the
  scanner. A boss is the player's by its owner stand (paired, or a stand within 1 block sideways and 0–3.5 above its
  feet) or by the memory. A miniboss (no owner stand on Hypixel) is the player's when it is first seen within 15
  blocks during the player's quest and within 3 s of the own `SLAYER MINIBOSS!` line; one line claims one mini, the
  one first seen nearest (another player's mini may spawn close by in the same second). Anything undecided counts as
  another player's. Decisions stick per entity. Other players' slayer mobs are excluded from every rule (`another
  player's slayer mob` in the target's why).
- **Fight** (`spotfarm/SpotFarmSlayer.kt`, `SpotFarmSlayerFight.kt`): two synthetic rules through the scanner's
  override, "Revenant Horror" (priority 30) and "Revenant Miniboss" (priority 20), fought multi-hit with the spacing
  (the strafe keeps the bot moving against Slam Dunk). The own boss takes over any other target at once. Slayer mobs
  are chased outside the area up to 64 blocks from the spot (no leave grace, no contest); the bot walks back to the
  spot afterwards.
- **Tier 5**: the TNT circle is read from client block changes (quartz and acacia slabs and stairs, white, light gray
  and red terracotta, bedrock) within 24 blocks of the own T5 boss, kept 6 s per block; it counts under the feet and up
  to two blocks below them. A marked column under the bot makes it step to the nearest unmarked, ground-checked cell in
  one of 8 directions (looked for up to 6.4 blocks away: the circle appears under the feet). Clear of it, the spacing
  takes no step onto it, and an approach with the circle within 2.5 blocks ahead waits at its edge (the boss comes, the
  TNT goes off). A `Boom!` stand above the own boss (Thermonuclear) makes it leave to 9 blocks, ground-checked as well,
  for 6.5 s from the stand's first sighting (longer while it stays); where no direction leads away (the crypt's walls)
  it walks, without teleports, to a standable cell 10.5 blocks from the blast. Out of the blast it waits, the camera on
  the boss, until the blast is over; a TNT circle there is still dodged, never back into the blast.
- **Weapons** (decision 31): the Miniboss Weapon slot (0: the Weapon Slot) is used for minibosses. For the boss the
  weapon slot and the miniboss slot each get a window of 10 hits; the damage per hit is read from the boss's nametag
  health (the T5 regeneration of 0.1 % per second is added back, heal jumps are dropped) and the stronger slot stays.
  The miniboss slot joins the failsafe's watched slots; a start with an empty miniboss slot is refused.
- **Restart** (`slayer/MaddoxFlow.kt`, decisions 27, 28, 32, 33): after `SLAYER QUEST COMPLETE!` (Auto-Slayer) it
  waits 6 s for the next start line. Otherwise, and after a failed quest, it stops moving (at most 3 s), sends
  `/call maddox`, and without an answer within 4 s `/call slayer` once (the log says which one answered). The first
  `✆` answer's `[OPEN MENU]` link: its `run_command` value is sent as a command when it is exactly `/cb <id>`, as
  vanilla does on a click. Then `Slayer` (the Revenant Horror item: name plus "Click to view boss!"), `Revenant Horror`
  (`Revenant Horror <numeral>`; a `Requires …` line or no "Click to slay!" ends the restart) and `Confirm` ("Click to
  start quest!"), each click 250–650 ms after the menu shows, through `MenuClicks.leftClick` (shared with the
  Experimentation Table). Auto-Slayer and Cancel are never clicked. A start line within 5 s finishes it; its cost is
  booked as a cost in the profit HUD (also Auto-Slayer's bank payments). The tier is the one of the quest that just
  ended, else the configured one. A purse below the cost plus Minimum Purse starts nothing and tries again after 60 s.
  No answer to either call means no Abiphone, no Maddox contact or no Cookie Buff: the bot says so once and farms on
  without quests. Two failed quests in a row stop the bot with the alarm (decision 34). A quest of another slayer type
  at the start: the bot farms without the slayer logic and says so once.
- **Screens** (decision 32): a server screen still stops the bot, except the menu the restart expects: its title for
  the current step (or the previous one right after a click) within 30 s of the bot's own call. On a stop, an abort or
  a world change the bot closes its Maddox menu.
- **Gate** (decision 35): while the own boss lives or the restart runs, breaks, Max Runtime, the Kill Limit and the
  crowd lobby hop wait; Stop on Nearby Player and every failsafe act at once. While the restart calls and clicks the
  bot stands in state `SLAYER` (HUD: "Starting a slayer quest").
- **Settings**, at the end of the module's Combat tab: Revenant Slayer (off), Quest Tier (I–V, for a fresh quest), Miniboss
  Weapon (0 = the Weapon Slot), Minimum Purse (coins, in steps of 100k).
- **Diagnostics**: `/xclipsen dev spotfarm slayer status` prints the quest (sidebar, ends, last chat line), the own
  boss with its labels, own minis, other players' slayer mobs, the weapon measurement, TNT marks, Thermonuclear, the
  ticks it stood still for a circle or a blast (`hold ticks`) and the restart step; the log has `[SpotFarm] SLAYER …` lines for quests, bosses, costs, commands and menu steps.
- **Uncertain until la's test**: the `/call` answers (Abiphone vs. `/call` texts, refusal texts: a missing answer
  falls back by timeout), whether opening Maddox's menu after `Boss slain!` claims the XP with `SLAYER QUEST
  COMPLETE!`, the slots, titles and lore of the three menus (only `Slayer` is verified), the owner stand's height
  above the boss, the T5 sidebar line, the miniboss attribution (Hypixel gives minis no owner), whether Auto-Slayer
  also pays from the purse (only the bank line is booked), the TNT circle's blocks and radius.

## Contracts between the parts

The parts are built in parallel and wired together afterwards. Until then the farm bot talks to the other parts only
through these adapters in `spotfarm/`:

| Adapter | Wired to | Calls |
|---|---|---|
| `SpotFarmTravel` | the travel executor | `goTo(player, x, y, z, radius, allowTeleports, label)`, `tick(client, player)`, `cancel(reason)`, `status`, `failure`, `active` |
| none: `IslandTrip` directly | the shared warps and lobby hops ([bot-safety.md](bot-safety.md#island-travel)) | `reset()`, `warpToIsland(island)`, `hopLobby(reason)`, `tick()`, `busy`, `status`, `failure`, `failureCause`, `cancel()` |
| `SpotFarmStats` | the loot layer | `onRunStart(spotId, spotName)`, `onRunStop()`, `onKill(label)`, `snapshot()` |
| `SpotFarmSpotEditor.openFreecam(...)` | `FreecamBoxPicker.open(title, initialCorners, onConfirm, onCancel)` | picks a box |

The simulation drives the bot through `SpotFarmBot.start(client): String?` (null when started, else the reason),
`SpotFarmBot.stop(reason)`, `SpotFarmBot.isRunning` and `SpotFarmBot.statusLine()`, and reads its log lines:

| Line | Meaning |
|---|---|
| `[SpotFarm] STATE <from> -> <to> (<reason>)` | state change |
| `[SpotFarm] TARGET <label> id=<entity id> at <x,y,z> d=<distance> (<why>)` | target chosen |
| `[SpotFarm] KILL <label> at <x,y,z> after <ms> ms, <hits> hits[ (cleave)][; gap <ms> ms]` | kill counted (from the pending hits; `(cleave)`: a neighbour of our hit; `gap`: since the run's previous kill) |
| `[SpotFarm] PASSING HIT <label> id=<id> d=<distance>` | a click on a matching mob passing through reach |
| `[SpotFarm] RULE <label> fought as one-hit or multi-hit now (<why>)` | the one-hit detection changed a rule |
| `[SpotFarm] PATROL to <x,y,z> (<spawn or death> point, seen <n>x)` | a patrol walk started |
| `[SpotFarm] PLANNER routes=… superseded=… displacedByPathTime=… pathTimes=… skipped=… pathSuperseded=… pathRun=… requests=… results=… chainPicks=…` | at stop: the planner queue's counts during the run (`displacedByPathTime` is 0 by design) and the path-time requests |
| `[SpotFarm] SETTLE sneaking at an edge at <x,y,z> v=<speed>` | a settling run's coast would carry it off an edge: the sneak holds it |
| `[SpotFarm] HITS sent=… dropped=… oneHitKills=… cleaveKills=… passing=… preTurns=… multiHitTicks: …` | at stop: the run's hits; multi-hit fight ticks out of range, not aimed, and by what the crosshair was on |
| `[SpotFarm] SLAYER <what>` | the Revenant slayer: on or off at the start, own boss seen, quest started, ended or failed, cost booked, command sent (`/call maddox`, `/cb <menu id>`), menu step |
| `[SpotFarm] STOP <reason>` | bot stopped |
| `[SpotFarm] FAILSAFE <guard> triggered (<action>): <detail>` | a failsafe guard fired; a stop is also logged as `Spot Farming failsafe <guard>: <detail>` |
| `[SpotFarm] ISLAND …`, `[SpotFarm] HOP …`, `[SpotFarm] TRAVEL …` | a warp or lobby hop: phase changes, sends, arrival, end or refusal |
| `[AutoTest] LEG <i>/<n> <from> -> <to>: <ARRIVED or FAILED reason> in <ticks> ticks, <teleports> teleports, <falls> falls, teleports <on or off>` | travel test leg |
| `[AutoTest] PERF ticks=<n> tickMs p50=<x> p99=<x> max=<x> over50=<n> frames=<n> frameMs p50=<x> p99=<x> maxAt=<t> firstMs=<x>` | client tick and frame times of a sim scenario; `maxAt` is the run tick of the longest tick |
| `PLAN#<id> complete/partial hops=<n> ms=<ms> expanded=<n> …` (debug) | one route search of the travel layer, as in the Hideonleaf bot |

## Safety and island travel

The farm bot uses the shared pieces of [bot-safety.md](bot-safety.md); this lists only its own choices.

- Failsafe (`BotFailsafe`, armed at the start): an unexpected teleport, a forced camera turn of more than 25° in one
  tick (the bot locks the mouse), the weapon slots (the global slot and the overrides of the enabled rules keep their
  items; an item landing in an empty one is no change; with the slayer on, the Miniboss Weapon slot too), the Required
  Item in the weapon slot, and Hypixel's
  full-inventory notice, which stops the bot (drops would be lost). Following decision 8 there is no low-health and no
  foreign-damage guard. The bot's trips and its right-click weapon's uses count as its own moves.
- The bot's own guards: server screens (a failsafe; the one exception is the menu the slayer restart expects, see
  [Revenant slayer](#revenant-slayer-decisions-2635-38)) and the player's own screens (a quiet stop), death, a world change
  without Auto Warp, being off the spot's island without Auto Warp, Stop on Nearby Player (recorded as the failsafe's
  `player` guard) and a disconnect.
- While it warps or hops (states WARP and HOP) the failsafe rests, as on the Hideonleaf bot's hops: positions jump,
  and Hypixel sends the inventory again after each server change.
- Alarm (`BotFailsafeAlert`): the module's Failsafe Alert sound after a failsafe stop, once the client has settled; after
  a disconnect only on the disconnect screen.
- Island travel (`IslandTrip`): Auto Warp to Spot Island sends `/warp <island>` when the bot starts on another island
  and after a world change it did not cause; Lobby Hop When Crowded hops out to the via island and back (from the Hub:
  `/warp home`). Retries, backoffs, Hypixel's transfer cooldown and timeouts are the shared ones; a kill resets the hop
  backoff. A failed warp or hop stops the bot (a normal end when Hypixel refuses a locked warp, else a failsafe).
- `/xclipsen dev spotfarm status` shows the bot, the fight (one-hit state per rule, the chain, pending hits, the hit
  window, the patrol target, path times and the planner queue), its trip, the island trip and the failsafe's guards
  with the last trigger.

## Performance

The bot must not cost noticeable FPS or cause periodic frame-time spikes (AGENTS.md, Code Style):

- Route searches run on the travel layer's single bounded background thread with a time budget (250 ms for long
  ways, less for short moves inside the area) against the shared incremental world snapshot. Both bots share the
  thread and the snapshot.
- `goTo` is cheap to repeat for a moving target: a running plan is kept while the goal stays within the arrival
  radius, at most one search is in flight and re-plans are throttled.
- Close targets (about 5 blocks, straight line) are chased directly, without a search.
- Path times for the target choice run on the same planner thread as their own request kind, at most one per scan
  interval, with their own budget (15 ms, 4000 cells per flood) and never ahead of or instead of a route request. The
  fight's step checks read the snapshot through one view renewed per scan interval.
- Mobs are scanned every 4–5 ticks, only inside the spot's boxes plus a margin, with the nametag association shared
  with Custom ESP; match results are cached per entity.
- Render and HUD callbacks only draw cached values; prices and stats are fetched off the client thread.
- The simulation measures it: search times from the `PLAN#` lines (p50/p95/max) and client tick and frame times from
  the `[AutoTest] PERF` line.

## Testing

- Unit tests (`src/test`): mob matching (name, type, armor), target choice (path times, Cleave bonus, pending hits,
  the chain's head), spots, slot and item checks, click timing, teleport gating, loot parsing and stats; pending hits
  (kills after turning away, hits on another mob, dropped and unseen clicks, the credit time), one-hit detection, Cleave
  credit against `SpotFarmContest`, guard exclusions, chain order, path times around walls, spacing keys and ground
  checks, patrol memory, the planner queue and the Look Around migration; for the slayer the sidebar and chat
  parsers, the owner tag (also Blaze's), the quest state (one end per quest), boss and miniboss attribution, the
  weapon window, the TNT and Thermonuclear escape geometry, the Maddox flow as a state machine, the screen-policy
  exemption and the decision-35 gate.
- Simulation (`docs/simulation.md`): the Hub world has 17 Crypt Ghoul spots and the two Golden Ghoul spots, all inside
  the template's boxes, a Hypixel-like sidebar with a purse, and a farm kit (weapon in hotbar slot 1, AOTV with
  etherwarp in slot 3).
  - Farm run: `XCLIPSEN_SIM_WORLD=hub XCLIPSEN_SIM_MODE=spotfarm XCLIPSEN_SIM_START_AT=golden-ghoul-a scripts/sim-autotest.sh 600`
  - Travel legs: `XCLIPSEN_SIM_WORLD=hub XCLIPSEN_SIM_MODE=travel XCLIPSEN_SIM_LEG_MODES=both scripts/sim-autotest.sh 1800`.
    Seven legs: spawn to the crypt entrance and into the east chamber, east to west chamber through the tunnels, west
    chamber up to the Graveyard, two surface crossings of 390 and 460 blocks and a climb of 107 blocks. Each leg runs
    once with teleports and once walking only, to show what the AOTV shortcuts save.
  - One-hit ghouls and Cleave: a sim settings file (`XCLIPSEN_SIM_SETTINGS`) with `"cryptGhoulHits": 1` and, for
    Cleave, `"cleaveRadius": 3.5` (a player's hit on a Crypt Ghoul hits the Crypt Ghouls within that radius too).
  - The report adds search, tick and frame times, the time between kills, Cleave kills and the `PLANNER`/`HITS` lines. Frame times on the server come from software rendering; compare them
    only between runs on the same machine.
  - Result 2026-12-08: all 14 trips arrive, the teleports save 61–97 % of the walking time, no client tick over 50 ms
    (details and the fixes that got there: [travel-planner.md](travel-planner.md#hub-travel-legs-spot-farming)).
  - Farm run 2026-12-08 (`hub-farm-2`, 600 s of bot time in the "Hub Crypt" template): 165 kills (147 Crypt Ghouls,
    18 Golden Ghouls; 990/h), the first after 9 s, kill time p50 2.3 s, no stop before the end, +5,640 coins. 100 trips
    to targets with 22 teleports inside the area, none failed. Client tick p50 1.9 ms, p99 4.5 ms, one tick of
    68 ms (probably the start tick, which saves the template to the config; the PERF line now names the longest tick),
    plans p50 1 ms, max 80 ms.
  - On the shared failsafe and island travel (`farm-safety-1`, 600 s): 192 kills (1152/h), no failsafe stop, tick p99
    4.9 ms. With `main` merged (`farm-final-1`, 300 s): 91 kills (1092/h), the first after 12 s, kill time p50 2.1 s,
    no failsafe stop, tick p99 5.1 ms. In both the longest tick is the start: 294 ms in `farm-safety-1`, whose world was
    built fresh, and 36 ms in `farm-final-1`, whose template was already in the config. That confirms the guess above.
  - On `main` with the Nebula UI and the backend tracker lifetimes (`farm-nebula-1`, 300 s): 87 kills (1044/h), the
    first after 12 s, kill time p50 2.0 s, no failsafe stop, tick p99 5.3 ms; the only tick over 50 ms is the first
    (61.6 ms).
  - Revenant slayer: `XCLIPSEN_SIM_WORLD=hub XCLIPSEN_SIM_MODE=spotfarm XCLIPSEN_SIM_AUTOSTEP=true
    XCLIPSEN_SIM_SLAYER=<tier> XCLIPSEN_SIM_SETTINGS=<file> scripts/sim-autotest.sh 300` (the sim's slayer settings in
    [simulation.md](simulation.md#revenant-slayer)). Results 2026-12-11 (300 s each): T5 with every fix: 3 quests, 2
    bosses and 1 miniboss killed, TNT circles hit 9 of 53, Thermonuclear 0 of 7, no hit on another player's mob; T3
    with Auto-Slayer and minis: 10 quests, 9 of 9 bosses, 9 minis, 200,000 coins booked as spent, no hit on another
    player's mob; T1 through Maddox: 9 quests, 8 boss kills. No failed quest, wrong menu click or fall; client tick p99
    about 11 ms. The runs and the fixes they led to: [spot-farming-one-hit.md](spot-farming-one-hit.md) part 3.
- In game: la tests everything after the automated tests, from the `privat` channel.
