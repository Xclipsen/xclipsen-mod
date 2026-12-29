# Travel: the shared pathfinding

`automation/travel/Traveler` brings the player to a goal, on foot and by etherwarps and instant transmissions along the
way. Every bot that has to be somewhere else uses it instead of a copy; `automation/travel` imports no feature module. It
only presses vanilla keys and turns the camera, so vanilla sends all packets.

## Where it stands (2026-12-29), and how to go on

Closed for now at la's wish: a fixed state modules can build on, to be taken up again later. Everything below this section describes how it works.

**What it can do.** It goes from any place a player can stand to any other one of the same island, on foot (stairs, drops as deep as the boots allow, ladders and vines, leaps with
Jump Boost, sprint jumps, water, along lava), by etherwarp and transmission on the run, by `/warp` where a module allows it, and to another island by `IslandTrip`. It knows whole islands beyond the loaded chunks,
frees itself when it hangs, and says soon when no way leads to a goal. Speed 100 to 500 is read live, never set.

**Who uses it.** Auto Miner, Commission Macro and Route Miner (through `autominer/walk`), Divan Treasure Macro, Mob Killing, Auto Fairy Souls, `/path <npc>` and `/xclipsen dev path goto`.
Hideonleaf still walks on its own (`docs/hideonleaf-planner.md`). A new module takes the ten lines of the next section; a command that only has to go somewhere is a `PathJob`.

**How good it is, offline** (19 islands, the real walker on the real maps, without the game):

| Ways (#174, 2026-12-29) | Arrive | Hang and free themselves | Unplanned falls |
|---|---|---|---|
| 5,540 over whole islands: Speed 400 on foot and with the AOTV, 100, 500 | 5,522 | 26 | 4 |

Of 4,340 more that begin on ladders or beside an abyss (Speed 400 and 500) one fell.

What came later was compared with the state before it, way by way, on four to nineteen islands each, and lost none. The whole ways of eleven islands (Crimson Isle, Glacite, The End, Garden,
Galatea, Dungeon Hub, Rift, Farming Islands, Critter Safari, Golemforge, Torrhus Canyon) have not all been walked since #201: begin the next larger change with them.

**What nobody knows yet: the game.** la's test on Hypixel is open for nearly all of it ([Not verified in game](#not-verified-in-game)). Offline there are no lag backs, movement checks, mobs or refused warps.

**Known limits**

- "No way" takes seconds instead of a moment where the goal lies on a large piece nothing leads onto: the outer roof of the Dwarven Mines (y 200 to 256), the treetops of The Park
  (`GoalField.POCKET`). It looks around there first, as it did everywhere before #195.
- With the AOTV the feet may stand up to about 2 seconds before a very long trip: the quick first way of #194 is for trips on foot, with warps it made them 0.4 % longer.
  On foot with Jump Boost VI it is 1.1 to 1.4 s right after a module is switched on, before the ground is looked up, and 0.5 to 0.9 s from then on.
- On foot with Jump Boost in a small hole the look around the goal can end the search before it has seen the whole hole. `Traveler.isShutIn` stays false then, and Mob Killing would not stop
  there for it. Read from the code, never seen in a walk.
- Launch pads, slime lifts and portals inside an island are walls. So most of the Deep Caverns, half of The Park and parts of the Golemforge are out of reach on foot.
- Places only an etherwarp leads to are found with `TravelOptions.warpWays`, which only Auto Fairy Souls turns on ([below](#where-no-way-on-foot-leads)). Without it no warp out of a closed hole is
  planned either, except in the Rift: Mob Killing stops there (`Traveler.isShutIn`).
- `WalkSearch.leadsBack` also says no where another way would lead back (2 to 20 % of the places in the Rift): fine for a flight, too strict for anything else.
- It hesitates about 0.3 s where a narrow way turns right before a drop (57 times on 224 ways on foot, most in The End), and rarely slides off an edge at Speed 500.
  In the shaft at (503, 78, 288) of the stored Crystal Hollows it takes about 0.5 s too long. An earlier state hung there in 2 of 24 walks (`42a`, `44b`), this one in none of 24.
- Backwater Bayou has no map, Lotus Atoll only the rim. Crystal Hollows and Garden differ by lobby and player: there it knows what it has seen itself.
- Mobs and players are not in the plan. On Hypixel they do not push; a player who stands in the way is walked around.

**What to do next, most useful first**

| Idea | Why | Where to begin |
|---|---|---|
| What la's test on Hypixel shows | the only thing that is not measured | recordings in the log, `scripts/path-report.py` ([docs/testing.md](testing.md#path-recording-how-a-player-really-moves)); replay the trip with `cross-walks.sh trace` |
| The plan counts time with warps, not blocks on foot | the way on foot is often not the best one for a warping body; needed before the next two | `WalkSearch`: plan with and without deep drops, let `HopScan` estimate both, take the quicker. A fixed price for drops did not work (#169, branch `fix/travel-drop-price`) |
| Etherwarps onto places beside the way | 2.8 % less time with the AOTV | #164 (draft, `feat/travel-side-landings`), its text says what has to hold first |
| A quick first way with the AOTV, too | up to 2 s less standing | `WalkSearch.HURRY` and `warping`. A little longer way has other warps on it, so its time has to be known first: after the second idea |
| `/path` and `goto` take `warpWays` | NPCs and goals on ledges | set it in `NpcPath` and `PathGoto`, try the 61 places of Auto Fairy Souls first; the feet stand up to 3 s for the look |
| Lifts and launch pads as part of a way | opens the Deep Caverns, The Park, the Golemforge | the pads and where they lead are known (`docs/travel-pads.md`); how they throw is not measured |
| Corners right before a drop | the hesitation above | plan drops off a run that land a few blocks out, or price such corners |
| Hotspot Fishing, Hideonleaf on this walker | a stand under water is a goal already ([below](#on-the-ground-under-water)) | a new module; for Hideonleaf its planner's goals through `goTo` |

**How to test and measure**

1. Unit tests: `./gradlew test --tests '*travel*' -PskipUpload`, and with `*autominer*`, `*mobkill*`, `*divan*`, `*fairysouls*`, `*ircbridge.path*` everything that uses it.
2. Thousands of ways without the game, two states side by side: `scripts/cross-walks.sh` ([docs/testing.md](testing.md#crossings-without-the-game-whole-islands-thousands-of-walks)). No change of the walker without it;
   the lists are in `scripts/cross-walks`, for edges and ladders in `edges/` there. Before you call a way slower, look at it with `-Dcross.memory=1` as well: without the map of the island the walker guesses where
   to leave the loaded world, and two ways in the Dwarven Mines lost 130 and 37 ticks to #194 only there.
   The weights of the quick first way (`WalkSearch.HURRY`) fit a clock of 10 µs per cell, as measured on la's machine: when a search gets much cheaper or dearer, check them with la's three ways to 38,122,96 in the Hub.
3. One way as a video: `scripts/show-trip.sh hub 57,75,101 38,122,96 --aotv both`; every tick of it: `scripts/cross-walks.sh trace hub "57,75,101;38,122,96" p1jw`.
4. In the real client without Hypixel: `scripts/sim-travel.sh`.
5. On Hypixel: `/xclipsen dev path goto <x> <y> <z>`, `/xclipsen dev path course`, `/xclipsen dev path status`.

**What is not in the repo.** The walks need the island maps in `data/islands` of the main clone on `netcup` (100 MB; made again from Bobby caches with `scripts/bobby-island-report.py`,
[docs/testing.md](testing.md#terrain-of-all-islands)); what is derived from them in `data/cross-walks` (1.5 GB) makes itself again. The log of the whole rebuild, with every number and decision, is
`data/research/pathfinding/plan.md` there; beside it `test-list.md` (la's test, step by step), `cross/final/stellen.md` and `cross/side-landings/stellen.md` (every known odd spot with the command that shows it) and
the helpers of single investigations. Most of `data/` is on no other machine: do not delete it.

## Use it in a module

```kotlin
private val traveler = Traveler { line -> MyDebug.log { "TRAVEL $line" } }

// every client tick while the bot runs (the same goal again costs nothing):
traveler.goTo(TravelGoal.Near(x, y, z, radius = 2.0), "the chest")
when (traveler.tick(client)) {
	Traveler.Status.ARRIVED -> openChest()
	Traveler.Status.FAILED -> stop(traveler.failureText)
	else -> Unit
}

// per frame: traveler.onFrame(player)          chat and action bar: traveler.onMessage(text)
// BotFailsafe.Options: expectedMove = { tick -> traveler.ownTeleport(tick) }
// bot stops: traveler.stop()                   the player moves themselves: traveler.pause("your own input")
// not stopped by the player: StayAfloat.begin() after that
```

The bot itself keeps `AutomationInput` active while it runs and has its failsafes (`docs/bot-safety.md`).
`path/PathBot` is that, once: a command that only has to go somewhere is a `PathJob` for it ([below](#to-an-npc)).

- Goals (`TravelGoal`): `Near(x, y, z, radius)` goes to that feet position or as near as a way leads, within `radius` counts
  as there; `AnyOf(cells)` to the one of several feet cells with the shortest way. Another goal while it walks begins a new
  trip, unless the way under the feet already ends at it. A cell on the ground under water is a goal too
  ([below](#on-the-ground-under-water)); a place to stand on exactly is `AnyOf`, `Near` ends anywhere within its radius.
- A goal the traveler gives up (`Status.FAILED`, with `failure` and `failureText` for the player) is not tried again until
  another one or `stop()`: `NO_WAY`, `STUCK`, `FALL` (a bad fall), `LAVA` ([below](#lava)) and `FOREIGN_TELEPORT` (a teleport after
  its own warp that went somewhere else). The last three are failsafe stops for a bot (`Failure.isFailsafe`).
- `options = TravelOptions(warps = false)` walks all the way; `climbs` and `leaps` leave ladders and jumps over gaps out of it. Otherwise the traveler reads the AOTV, its ranges and the
  mana itself (`gearNote` says what it may use and why not more). `manaReserve` is mana no warp touches, for a module that heals
  or fights with it (0 unless it says so); as long as the action bar shows no mana, there is no warp with one.
- `scrolls = true` lets a trip take one `/warp` of the island when that is quicker, and one more as the way out when nothing else works
  (`docs/travel-warps.md`). It is off by default: a `/warp` may change the server, so the module has to open its failsafe
  window for it (`isScrolling`) and to live with an island reset. `PathGoto` and Auto Fairy Souls have it on; the miners keep it off.
- `warpWays = true` lets a trip go on by etherwarp where no way on foot leads to its goal, up a ledge or a tower for example
  ([below](#where-no-way-on-foot-leads)). It is off by default, and without it nothing is different: such a trip ends with `NO_WAY`.
  Only Auto Fairy Souls has it on.
- Launch pads, portals and other slime are walls for every trip, whatever the options say (`docs/travel-pads.md`).
- A module that picks its goal by the way there: `survey(maxBlocks) { costs -> … }` settles the cells around the feet, the
  module picks one (`costs.costOf`, `forEachSettled`; `start` counts them from a cell the module runs to meanwhile) and hands the survey on with `goTo(goal, label, costs)`, so nothing is
  searched twice. The search goes outwards; with `isEnough` it ends as soon as the module knows which goal it takes. Standing, the feet are held meanwhile (`hold()`); on a way they go on, the costs count from a little ahead of
  them, and `goTo` turns off there. `costs` is null when the search failed on the run; the trip goes on then. A long look at
  the costs belongs in `look = { costs, cells -> … }`: it runs on the planner's thread, before the block with the costs.
  `autominer/walk/OreTrips` works like this, on far trips every 40 ticks on the run.
- `listener` gets every trip and incident as an `Event(kind, trip, detail)`: `TRIP` (start, end, here), `LEG`, `LEG_END`,
  `REPLAN`, `STALL`, `PLAYER`, `FALL`, `WATER_IN`, `WATER_OUT` (with the ticks between), `LAVA_IN`, `LAVA_OUT` (likewise), `DIVE` (`sinks`, `stands`, `rises`, `off`), `AIR` (3 s before it goes up), `WARP` (etherwarp), `AOTV` (transmission), `SCROLL` (landed from a `/warp`). A module may `hold()` a trip to look around;
  the same goal again goes on.
- With an engine that steps `HumanRotation` every tick itself: `Traveler(stepsRotation = false)`.

## How a trip works

1. The way is searched on foot (`WalkSearch`, up to 150,000 cells) on a thread of its own (`TravelPlanner`), so it is there within a
   few ticks and costs the client nothing. Only a trip that begins at rest waits for it. The planner reads the loaded chunks
   as they are (`ChunkCells`, nothing is copied); a block that changes meanwhile does no harm, as the feet check every step
   against the live world.
   - **Legs.** The search also counts ways through the world that is not loaded: from a cell at its border on to the goal, with 1.3
     blocks of way for each block of distance, where a block of height counts as 2.5. It ends at the border cell where the whole way is
     shortest (`WalkSearch.leadsOn`), not at the cell nearest to the goal, which may be a dead end or lie on the wrong level. A
     chunk missing within 3 chunks of the feet is the end of the world and no border (it would have been loaded). With
     140 blocks of a leg left the way beyond it is searched from a cell at least 30 blocks ahead of the feet, again every 10
     ticks, and taken when it leads somewhere else than the old one. So the way grows with the world and the feet never see its end.
     No such search starts behind a drop that cannot be stepped back up, and no warp lands there before the way leads to the goal
     (`WalkPath.returnsUntil`): with more of the world loaded the way may not go down there at all.
     A leg that ends further from the goal than the one before it turned back: the trip remembers the chunks known there
     (`TravelState.seen`), and a way into them counts only when nothing else leads on. Without that it runs to and fro between two
     dead ends, because each is forgotten as soon as it is unloaded.
     **A goal in the loaded world** (now or earlier in the trip, `TravelState.knowsGoal`): what lies between is known, so a way out of the
     loaded world leads round all of that. Measured over the 1,546 borders that legs on eight islands ended at, such a way cost 2.3 blocks for each block of distance in the median
     and 2.9 in the upper quarter (`AROUND_COST` is 2.4), 1.2 and 1.5 where the goal is not loaded. So a known way wins unless the unknown would be shorter even at that price. The unknown gets one look: once a new
     plan shows that the way out there costs half as much again as the first one promised, at least 16 blocks more (`TravelState.looksOn`), only a known way will do, and without one
     the trip ends at once with `NO_WAY`. It does not go and stand as near to the goal as it gets either.
     A search that comes to its 150,000 cells before it knows (caves of the Crystal Hollows) goes on from the edge of what it looked at (`WalkSearch.endOpen`);
     the cell nearest to the goal is a dead end there, as everything around it was looked at.
     A trip on a known way (from a survey) goes on in legs once a new plan ends at the border.
     A cell within the goal's radius will do when the exact one costs a long detour or cannot be reached (`TravelGoal.detour`).
   - **The guide.** Many ways are found within 3,000 cells. A search that takes longer (`WalkSearch.GUIDE_FROM`) asks what the rest of a
     way costs at least from everywhere (`GoalField`): searched backwards from the goal, the cells that do instead of it and the borders of
     the known world, towards the feet and over the floors of all known chunks (`StandMap`). For that every chunk is boiled down once to its places to stand and
     how far it is open over them (`ChunkStands`), and looked through for climbs and leaps. That is done ahead while a bot is on
     (`StandCache.lookUp`), on up to three threads of its own beside the planner's, two or three milliseconds a chunk, and kept until one of
     the chunk's blocks changes. A plan that comes before they are through goes on without the guide and asks again every 1,000 cells. If
     nobody looks chunks up, it does so itself once it has searched twice as long as that would take (`StandSource.work`): it is never much
     slower than without a guide.
     A place of the field takes about a microsecond, a cell of the search ten, and what is left to the search is little more than the way
     itself. The field may take a move for possible that is none, but never one for dearer than the search does, whose prices it uses
     (`WalkSearch.stepCost`, `standCost`, `LeapRules.price`, `WalkClimb.ticks`): it only leads, every step is still the search's, and the way is as good as
     without it. Launch pads are walls to the search and ground to the field. (Leaps are only looked for where they save enough, `WalkSearch.LEAP_GAIN`: there the two may differ by as much as that
     rule leaves.) A new kind of move, or one that gets cheaper, has to go into
     `GoalField.into` too (`GoalFieldTest` finds out). Where the field gets nowhere near the feet no way leads to the goal (`isHopeless`),
     and the search goes on without it for 10,000 cells, to come as near as it can.
     What a search takes is counted in cells (`WalkSearch.work`): looking for the leaps off an edge counts for 4, flying one ahead for 20. With Jump Boost VI
     that is nine tenths of it, and most leaps the field takes for possible do not fly, so a hundred detours look better than the best way is. After 5,000 cells by a guide
     what is left of a way therefore counts 1.2 times, after 15,000 1.5 times and after 40,000 twice (`HURRY`), and the ways that are nearly there come first. A body at
     Speed 100 would walk for seconds to save the search a tenth of one, so for it all of that comes three times later (`patience`).
     That is for feet that stand and wait. A search on the run (`ahead`) counts like that twenty times later (`isUrgent`), and a hurried first way is
     looked at once more on the run (`Traveler.lookForBetter`, next point).
     A body that warps, or only lacks the mana for it, is never in a hurry (`warping`): a little longer way has other warps on it, and trips took 0.4 % longer.
     Every block is looked up once for the steps of a search and once for its leaps (`KeptCells`).
   - **No way at all.** A goal on a tower or a roof is mostly shut off by the few places around it, while the search would look at half an island before it
     knows, and then leave the loaded world to look for a way there. So before both (once it has cost as much as 5,000 cells by a guide, a leap flown ahead counting for 20, or when it ends without a way or with one out of the
     loaded world) it asks the other way round: `GoalField.pocket` goes backwards from the goal over steps and climbs, and tries every leap that ends in there with the body
     (`WalkLeap.flies`). When that comes to an end without the feet, without a chunk that is not loaded within two of it, within 20,000 places, 5,000 leaps looked at and 1,000 flown, no way leads there from
     anywhere: `WalkSearch.pocket` has the cells one does lead from, and the trip ends at once with `NO_WAY` ("from anywhere around", `Traveler.isShutOff`), a `/warp` counts only when it lands in there.
     The field takes more for possible than there is, so a goal that can be reached is never taken for one of these. While the Aspect only lacks mana or pauses after a
     refused warp nobody looks (`lacksWarps`). Whether the feet are shut in as well (`Traveler.isShutIn`) only a search knows that went everywhere they
     get to (`sawAll`), not one that ended early for a pocket.
   - **On the run.** A new piece begins on a cell ahead of the feet and takes over at the first cell both ways pass
     (`WalkPath.meeting`, `joined`): that one, one before it when the new way leads back, or one behind it when a warp was quicker
     than the search. The waypoints before it stay the same, the follower and the look ahead for warps go on
     (`goOn`), so neither keys nor view change. A warp that is still being prepared and goes past the place where a way to the goal
     turns off is given up: its landing may be a hole nothing leads out of. When the new way leads back, the segment under the feet still goes on to where it
     turns off (`joined(ahead)`), but feet that the way passes again at the same height go on from there (`WalkFollower.skipAhead`). A new goal, changed attributes and a trip over its time go the same way. A goal named while a
     warp flies waits for the landing. When nothing leads on from that cell, the feet go on to the end of their leg and look again.
   - **Back onto the way.** Off the path, after a fall, a stall or a warp off its cell the old way still holds: a search of at most
     24 blocks from under the feet leads back onto it, ahead of where it was left, and is there in a tick. Only without one the
     whole way is searched again. So a long way to the goal, once found, is not lost when the goal is unloaded by now.
   - **A better way.** Once the feet set off on a way that was found in a hurry while they stood, one search without the hurry looks from a cell ahead for a way that saves at least a
     second (`WalkSearch.limit`; it ends when there is none). Only then the feet change over, where both ways part. Nobody waits for it, and
     any other search ends it (`TravelPlanner.submit(isExtra)`). It misses one with a leap while its limit is below 1.5 times the
     straight line (`LEAP_DETOUR`); looking for that, too, changed none of 71 ways with Jump Boost VI.
   - **Waiting.** After 4 ticks without the way it needs the run slows down, and off the path it stops. The last 16 blocks of a leg nothing follows yet are
     walked, and no warp lands there. The feet stand only at the end of a leg, after a fall, a stall, or a warp that landed more than 3 blocks off the way.
     A leg never ends in or beside something harmful (fire, lava), nor where one step leads down into lava, unless the whole way does. When nothing leads on from under the feet they look again every
     second as more of the world may load, and give the goal up after three times (at once after the one look above); so does a trip that goes round in circles: its legs
     turn back from the same cell a second time (`TravelState.turnsAgain`), or it went more than 1000 blocks, and more than 4 times the
     distance left, both without coming 4 blocks closer or finding a way to the goal.
2. The feet follow the smoothed way with the nearest of the eight WASD directions, and the camera looks 4 to 6 blocks ahead
   on it. The camera comes first: from standing the keys wait until the view is within about 35 degrees of the way, W alone
   goes down, and sprint joins within about 18 (both drawn for every start). A bend 2.5 blocks on counts there too, so the feet
   do not set off into one the view does not show yet. A run lets go of the keys at a hairpin: once the way 2.5 blocks on is 55
   degrees off the view it slides on until the camera has turned to within 40, unless the slide would end at a wall. While the way of a trip is still searched
   the view rests: nobody knows yet where it begins, and turned to the goal first it often had to turn back. On the run the view rests: it keeps a direction while a run straight
   on that way stays close to the way ahead, and turns onto the next stretch once, about five ticks before the corner
   (`WalkView`), up to 35 degrees off the feet's heading; up and down it moves only along with such a turn or when it is off by
   12 degrees. In tight places and at the end it goes along with the way, in steps of at least 4 degrees, and before jumps and
   drops exactly. A turn is never replaced by S, A or D; what stays is dodging a player and stepping
   back from an edge or something harmful. Keys that are down stay down while they lead within 26 degrees of the way, and
   sprint as long as W: no key goes up and down again for a tick.
3. Climbs and leaps are parts of the way too, planned with the body as it is now ([Climbs and leaps](#climbs-and-leaps)).
4. On the run `HopScan` looks for warps onto cells further along ([Warps](#warps)).
5. Every surprise (a shove, a fall, a blocked step, a warp that lands elsewhere) plans again from where the feet are
   ([Recovery](#recovery-never-stuck)).
6. Water is ground too, with its own price and keys ([Water](#water)). Lava never is, and there is a way out of it ([Lava](#lava)).

### The island from before

The world a plan sees ends where the client's chunks do. Beyond that a way costs what the island is remembered to look like (`IslandMap`), not a
guess by the distance: so a leg ends where the way really goes on, and no dead end is walked for want of knowing better.

- **What is remembered** of a chunk are its places to stand and swim (`ChunkStands`) and where its ladders lead, nothing that depends on the body.
  Leaps are left out: beyond the loaded world the way is only priced, never walked. A field over it (`IslandMap.way`, a `GoalField` like the
  guide's) runs from the goal until it reaches the feet, and is kept for the next plans to that goal. Of a way known only in part it counts the
  rest from the edge of what is known, like the border of the loaded world.
- **The loaded world always wins.** Every chunk `StandCache` looks up takes the place of the remembered one, for good while the player is on the island
  (`IslandMap.put`); a file that comes later does not change it back (`recall`). Plans, steps, leaps and warps only see loaded chunks: a wrong memory
  can lead the feet a detour until the chunks there are loaded, nothing else.
- **What is known goes before what is hoped for:** as long as a way to the goal is remembered, a border nothing is remembered to lead on from is only taken
  for want of another (`WalkSearch.doubt`), and among several of those the price is that of an unknown way. On an island that has a map while
  that map is missing (no server, no file) only the chunks that are known count so: an unknown one is as good as any there, as without a memory
  (`IslandMap.lacksMap`). Without this, trips on foot in the Dwarven Mines took 2 % longer than before when there was no file.
- **Giving up** needs what was seen on this trip. A way out that is remembered to lead to the goal is not dropped after one look
  (`WalkSearch.promise`), but that nothing is remembered to lead there never ends a trip.
- **Without a file** the island is what was loaded since it was entered. So it is on islands of one's own or that differ from lobby to lobby (Crystal
  Hollows, mineshafts, dungeons, Kuudra, Garden, private islands), which are never written down (`IslandMemory.LASTING` has the others).
- **Files** (`IslandFile`, `IslandFiles`), under `config/Xclipsen/islands`: `<Hypixel mode>.island` is the backend's map of the island, `<mode>.seen` has the
  chunks that looked otherwise here. Both have a version and a checksum; whatever is not as it should be is deleted and learned or fetched again.
  Reading, writing and network are on a thread of their own (`xclipsen-island-memory`), and only begin once something travels on that island.
- **The backend** (`docs/islands.md` there) is asked once a day per island for the list of the files, and for the file when it has another sum than the
  one here. The request says which file, and nothing about the player. No answer, a wrong one or none in time: the next try is a minute later, then
  two, up to an hour. A new map takes the place of the old one and of what was seen before it.
- **Making the files:** `scripts/island-files.sh` converts all stored islands (`docs/testing.md`), and with `--upload` signs and uploads them; that needs
  la's word. When a block is taken for something else or the format changes, `IslandFileTest` goes red until `IslandFile.VERSION` goes up and
  its sums are written down anew: then run the script again. Players with an older version keep getting the files of theirs. The maps never go
  into this repository, which is public.

## Pieces

Pure parts are unit-tested in the same package under `src/test/kotlin`.

| Piece | API | What it does |
|---|---|---|
| `Traveler` | above; `phase`, `trip`, `physics`, `airLeft`, `ticksPerBlock()`, `keepsAotv`, `statusLine()` | The driver: keys, camera, warps and recovery of one trip after the other. |
| `TravelPlanner`, `ChunkCells` | `submit { WalkSearch(…) }` → `Job.result`; `around(level, x, z)` | The planner's thread: one search after the other, asked for every tick, cancelled when nobody wants it; and the loaded chunks as it reads them. |
| `GoalField`, `GoalGuide`, `StandMap`, `ChunkStands`, `StandCache` | `StandCache.source(world, physics, warps)` → `StandSource`; `WalkSearch(stands = source)`; `lookUp(column, row, physics) { world }`, `statusText()` | What the rest of a way costs at least: the guide of a search that is not over soon ([above](#how-a-trip-works)). The field on the planner's thread only, the chunks on the threads of `StandCache`; the client's says every tick where the body is and notes changed blocks. |
| `IslandMap`, `IslandMemory`, `IslandFiles`, `IslandFile` | `IslandMap.put`, `recall`, `way(goals, start, …)` → `Way(field, isSure)`; `IslandMemory.use(player)`, `close`, `shutdown`, `statusText()` | The whole island as it is remembered, for the price of a way beyond the loaded world ([above](#the-island-from-before)); its files, and the backend's. |
| `PadGuard`, `PadKeys`, `TripWarp`, `WarpChoice` | | No way, warp or slide onto a launch pad (`docs/travel-pads.md`); the trip's `/warp` (`docs/travel-warps.md`). |
| `TravelState` | `goTo`, `begin`, `endOfWay`, `replan`, `stalled`, `fail`, `hold`, `pause`, `stop` | The goal, the phase and the trip without the game, and how often a trip may plan again, stall or get no closer. |
| `WalkCells` | `move(cells, x, y, z, dir, out, physics)` → `NONE`/`WALK`/`JUMP`/`DROP` with the target feet; `standable`, `passable`, `penalty`, `lineWalkable`, `standingCell` | Walkable cells over the shared `WarpCells` view (`EtherwarpRays.levelCells`): 2 blocks of room, a solid floor (slabs, stairs and snow layers by their collision top), rises walked where every single one on the way is within the step height (a stair from its low side is two of half a block, from any other side one of a whole block), else jumped up to the jump apex less 0.05; above the head only as much room as the body needs on the higher floor (a top slab two blocks above the ground lets it step onto a slab, `WarpBlockInfo.bottom`), for a jump the whole block; up to a block down is the next step of a slope and walked (`SLOPE_STEP`), deeper a drop as far as the body takes it (`WalkPhysics.maxDrop`), all from `WalkPhysics` (vanilla: step 0.6, jump 1.2). A drop of more than 2 blocks needs a floor over its whole cell to land on (no ladder) and `missHarmless`: on ground up to 2 blocks past the landing and one beside it there is no lava, fire, cobweb, cactus, unloaded block or hole deeper than a drop may be, in the air above it neither (a wall as high as the edge ends the look; water is fine). `corner(cells, x, y, z, dir, out, physics)` → `CORNER` (without the talisman up a block: `JUMP`) for the diagonal step over the corner at which two floors touch, level or a block up or down, asked by `WalkSearch` where `move` has no diagonal: only where two steps do not lead around it, the body fits through and a slip beside it does no harm (dry, harmless floor within the safe fall distance); a straight step over a gap between two floors that do not reach over their cell (`WarpBlockInfo.narrow`: cocoa pods, skulls, lanterns) and end too far from each other for a body is a `CORNER` too, where the run is fast enough for it (`WalkPhysics.runSpeed`) and a slip does no harm, else none; lava, fire, magma, powder snow, cobwebs and cactus are never entered, and water only through `LiquidCells`. Penalties: next to a wall 0.12, at an edge or such a gap 0.5, next to harm 1.5 (once per cell); on soul sand and honey 0.72 (`slowness`, `extra` with the others): so much longer a run takes there, worked out from what `WalkMotion` leaves of the speed (`speedFactor` of the block in the feet or half a block below them, so under a carpet or a bottom slab too). `lineWalkable` is the straight line of a body (floor under it all along, up and down stairs and slopes, head room, all rises together at most `climb`; a gap between two narrow floors only as long as `leap` says, none by default; with slow floors no longer than `most`) and gives the ground below it. `standingCell` hanging over an edge is the block that carries the body, not a lower floor beside it. |
| `WalkPhysics` | `WalkPhysics(stepHeight, gravity, jumpStrength, safeFallDistance, fallDamageMultiplier, speed, featherFalling, weak)`; `read(player, stepHeight)`, `jumpHeight`, `jumpReach`, `maxDrop`, `fallDamage`, `dropTicks`, `withDrops`, `runSpeed`, `sprintJumps`, `movesDiffer` | The player's movement attributes and Jump Boost (+0.1 jump strength per level, and a block of safe fall where the attribute has it not yet), read live instead of vanilla's constants: the Autostep talisman's step height (1.2, kept through a sneak by `Autostep.Tracker.planned`) walks up a full block, the Gravity Talisman's gravity lowers the jump apex (`jumpApex`: 1.25 at 0.08, 0.93 at 0.12, so no full-block jump). How deep a planned drop may be ([Drops](#drops)) comes from the same values and the Feather Falling of the boots, and so does whether [sprint jumps](#sprint-jumps) are faster than the sprint. |
| `WalkMotion` | `tick(inputX, inputZ, jump, yaw, sneak)`; `x/y/z`, `vx/vy/vz`, `onGround`, `stopsSprint`, `stepHeight`, `speed`, … | Vanilla's body movement for one tick on `WarpCells`: acceleration by speed, the friction of the ground it is on (`WarpBlockInfo.friction`) and what soul sand and honey leave of it (`speedFactor`), in the tick that leaves an edge still those of the edge; collisions axis by axis, stepping up, gravity, the sneak at an edge, and the end of a sprint that ran into something and not only along it (`stopsSprint`: the next tick has none). The steering looks ahead with it, and the tests walk with it. |
| `WalkSearch` | `WalkSearch(cells, start, goal = NO_GOAL, maxNodes, maxBlocks, bannedEdges, floorCost, physics, goals)`; `run(budget)` per tick → `RUNNING`/`FOUND`/`EXHAUSTED`; `pathTo`, `partialPath`, `forEachSettled`, `costOf` | Grid Dijkstra (no goal: every cell within `maxBlocks` of way, counted without the ticks below, so as far at every speed) or A* (with a goal, or several `goals`: the one with the cheapest way; admissible octile heuristic) in slices, 8 directions without corner cutting. Costs in blocks of a flat run at the player's speed: length + 8 ticks per jump + 1.5 ticks per block down stairs, the flight off an edge (`WalkPhysics.dropTicks`), up a stair at least 2 ticks and up a full block or slab 1, + penalties + `floorCost` (ice floors 0.4). Banned edges let a replan go around a step it stalled on. |
| `WalkPath` | `WalkPath.smooth(cells, raw)`; `length`, `gridLength`, `jumps`, `drops`, `segmentKind`, `pointX/Z/Feet`, `arcs`, `pointAt`, `cellAt`, `cellArc`, `tail` | Pulls the grid path taut: a waypoint is dropped while the straight line to a later one is walkable for the body (`lineWalkable`, stairs and slopes included, with the step height the way was planned with), segments at most 16 blocks; jumps and drops stay waypoints. A line never climbs more than the cells it replaces, and never takes longer than they do over soul sand they go around. Points and cells by arc length for the look-ahead and the warps, the ground at every arc (`groundAt`) and its slope without the single steps (`slopeAt`, for the camera). |
| `WalkFollower` | `WalkFollower(cells, path, ahead, physics)`; `update(x, y, z, vx, vz, onGround, friction)` → `Steer(targetX/Z, lookX/Y/Z, viewX/Z, groundY, sprint, jump, brake, clear, arrived, progress, offPath, segment, crosses, way)`; `onWay(x, y, z, above)`, `landing(body, out)`, `roomToJump(blocks)` | Pure pursuit: the feet head for the furthest point up to 4 to 6 blocks ahead on the path (drawn per walk) that a straight walkable line reaches, over stairs and slopes too, so corners come out round; the line may rise only as much as the way does up to there (`WalkPath.climb`), so it never leads over a step beside the way; in the air simply that far ahead; without a clear line back onto the path, and from over an edge back onto its ground until the middle of the body is over it, but only at rest or where the keys would miss the way (`Steer.held`): off a ledge beside the way the run just goes on down. A gap between narrow floors (`CORNER` straight ahead) no longer than 0.6 ticks of the run is run over like ground, also on a slant; any longer one straight from where the feet are, with the sprint, and `Steer.crosses` says so 3 blocks before; with nothing under them any more the feet go on where they go. The look point moves along the path the same way, its height along the slope; at speed it goes on around a corner that still holds the feet back, at most 35 degrees off their heading. `lookX/Z` lie in the direction `WalkView` makes of it. Jump only at a planned jump (what the body does not step up), on its axis, or on the run before it (`WalkPace.leap`); in the air the feet pass every block they are over; brake in time to coast into the end or on slow ice (coast = v / (1 − 0.91·friction): 2.2 blocks of glide per block/tick on stone, 9.2 on packed ice), arrival within 0.3 (0.6 when standing) once the coast stays on the ground. A flight over a waypoint passes it (it comes down behind it), but not more than 4 blocks over a turn: there it still is over the flight of stairs before it. Vines at the feet are no flight: they lift a body whose keys push it against their wall, and up there Autostep does not work, so the target stays where the ground below leads. Feet beside the foot of a drop and below it already go on down the next one. `onWay`: feet that land there are on the path further on (or up to 2 blocks behind) or a straight walk beside it. `landing`: where on the path a body in front of a drop or in it is to land. |
| `WalkView` | `WalkView(cells, path)`; `rest(x, z, progress, lead)`, `follow(wanted, calm)` → yaw; `room(from, to)` → `WIDE`/`WALLED`/`TIGHT`/`NONE` | Where the view of the walk rests: the direction it has as long as a run straight on stays within 0.35 blocks of the way for the next five ticks, else the longest straight line along the way ahead (within 0.25 blocks, up to 16 long), from the feet or from the bend they come to. `room` says where that will not do: between walls (`WALLED`), beside an edge or harm and at the end of the way (`TIGHT`), before a jump, a drop or a step over a corner (`NONE`), looked at nine ticks of a full run ahead. `WalkPace` runs ahead with a view of its own that goes on where this one is. |
| `WalkSteering`, `WalkEdges` | `update(steer, body, release, aims, sprintJumps)` → `forward/left/sprint/jump/sneak/lost/waits`; `slide(cells, body, from, way)` → `STAYS`/`LANDS`/`FALLS`/`HARMS`, `supported`, `centred`, `staysOn` | The keys for the next tick. From standing, where the way lies more than 67.5 degrees off the view (only side or back keys would fit), and on a run into a hairpin (the way 2.5 blocks on, `Steer.viewX`, is 55 degrees off, until it is 40; not where the slide would end at a wall or brush harm, nor in front of a planned drop), they wait for the camera while it turns (`waits`), if the feet are safe where they are. They go down only while one more tick of them, for the camera now and where it turns to, and none after it still ends on the ground or, after a fall no deeper than a planned drop, on the way (`WalkMotion`, `WalkFollower.onWay`): stairs, slopes and drops are run down at full speed over several steps at once, and the run slows down just in time at a hole, lava, ice before an edge or a tight turn behind them. In the tick after sneak went up a step is still a crouched one (not reckoned with at a planned drop, whose edge the feet would never leave), while a warp holds sneak (`Body.sneaks`) every step is one and edges hold the body, with keys or without, and soul sand and honey slow it to 40 %. Before a gap in the floor (`Steer.crosses`) the keys may stay down for up to 6 ticks if they end on the other side, from 0.05 further back too (less at Speed 100, which has nothing to spare), and lead across it more than along it; there W goes up neither for a bend nor for the camera. Lava or fire lower than the feet counts only once the middle of the body is within 0.15 blocks of it: until then the body hangs over the rim unharmed, as over any other edge. Water counts only where it reaches over the feet, not beside the floor they are on. Keys that would take the body up a step higher than the way goes, in that tick or in the coast after it (it moves along one axis after the other and catches the stair beside a corner; `WalkFollower.above`), turn by 45°, and so do keys whose move brushes something harmful: where it comes down before it goes across, on its turn from one axis to the other (a fire at a corner burns although start and end are clear; both corners of a move that is about diagonal, because a hair of the camera decides which axis goes first; that of a step up at the height before it, which a hair less keeps the feet at) or where it ends (`WalkMotion.cameThrough`), closer than 0.05 blocks after a full step, less after a short one and up to 0.15 off an edge (the camera is a little off the angle the keys were looked at for, and that adds up in the air); keys into something harmful turn by up to 90°, or go down without the sprint where only its step is too long (between lava on both sides), or lead up the step beside the way where all others touch it; where not one is clear, the keys go up for as long as the slide alone is. They go up too where the only turn left leads away from the target (right beside a doorway) and the body still slides. The keys of the tick before are kept while they lead less than 26° (`KEEP_ANGLE`) past the way, end safely, graze nothing and push against nothing, but not in a bend that `WalkPace` takes wider; the sprint key goes up only with W, because vanilla runs on until then. Otherwise the keys go up, and sneak goes down where even that would leave the ground; vanilla then stops at the edge by itself. A slow step of the keys is taken with the sneak key instead. The first one with it is still a full one, and with the Autostep talisman's step height, which the server takes away a moment later, no edge with ground a block below holds it: where that step would go down there and the keys lead more than `SHORT_DROP` (2 blocks) deep, sneak goes down alone and the keys follow as soon as it holds, after `HELD_TICKS` (6) at the latest. Off the edge already, the keys go up too where the body comes down on ground by itself (without sneak: with nothing below the feet it would only stop them over the hole), else those up to 90° beside are taken where they still end on the way. A jump from standing goes straight up where the keys would carry it past the block. Beside something harmful, where a full tap of a key would slide into it, a sneaking one goes on as long as it stays clear and gets nearer, straight or aside, at once with a camera that is round, else after a few ticks of its turn; so also when the keys aside go to and fro three times. At slow feet right above an end that lies more than a step lower (`Steer.endsBelow`, a single block at the water's edge) it tries the eight directions and takes the tap that goes over the edge at once and comes to rest there; where none does, sneak goes down for a tick and the tap comes in the one that lets go of it, still slow and no longer held at the edge; from nearer than a full step goes it creeps up to there, and over the edge where that comes down at the end (`settles`). |
| `WalkClimb`, `ClimbDrive`, `ClimbWarps` | `WalkClimb(cells, physics, warps)`; `from(x, y, z) { climb, price -> }`, `between(from, to)`; `press(…)` → keys and camera, `isDone`, `hasFailed`, `failure`; `find(x, y, z, yaw, range)`, `takes(cell)` | Ladders and vines from a standing cell, for the plan; the keys over one; and the transmissions along it ([below](#climbs-and-leaps)). |
| `WalkLeap`, `LeapFlight`, `LeapDrive` | `WalkLeap(cells, physics)`; `over(x, y, z, direction) { leap, price -> }`, `flies(leap)`, `planned(from, to)`; `joins(…)`, `press(…)` as above | Jumps up onto a ledge and over a gap: where one may lead, whether the body really gets there, and the keys over it. |
| `LiquidCells` | `kind` → `NONE`/`DRY`/`PAD`/`WADE`/`FLOAT`; `move` (as `WalkCells.move`, and `SWIM`), `climbs`, `standingCell`, `feetY`, `below`, `wayUp`, `ground`, `surface` | Water as cells of a walk, only at its surface: in beside it or as deep as a drop, through it, and out where a body gets up the bank. |
| `LiquidPhysics` | `read(player, speed)`; `ticks(kind, length, before, flowing)`, `swims(stretch)` | How fast the player gets through water now (Depth Strider, Dolphin's Grace; Speed does nothing in it). |
| `WaterWay` | `ticks(…)`, `extra(cells, path, …)`, `again(cells, path)` | What water costs one plan, on foot or with a warp over it. |
| `WaterSteering`, `LiquidSteering` | `look(body)`, `update(steer, body, physics)` → `forward/left/jump/sprint/pitch`, `afloat`, `deep`, `waits` | The keys in the water instead of those of `WalkSteering`. |
| `StayAfloat` | `begin()`, `onTick(client)` | Keeps the body at the surface after a run that ended by itself in deep water, until the player takes over. |
| `Dive`, `AirGauge` | `update(body, physics, air)` → `RISES`/`SINKS`/`STANDS`/`OFF`/`STUCK`, `spare`; `sample(value, eyesUnder)`, `ticks` | Down to a cell on the ground under water, the stand there and up again in time. |
| `FishingStands`, `Bobber` | `find(cells, spot, players)` → `Stand(cell, yaw, pitch, depth)`; `cast(cells, x, y, z, yaw, pitch)` | Where to stand and look to fish in a circle, and where a cast comes to rest. |
| `ReachStands` | `find(cells, x, y, z, reach, apart)` | The feet cells from which a point (an NPC, a chest) is in reach of the crosshair, with nothing in between. |
| `NpcApproach` | `start()`, `tick()` → `THERE`/`NO_WAY`/`NOBODY`/`NO_STAND`, `toStand()`, `badStands` | The way up to an NPC (pure, behind `ApproachBody`): to its known place, and once it is loaded next to it (`/path`, Tia the Fairy). |
| `FeetBlock` | `of(level, block)` → `y`, `isLoaded`; `feetY(cells, x, y, z)` | Where the feet go for a block somebody named, which may be the floor or the air above. |
| `SpotSteps` | `keys(cells, body, toX, toZ) { x, y, z -> good }` → `PadKeys.Keys`; `isThere`, `isStuck`, `turn` | The last centimetres from the end of a walk to an exact spot, over an edge too: single sneaked ticks of the keys, each worked out before with `WalkMotion`. The caller crouches, presses the keys and turns the camera by `turn` when it `isStuck`. One for every spot. |
| `BodySteps`, `BodyStep` | `update(cells, body, water, isSettled)` → `RUNS`/`THERE`/`FAILED`; `keys`, `yaw`, `pitch`, `problem` | Short ways nobody searches, from one known point to the next: down onto a ledge (the whole fall is tried out before the feet leave the edge), through, down and up water, and the last point held for as long as it is asked. The caller stops the `Traveler`, presses the keys and turns the camera. |
| `LavaEdges` | `beside(cell)`, `harms(cell)` | Whether a body falls into lava in a column right beside it. Remembers the columns, so there is one per scan. |
| `LavaRescue`, `LavaGuard` | `aim(x, y, z, yaw, pitch, held)`, `shore(…)`, `refuse`; `inLava(tick)`, `stands(tick, health)` | The quickest click of the AOTV out of the lava, the swim to its bank, and whether the trip goes on afterwards. No game in them. |
| `LavaEscape` | `begin(player, gear)`, `tick(…)` → `IN`/`OUT`/`LOST`/`ELSEWHERE` | Does what `LavaRescue` says, with the walk's `EtherwarpStep` and `WalkKeys`. |
| `WalkPace` | `WalkPace(cells, way)`; `turn(body, walk)` → degrees, 0 or `LET_GO`; `leap(body, walk)` → the same, null for no jump now; `jumps(body, walk, count)` | Bends, steps behind a drop and corners of stairs down. Before the keys go down it runs the next 8 ticks ahead: the body (`WalkMotion`), a second `WalkFollower`, the keys (`WalkSteering.head`, those of the tick before kept as on the walk) and a camera turning after the way; a flight it is in then is followed down to its landing. With something harmful within 3 blocks of the way ahead its keys go up where those of the walk do (`WalkSteering.holds`: before a rim they would lead over), so the run slows down before the bend instead of at the rim; not at a planned drop, for which the steering brakes itself. Where it bumps into something, is lifted onto something beside the way, drops off it or has to let go of its keys within 6 ticks, or leaves the ground for a flight that lands more than 1.3 blocks beside the way (stairs down before a corner), it tries no keys for 1 to 3 ticks (looking as many ticks further, or a bump that only comes later would count as none) and the keys 45° to a side for 1 or 2, and takes what gets furthest, bumps, drops and such landings taken off: a player lets go of W for a moment or takes the bend wider. Never backwards, never a stop. It waits as long as the next tick is early enough, and leaves the run up to a planned jump or into water alone. Before a planned jump (`Steer.leaps`: within 4 blocks; with the Autostep talisman there is none up a single block) `leap` tries to take off now, with the keys or without: when that gets further than running up to the block, the flight lands within 0.45 of the way and the next tick would be too late, the run jumps from where it is and goes on over the next blocks as far as the jump carries. It takes off with exactly the keys that were tried: where those miss the way or touch harm, there is no jump in that tick. All prices are in ticks of the run, so it holds for every Speed. In full it runs only while something is ahead (about 1 tick in 8), and a run that cannot get further than the best one any more is given up. |
| `WalkFalls` | `update(…)`, `depth`, `stopReason(blocks, damage, harmful, sinceLast)` | An unplanned fall: depth from the last ground, and whether it ends the run (below). |
| `WalkRescue` | `stands(…)`, `next(…)` → `Step`, `tick(…)` → `forward/left/jump/sneak`, `toKnownCell`, `toWay`, `ban`, `giveIn`, `price` | The way out of a stall (below). |
| `HopScan` | `HopScan(cells, path)`; `step(…)`, `best(progress, pace, gear, late)`, `prepareTicks`, `covers` | Looks ahead along the path (20 blocks, a launch point every 2.5, every block right before water and in it) for the warp that covers the most path per tick, a few tries per tick; for each how far past its launch point the target stays in sight (`Launch.last`). |
| `WalkWarp` | `over(edge, direction, …) { from, to -> }`, `price` | A warp of the Aspect of the Leech as a move of the search itself ([below](#in-the-rift)). |
| `EtherwarpWay`, `WarpGround` | `EtherwarpWay(cells, start, map, gear, field, walk, flood, leaps, run, skip, banned, feet, budget)`; `to(goal)`, `out(goal)` → `WalkPath.Raw` or null | The way by up to three etherwarps to a goal, or out of a place, that no way on foot leads to or out of ([below](#where-no-way-on-foot-leads)). |
| `EtherwarpHops`, `EtherwarpStep` | `find`, `findTransmission`; `beginRunning`, `tick` → `Landed`/`Failed` | Which path cell a warp reaches from a point; one warp from the hotbar key to the landing. `Hop.replaces`: in place of a climb, a leap or a drop of the way, so it is needed however little it saves. |
| `TravelRays`, `Transmission`, `Autostep`, `TravelKeys`, `PlayerCells` | | Where feet stand, where a transmission lands, the talisman's full-block step, which keys push the feet a way, other players as walls. |
| `WalkKeys` | `activate`, `deactivate`, `forward/back/left/right/jump/sprint`, `playerPressing()` | The movement key states while a bot walks (also the Auto Miner's short steps while it mines, `AutoMinerBodyMoves`, never while a walk searches or runs) (`KeyMappingMixin`, after the Hideonleaf bot, before `AutomationInput`); `playerPressing` reads the player's real keys (`KeyMappingAccessor.xclipsenRawDown`). While it is active only its own `sprint` starts a sprint: no double tap of W (`ClientPlayerEntityMixin`), no Auto Sprint. |

### Climbs and leaps

A path's `ownAt` is the first cell a climb or leap leads to. The follower walks the way up to there (`WalkPath.walked`), then a
`MoveDrive` has keys and camera (phase `MOVING`) until the feet stand on that cell, and the walk goes on from it. A new way, a new
goal or changed attributes wait until then. When a drive fails the step is banned for the trip and the way is planned again from where
the feet land; after a leap its neighbours over the same gap too (`MissedLeaps`: 3 cells at either end), until nothing else leads on.
Events: `CLIMB`, `LEAP` (start, done, failed).

- **Climbs** go along one column of ladders or vines, up from the floor or the middle of it and down through its side or over the
  edge, at 8.5 ticks a block up and 6.7 down, 10 and 25 more for getting on and off. So a ladder is taken where the way round is long.
  Before one a warp past it is tried.
  - The camera is at the wall before the feet go, and stays there. A ladder that goes on below the feet beside it takes a step aside, W
    climbs at once; only over the edge of a hole the feet sneak.
  - No key of it leads over an edge: on the floor every tick is looked at ahead (`ClimbDrive.runsOff`), and where the body would
    leave the floor elsewhere than into the column, sneak holds it. W is up as soon as the feet are beside the column; on the floor
    they go back into it first, in the air the climb has failed two ticks later. On a rung at the floor a side key takes them to the
    middle while W goes to the wall: the camera leads W up to six degrees aside, out of the column from its side.
  - Where nothing is under the lowest rung the body does not slide off it: up over the edge of a hole the jump key climbs until W has it
    at the wall, down to a floor beside the last rung it goes over to that sneaking.
  - Off to a floor beside it `ClimbDrive` turns to it on the ladder, a little before its height, and walks off with W: no S, no
    sneaking, no hop. The jump key only climbs on in the air, where nothing is in front of the feet to push against.
  - **With an AOTV and mana** a climb goes by transmission where that is quicker (`ClimbWarps`): up from 2 blocks, down from 3. From
    the floor in front of the ladder, from the edge over it (up to its middle, without sneak) or from a rung the camera turns once up or
    down the column, 1 to 36 degrees beside the upright, and the click waits until it is there. The body lands in the middle of the column,
    the rung holds it, and the next one follows without another turn; the last blocks and the way off go by hand. While a click is on its
    way the keys climb on, after a landing with the jump key until W has the body at the wall: before that it would slide down. Every
    landing is checked at the click, with both close-floor outcomes (`Transmission.landingCell`): on a rung, on the floor at the end or,
    where W leads straight on over the wall's edge, right over the top rung; about as far as planned, nothing else. Out of mana, refused
    or without such a landing, it goes on by hand.
    An open trapdoor within reach of the crosshair would take the click: past that by hand too.
  - The plan takes the cheaper of the two (`WalkClimb.ticks`, with the mana there is), and so does its guide. Narrow shafts the feet cannot get into over the
    edge are open to it that way.
  - Assumed, not measured on Hypixel: a body put onto a rung in the air holds there at once. Whether an etherwarp's ray stops at a ladder is
    not known either, so the walk's etherwarps go past none (`LadderRays`).
- **With an AOTV and mana** a leap costs three times its time (`Traveler.WARPED_MOVES`) and has to save three times as much, because warps
  go past most of a longer way round. A climb costs one and a half times its own (`WARPED_CLIMBS`): its own warps are in its price
  already. That only chooses between known ways. Against a way on through the world that is not loaded, or an end beside the goal,
  they count with their plain time (`WalkSearch.dearer`).
- **Leaps** go straight in one of the eight directions, as high and far as the body jumps now (`LeapReach`: Speed, Jump Boost,
  gravity): with Jump Boost IV up to four blocks up, at Speed 400 over gaps of 6 blocks, 10 with Jump Boost IV. What the feet can step up
  or walk down is never jumped.
  - Only where a miss does no harm: under the flight and a block beside it lies a floor at most 10 blocks (and no deeper than the safe
    fall distance) below, without lava, fire, water or anything unloaded, from which the feet get on.
    The landing itself is never so deep that the fall from the top of the jump does damage (2 blocks below the edge with vanilla's body).
  - The search looks for leaps off a cell only when nothing cheaper is left and the way on foot is over 1.5 times the
    straight distance, and a leap has to save 15 % of that distance and 20 ticks. Before one is taken the body flies it from the
    middle of its first cell and from 0.2 around it (`WalkMotion` with the keys the drive will press), so the first try works: vines on
    the way would hold it, from beside the landing it has to get onto it, and it never gets under the ledge it is to come up on.
  - On the client's thread only what may have changed since the plan is looked at again (`WalkLeap.planned`): the floors under the
    flight and one flight. When they are off the feet run on while the next way is planned.
  - On the last blocks of the run (7 ticks and 1.5 blocks before the start) the camera turns to the landing (`LeapDrive.aim`), as soon
    as no corner is left before the start: at most 35 degrees aside of the way as long as W carries the feet, all of it once they only
    slide on. So nobody stands at the start to look round first.
  - `LeapDrive` takes over on the run (`joins`), flies every tick of the run-up ahead, jumps at the one that comes down nearest to the
    middle of the landing and corrects in the air with the keys. The camera may still be up to 25 degrees off: the flight turns with it as
    it does in the game, before the body moves in each tick, and has to land with a slow turn and with a quick one. It also has to land
    from 0.1 blocks further back and to either side (nine of ten flights stay that near to the one flown ahead); a tick that only just
    clears an edge is taken when there is no other and the camera rests. A wall on the way up ends the sprint in the flight as in the game, and
    pressed against one at the take-off the body begins none. Neither the run-up nor the flight touches anything harmful, with the
    body's width and on the turn of every move from one axis to the other too (`WalkEdges.meetsHarm`): beside a campfire (lower than a
    step, so the feet would run up onto it) the walk goes on along its way until the line is free.
  - When no tick is good it stops at the edge, held by sneak, goes back and jumps from a stand, once the Autostep talisman's step is
    back after the sneak; when no jump is good from there either, one more sneaking step brings it to the middle of the start, and
    then it gives up. Past the edge already sneak holds nobody: there it jumps when the tick before meant to. Sneak also holds the
    feet over a step down on the way back: where the start lies a step lower it lets go for one tick, and where no step leads there
    or something harmful lies between it gives up at once.

### Sprint jumps

In the air the keys push the same at every Speed, so a slow run gets on faster in sprint jumps, as players do it: 0.36 instead of
0.28 blocks a tick at Speed 100, about 5 % more at 120, less from about 135 on.

- **Whether at all** (`WalkPhysics.sprintJumps`): the body's own speed, jump strength and gravity fly rows of two to four jumps on level ground.
  The shortest one that gets 5 % further than the sprint is what the walk needs room for. That ends at about Speed 120, with Jump Boost IV
  (longer flights, no more push) before that. Fast players walk as ever.
- **Where** (`WalkPace.jumps`): the row is flown ahead with the walk's own keys and camera. Every jump has to land within 0.45 of the way at
  about the same height, past nothing it bumps into, and the whole row has to be 5 % faster than the sprint from where the body is.
  The way is ground to walk on up to 2 blocks past the last landing, without a turn over 20 degrees, an edge beside it or something
  harmful near it, and does not end there (`WalkFollower.roomToJump`, `WalkView.room`). So keys that go up
  anywhere in a flight (`pause()`, `stop()`, another plan) still land on the way. Under a ceiling so low that the body is down again
  before a held key jumps again (10 ticks) there is none.
- **When** (`WalkSteering.sprintJump`): on a sprint straight ahead with the camera along the way, no warp being aimed, and no pad or
  portal within 12 blocks (`PadGuard.isNear`). A row begins with two good jumps at least and is asked for again at every landing. The
  key stays down through it and goes up in the air before the last landing. With an AOTV there are none: its warps begin on the ground.
- **What a module sees of it:** a flight lasts 12 ticks (21 with Jump Boost IV), `player.onGround()` is false meanwhile, and a
  `pause()` in it comes to rest up to 3 blocks further on. One that needs the feet on the ground soon sets `Traveler.sprintJumps = false`:
  a flight ends as it began, and no other follows (Mob Killing does near its target). To the server it is vanilla's own jump key, no
  other packet.

### Water

A cell of water is a cell of the way like any other, at the surface only: nobody walks under water, but a trip may end on its
ground ([below](#on-the-ground-under-water)). Feet in one block of water wade, over deeper water the body floats with the head
out; a lily pad is a floor. A way goes into water beside it or as deep below as a drop may be, and out where vanilla lets a
body up: a step or a jump from the bottom, else onto a bank at most 0.87 over the surface of still water. Off the edge of a
stream, a waterfall or a pool in the air it drops like off any edge: the body swims to the middle of the open side and out over it.
Down through water there is no way, not even where it is one block thin with air below: the body floats on it. So a pool with
higher walls all around is no way out, and a goal in the water is one.

- **Price.** In water Speed counts for nothing: a block takes about 9 ticks floating, 10 wading and 5 sprint swimming (from 10
  blocks on, as the body has to get under water first), and the bank 10 more. At Speed 400 a detour of up to 60 blocks on land
  is therefore quicker than a pond of 5. With an AOTV and mana water counts as land plus 8 ticks for the warp; the way found
  then has to have that warp over it, one the walk would make (`WaterWay.again` asks `HopScan` from the bank: as far as a warp
  has to get, and none onto the last 16 blocks of a leg), otherwise that water gets its real price and the search runs again,
  at most three times. What the body would spend in water a warp saves (`Hop`, `extra`), so warps go over water first. They
  start on the bank or in the water, what is swum up to there counted, and land on dry ground.
- **Keys.** Forward goes where the camera looks and waits for it, over the last block the side and back keys do their part;
  the jump key is held to float, on a long stretch the body dives and sprint swims. With less than 2 s of air it comes up and
  swims on once it has breathed; from deeper than 2.5 blocks (a plunge) it comes straight up first. `afloat` counts as
  standing for everything that waits for the ground. A body under a lid (a ledge, ice, lily pads) first goes to the way up
  beside it (`LiquidCells.wayUp`) until no part of it is held down (`pressed`), and nothing is planned until it is there.
  Hypixel's own ways to push or hurt in water are not known.
- **By accident.** Falling into water ends no trip and no fall counts, however deep (onto the dry rim beside it, it does); on the
  way down the keys are up as in every fall. The way is planned again from the water, at most every 10 ticks.
- **Stuck in the water** the steps of the [recovery](#recovery-never-stuck) are the same but the jump: back or aside with the
  jump key held to stay at the surface, never sneaking, and a hop from there.
- **The end.** A goal given up under water is `FAILED` only once the head is out of it (`Phase.SURFACING`, `RUNNING`), so the module
  does not let go of the body down there. It fails at once when the air does not last for the way up (`LiquidCells.ticksUp`)
  and for a failsafe. `stop()` always lets go at once. A module that ends its run by itself, with the player maybe away, calls
  `StayAfloat.begin()` after it: the body comes up and stays at the surface until the player presses a movement key or opens a
  screen, or another module starts.
- A goal out of reach is approached on dry ground only, and `OreSpots` mines from no water. A leg may end in the water: the
  body floats there until the next one is planned.

### On the ground under water

A goal cell on the ground under water (`LiquidCells.ground`: floor, room for a body, open water up to the surface, at most 12 deep,
no current that pushes) is a place to stand and stay, as for fishing in a hotspot. The way goes over the surface to the spot above it.

- **Down.** There `Dive` breathes in if need be, lets the body sink with the sneak key and stands it within 0.25 blocks of the
  middle of the cell (`Phase.DIVING`, `RUNNING`), then `ARRIVED`. In water one deep, head out, it just stands there. The
  module goes on calling `tick` while it is there, and leaves camera and keys alone while the status is `RUNNING`. Carried
  under a lid beside the cell it comes up over the cell, not at the nearest other water. On a lily pad or a rim beside it one
  tick of a key may take a fast body over all of the cell, so there it presses only towards the middle and lets the slide run out.
- **Air** is read from the player every tick, by how it really falls (`AirGauge`): Respiration, Water Breathing, a Conduit or
  whatever Hypixel does count without being known. While `ARRIVED`, `airLeft` says how many ticks are left on the ground,
  `null` = no hurry. The event `AIR` comes 3 s before it goes up; then it does so by itself, `RUNNING` until it stands on the
  cell again. 2.5 s of air beyond the way up are never planned with. With vanilla's 15 s it stands 11 s in water 3 deep and is
  back after 4 s; 12 deep 5.5 s and 8.5 s.
- **Pushed off** the cell it comes back, by the way over the surface when it is more than 2 blocks. Carried off a goal on land
  or in shallow water into deep water it goes back there before the air is up.
- **On.** The next goal needs nothing special: the way begins at the surface over the feet, and once the eyes are out of the
  water it warps where that is quicker than the bank.
- **Where to fish** (`FishingStands.find(cells, Spot(x, z, surface, radius, lava), players)`): the cells on the ground inside
  the circle, not deeper than 4 blocks where some are not (from there the breaths take little of the time), none within 2
  blocks of another player, each with the look of the cast (`Bobber`, vanilla's `FishingHook` computed ahead); dry floor
  around it, up to the very rim, for lava and where the ground is no place to stand. A bobber floats up from under water:
  cast at 80° or steeper down it rests at the surface 1.27 blocks in front of the feet, never at them, so the look is towards
  the middle. Travel to `TravelGoal.AnyOf(FishingStands.cells(stands))` and take the stand of the cell under the feet.
- A pool with no way on foot in or out stays out of reach: warps are only planned along a way that can be walked. Two circles
  of the Torrhus Canyon at (-649, 102, 170) and (-652, 102, 163) lie in such a basin.

### Lava

No way leads into lava, and none is planned over it. A body falls into it all the same when a ledge is
missed (on Hypixel neither mobs nor players push it). What counts is where a fall ends: a column beside the feet that is open down to lava, at most 30 blocks deep
(`LavaEdges`), a lake at the feet's height as much as one under a bridge.

- **Distance.** A cell with lava or fire right beside it costs 1.5 blocks of way more (`WalkCells.penalty`), so a way keeps to the
  other side of a path along the lava, and a rim that is all there is, or much shorter, still is a way: the walk holds its line
  there (`WalkEdges.RIM`). Between something harmful and a wall it costs twice as much: there is no room to keep away, and the way
  around is quicker than creeping through. Lava further down costs as much as any other edge. No warp lands right beside either,
  and no leg ends there.
- **In it** (phase `LAVA`), or falling past every step with only lava below (`WalkFalls.depthAt`: a step down that has landed counts no more when a leap begins right after it): everything else stops. An AOTV in the hotbar with
  mana for it gets the body out, **also when the options say no warps**: those are about travelling, this is an emergency.
  `LavaRescue.aim` looks for the click with the least turning (an etherwarp or a transmission onto dry ground, or straight up to
  aim again from the air; the next time leaning to the side, out from under what is above), about 10 ticks from the lava to the stand. A shore the way goes on from comes before a rock in the lava.
  The camera turns to the middle of the angles that lead out there, not to their rim, and stays on that point however the body bobs
  and drifts, until a click there leads to no dry stand any more or was turned down; only the way straight up is given up for a
  stand. Until the click, or without an AOTV, the body swims to the next
  bank (`shore`, up to 12 blocks): the keys lead there whatever the camera looks at, with the jump key held. A click that got no
  answer within 12 ticks or was turned down is not tried again.
- **Afterwards** the feet stand until nothing has hurt them for 25 ticks (fire hits every 20), at most 100, then go on with what
  was interrupted, back onto the old way. The goal is given up (`LAVA`) with less than half the health, after a second fall within
  2 minutes (the same trap), and when nothing leads out.
- **Nothing leads out** (`LOST`): 10 ticks bring neither a click nor a bank. With `TravelOptions.scrolls` the trip's one way out by
  `/warp` goes at once ([travel-warps.md](travel-warps.md)); until it lands, 30 to 50 ticks later, the body stays at the surface with
  the jump key. Without one, it is the alarm.

### Recovery ("never stuck")

- No progress along the path (0.15 blocks) for 16 ticks is a stall, 60 in a cobweb, and after 8 already for feet that stand
  with the keys up and nothing to wait for (not at an edge they sneak at before they creep on). Going to and fro on the spot is one too. A way that is only slow is none: a body
  pushed back by 0.6 blocks that walks up again counts as getting on (once, the second time it goes to and fro), and ticks do
  not count in which the body rises or falls, the feet stand for a turn of the camera (more than 20 degrees left), a warp is
  being aimed standing or a teleport just came. 60 ticks without getting further than ever before are a stall in any case, also for feet
  that hop on the spot; only a real fall does not count. A body that floats is slow and bobs: 40 and 150 ticks there, and none
  count while it comes up or waits for the camera to come round. Within 1.3 blocks of the end on the last walk segment it counts as
  arrived. Otherwise `WalkRescue` says what is tried, one after the other while the stalls are less than 3 blocks and 10 s
  apart, each followed by a new plan:

  | Step | What the keys do |
  |---|---|
  | `BACK_OFF` | 2 ticks nothing, then one step of about a block away from the way (a single tap at Speed 400, 6 ticks at Speed 100); not without room or into something harmful. In a cobweb the shortest way out of it, through up to 3 blocks of webs, on until the body is free; not where it would come down in something harmful or in nothing |
  | `STEP_ASIDE` | 2 ticks nothing, then such a step sideways and a little back, to the side with more room |
  | `HOP` | standing, an etherwarp or transmission onto the furthest cell of the way in reach (at least 4 blocks on) |
  | `JUMP` | only when no teleport helped: a little back, then a jump forwards and to one side; not in water or cobwebs, under a low ceiling or towards a hole or something harmful |
  | `WARP` | with `TravelOptions.scrolls`, once per trip: the feet stand for a `/warp` on the same island (`TripWarp.stuck`, `docs/travel-warps.md`) and the trip goes on from there |
  | `ALARM` | the goal is given up (`STUCK`); the bot stops with its alarm or chooses another goal |

  Without a `/warp` the steps on the feet run once more, to the other side, before the alarm. The camera stays where it is;
  lengths vary a little, sides are drawn. Near an edge the feet sneak.
- Before any of that, after 6 ticks against a lip of at most 1.25 blocks that no step but a jump gets over, the feet jump once; not while they slide along it.
- The step the feet stalled on costs 60 ticks more in the next plan (whatever is tried first), so a near way around it is taken and a far one is not; when
  they stall there again it is banned for the trip. When no way leads around it, or only one that gets no nearer, it is allowed
  again at that price. Back onto the way they go only behind that step. After 12 stalls without the way getting 8 blocks shorter only a warp is tried.
- When such a step ends beside the way on a spot where no way begins (a ledge), the feet go straight to the nearest cell they
  came through that a clear line leads to (floor all along, nothing harmful, no drop deeper than a planned one) and plan from
  there. A cell they did not get to, or were held back from by something harmful, is not tried again.
- Losing health twice within a second while standing asks for a teleport first; without one the steps on the feet follow in their
  usual order.
- Every tick of these steps looks ahead like the walk does (`WalkMotion`, until the feet stand again): keys that would end in
  something harmful or in a fall deeper than the planned drops go up, or go on sneaking where that is safe. A jump that no longer
  lands well is not begun.
- A stall with another player's hitbox within 0.8 blocks ahead (event `PLAYER`) plans the way around them instead: their
  body's cells count as walls (`PlayerCells`) until the next leg or goal, straight on when there is no way around. Held up
  again within a block of there it is a stall like any other: a step back or aside, then around them. A bot stops when a player stays in
  the way (`PlayerInWay`, `docs/bot-safety.md`).
- Off the path by more than 1.6 (2.6 on ice, 4 with a clear line onto the path ahead: a cut corner), a fall more than 1.5
  below the path, or a trip far over its planned time replans, back onto the way when it is near ([above](#how-a-trip-works)). Off the path a second time within 16
  blocks they stand for it, and from the third time on the step they missed is banned (a drop into a hole one block wide, run
  over again and again). Without a walkable cell under the feet (a fence, a head, inside a cauldron) they go straight to the
  nearest one within 2 blocks, in the air it waits 10 ticks; after 8 such tries only a warp is tried. A trip or a survey that
  begins on such a block (in an open trapdoor, at the foot of a ladder) starts the same way, from the cell they come to, and in a
  cobweb from beside it. More than 6 replans within 16 blocks, those after a stall not
  counted, give the goal up; further on the count starts over.
- Attributes: step height, gravity, jump strength, safe fall distance and fall damage multiplier are read every tick
  (`WalkPhysics`); the Autostep talisman's full step counts for planning through sneaks (`Autostep.Tracker`: Hypixel drops
  it while sneaking, so every etherwarp would otherwise switch it off). Right after a sneak the feet walk against such a
  step until the height is back, without the jump key; an etherwarp that would land right in front of one counts 4 ticks
  more (`HopScan`). Only 10 unsneaked ticks without the height count the talisman as off. A change of the steps or
  jumps they allow plans the way again at once, less depth for drops only when one ahead is too deep now.
- A fall of more than 4.5 blocks that does not end on the way (a planned drop and a hop down a slope do): keys up until the
  feet land, then the way is planned again from there. The trip ends (`FALL`) only when it hurts badly (9 half hearts: 12
  blocks with vanilla's body), lands in something harmful, or is the second one with damage within 60 s
  (`WalkFalls.stopReason`; also in another trip). The `FALL` event carries position, start, segment, camera, speed and
  landing.

### Drops

- **How deep.** A drop is planned as deep as the body takes it, read every tick, nothing assumed: free up to the safe fall
  distance (`minecraft:safe_fall_distance`, one block more per level of Jump Boost where the attribute has it not yet) or up to
  3 + 5 blocks per level of Feather Falling on the boots, whichever is more. Below that every block costs the fall damage multiplier, less 5 % a
  level (wiki). A planned drop may cost 2 half hearts of vanilla's 20, with less than half of the health left none. 53 blocks (Feather Falling X) are
  the most in any case. So: 53 with la's boots; 5 with vanilla's body, as in the Rift, 3 when hurt. A body with so
  little gravity that the fall would take longer than 55 ticks plans none as deep.
- **Where.** See `WalkCells` above; never through vines, and into water as deep as onto ground where the way goes on in it
  (`LiquidCells`). Without any way to the goal the walk does not go down where
  the feet could not come back up (`WalkSearch.partialPath`).
- **When.** The price is the flight in ticks less what the body flies on meanwhile (at Speed 400 a drop of 3 costs 4 ticks, one of
  50 about 30), and 15 ticks per half heart. So stairs beside a small drop are taken where they are quicker.
- **How.** The run goes over the edge without stopping. The look ahead (`WalkEdges.slide`) decides how fast: the keys stay down as long as the flight, without keys
  or steered (then within a block of its landing), ends on the way or up to 2 blocks beside it with a straight walk onto it, from a step or two higher ground too; else
  the run slows down before the edge, also where it would carry over a hole the way goes down. A step above the drop that keys up would stop on is no landing, so the run
  goes on over it, straight over the landing until the whole body is past the edge. Nor is a ledge beside the way half way down, even when
  the feet would slide off it (ice) and come down on the way after all. Too fast for the landing at the edge already, the back key
  brakes on the last ground. In the air the keys push back or aside to
  the landing only where the feet would miss it (`WalkEdges.fallKeys`). Where a ledge sticks out over the way below, the aim is up to a block in
  front of it, and never at a point with a ledge beside it (`WalkFollower.landing`). Where a block beside the
  landing would hold slow feet, they go across to its middle first, and against a wall right behind it down beside them. In front of a hole one
  block wide (`WalkFollower.hole`) they aim at the middle of its landing, not over it, and where the slide alone goes down it the keys go up: one
  more step would lead past it, to and fro.
- The Auto Miner's steps inside a vein and `survey` plan no drops of more than 2 blocks (`withDrops`).

## Warps

1. `HopScan` looks along the path ahead for launch points: an etherwarp (`EtherwarpHops.find`, sneaking eye) that saves
   at least 12 blocks, or an instant transmission (`EtherwarpHops.findTransmission`, 8 + Tuned Transmission blocks, a
   landing under both of Hypixel's close-floor outcomes) that saves at least 7, each only when 3 ticks faster than running. Steps,
   drops and soul sand it skips count as what they cost the search (`WalkPath.slowed`): a block up a stair takes two ticks, not one. A bend counts too, about
   4 ticks for a corner of 90 degrees at Speed 400: up a spiral staircase a run is half as fast as straight on, and small warps are worth it there.
   A warp the view has to turn for by more than 15 degrees, to its target and back onto the way behind the landing, has to be 6 ticks
   faster still (`HopScan.TURN_TICKS`); between two warps in a row it counts from target to target. So where small ones would
   follow each other to and fro the feet run and the view rests, along a straight tunnel they stay. One that stands for a climb, a
   leap or a drop of the way (`Hop.replaces`) never pays for its turns.
   It looks every 2.5 blocks, every block before water, and from every edge a jump or drop of the way begins at: often only that spot
   shows the ground below. What the way takes longer for on steps, drops and bends before the launch point counts when it chooses between them.
   A floor block far off on level ground shows only its top, too flat for a robust aim: `EtherwarpRays.grazes` knows that from two
   cells, before up to 36 rays look for one (they made the longest ticks on the client thread).
2. `EtherwarpStep.beginRunning` starts as many ticks before the launch point as hand and turn need (`HopScan.prepareTicks`,
   `HumanRotation.ticksFor`), at the blocks the feet really cover per tick by then (`HopScan.covers`). The motion a body keeps
   for the next tick (`deltaMovement`) is only 0.546 of that: planned with it, every warp began half a turn too late. One from
   below a planned drop starts when the feet are over its edge. The keys go on along the path; the camera follows the aim, a random robust point drawn per warp, but until the feet will be at the
   launch point it stays within 40 degrees of the way (`EtherwarpStep.along`): beside a view on a warp's target the feet run on
   only as long as the way is at most 45 degrees off it (`WalkSteering.AIMS_BESIDE`), and would stop short of the launch point,
   the target still behind the corner. A transmission clicks at full run without sneak; an etherwarp sneaks at the end
   and clicks while creeping. An edge holds sneaking feet and turns their slide along itself; where that would end
   in a cactus or a fire beside the way they brake (`WalkSteering`).
3. It clicks once the ray from the exact eye hits robustly with both the rotation the server has and the camera's, after
   0 to 3 ticks (`clickDelay`) and at least 5 to 8 ticks after the last warp's click (`clickGap`). The crosshair guard
   checks once more when vanilla consumes the click. The feet stand for an etherwarp only where another step would lose sight of
   its target (`Launch.last`, and every tick from the eye itself), when the creep does not get there (10 ticks without a
   hit), and after a dropped click.
4. When the target is not to be had from where the feet are, the same turn goes on to what they reach from there
   (`Traveler.insteadOfHop`): for a transmission from the launch point on with every step (a run covers up to four blocks until
   the click may follow the last one), for an etherwarp once the target is not visible from where the feet come to rest, or 6
   ticks of standing feet that could click hit nothing. Where they come to rest is known as soon as the keys are up at the launch
   point (`EtherwarpStep.rests`). A gate, button or lever that would take the click is no matter of waiting: once the camera is
   on the aim it counts at once. Without another target the warp is dropped and the feet run on: they never stand for a warp that
   does not come.
5. In flight the rest of the way is planned from the landing cell, and the next warp on it. The camera turns there at once, to
   the warp's target or to where the walk goes on, and sneak stays down between two etherwarps. The keys stay down through the
   landing: the tick that sees it steers along the rest of the way already. The first step there is still made with the keys of
   the flight, half a block at Speed 400, and a landing may be up to 2 blocks over its floor, where nothing brakes that step. So
   each tick of the flight looks where those keys would take the body from the landing cell (`WalkSteering.landsOn`), and once
   they would take it off the ground they go up until it is down. For an etherwarp whose target is gone a step further the
   feet land standing too, and so they do where the way ends with the warp: the run in the keys would carry them a block past it.

A landing on another path cell is fine for a transmission, and one beside the end of the way too: when the goal is only that cell
(`AnyOf`), the last step is on foot. One off its cell but within its range + 2 blocks plans the
walk on from there (`elsewhere`), and so does an etherwarp that lands on another block along its click's ray
(`EtherwarpRays.landingOffRay`); anything else is a foreign teleport and a failsafe stop. A click the walk gave up keeps
explaining its teleport for 30 ticks (`TravelState.lateWarp`), and "There are blocks in the way!" ends a
transmission's wait only after 12 ticks: Hypixel says it for a shortened transmission too, before the teleport (live
2026-12-20). Events: `WARP` (etherwarp), `AOTV` (transmission).

- Snow (live 2026-12-20 and 2026-12-24, four failsafe stops): Hypixel's etherwarp ray stops on every snow layer, a single
  one without collision too, and the player lands on top (feet at snow y + 1.05) and drops onto it. `WarpBlocks` therefore
  lets no snow layer pass, and `EtherwarpHops.floorTarget` aims at the snow itself (`EtherwarpRays.coverOf`) when the walk
  cell holds one or two layers.

### Where no way on foot leads

A ledge, a tower or a room without stairs: the walk's own warps only shorten a way that is there. With `TravelOptions.warpWays` a trip
that would end with `NO_WAY` (`Traveler.noWay`) looks once more, for a way by etherwarps (`EtherwarpWay`), before it is given up. As
long as the goal is not loaded it comes nearer on foot first, as every trip does.

- **The search** comes from both ends. A `GoalField` backwards from the goal says which places lead to it and how far it is from there (first without leaps: a field takes
  more of them for possible than there are), and a `WarpGround` where the feet get to and what that costs. That goes on in steps of 4,000 cells, on foot alone at first
  and only then over the leaps that lead onto new ground: a search that flies every leap takes ten times as long. After each step rays are cast from the new places,
  one every 3 blocks: at the 24 landings right at the goal, and from each at the 12 nearest to it (of a wide ledge only the rim shows) and at 6 cheap ones. Before the first
  leap is looked for, and once more when all the ground is known, every cell of it looks at those at the goal: some show from a single one. What counts is the walk to the launch point, the warp (with the time to stand for it) and the walk
  behind it. A hit has to be one `EtherwarpStep` can click: in range (as the item says), no grazed edge, a robust aim, also a quarter block beside the middle of the cell if
  there is a choice; from the cell the feet are in, from right where they stand. No warp begins beside lava, none lands where the walk's own would not (pads, harm, lava
  beside it), and a `WalkSearch` has to find the way from the landing to the goal, on foot where the field on foot leads there and with leaps only else: the field may be wrong.
- **A few in a row:** when none hits, the places that see a landing and are not reached on foot are the goal of the next field, up to three warps in all.
- **Out again:** where nothing leads out of the place the feet are in (fewer than 1,000 cells, so nothing is waited for) and the goal is not in sight, the same search goes to any
  place from which a way leads out of the loaded world (`EtherwarpWay.out`), and the trip goes on from there in legs. A drop the body survives is a way on foot
  and needs none of this. When there is no such warp either, the trip takes its `/warp` out, with `scrolls`, and only then it ends.
- **The way** it finds is one like any other, its warps moves of the kind `WalkWarp.WARP`: the feet stop where one begins, wait up to 10
  seconds if the mana is not there, and click (`Traveler.hopPast`), or click on the run before. A walk ends up to a quarter block beside the middle of its cell. When the aim is
  not there, the trip looks for another one from right there. A warp that is refused or lands elsewhere is not tried again. Five looks a trip at most.
- **What it costs:** up to 2,500,000 rays on the planner's thread, a cell of a search counting as ten, or three seconds, for the way to the goal and the one out together. The
  feet stand meanwhile. What it finds is right; what it does not find may still be there, as places are tried in steps, those next to the goal first, also for leaps.
- **How far it gets:** of 61 Fairy Souls on twelve islands that no way on foot leads to but a warp or a few should, the offline walker gets to none without the option and to 54 with it
  (2026-12-29). Half of the looks took no more than 3 ticks, three of four less than a second, the longest 3.4 seconds. For two of the other seven (Hub, Torrhus Canyon) the warp shows only
  from the very middle of a cell, where the feet do not come to rest: the aim is gone at the click. For four (Crimson Isle, Galatea, Spider's Den, the Park) the look
  ends without a warp. In the last one (the Park) it warps out onto a
  block that only leads back in: for the way out the field alone says that a place leads on, no search from the landing checks it. Then all five looks go by, about 20 seconds.

### In the Rift

No AOTV works there (`noAbilities` in `pads.json`), only the Aspect of the Leech: `AotvItems.findLeech`, a transmission of 3, 4 or 5
blocks for 60, 60 or 50 mana (the lore's cost counts first). `Traveler.readAotv` takes it on `THE_RIFT` alone; hand, camera, click,
guards and landing are those of every transmission, and its teleport is the traveler's own.

- **Where it lands** (eight teleports of tier 2, live 2026-12-28, all met exactly; `LeechTransmissionTest`): as an AOTV's
  transmission with a range of 4. The point 4 blocks from the standing eye along the look gives the cell, the feet come to its
  middle at a whole height, one block lower when that is free. So it goes up two blocks and more when the look does, and it may end in the air. The
  server answered about 4 ticks after the click and takes all speed away. None of the eight met a wall: that it is cut short there as
  the AOTV's is assumed.
- **What it costs:** of 100 mana 2 come back a second, so 60 take 30 seconds. A fifteenth of that, 40 ticks, is the price of
  a warp beside its flight (`WarpGear.manaTicks`, `Traveler.MANA_SHARE`): it has to save about 15 blocks at the Rift's speed. The way is planned for the feet
  (`WarpGear.isRare`): no water, climb or lead of a chained warp counts on it.
- **Where it is used:** `HopScan` still finds the one that cuts a corner of the way. But up a ledge or over a gap the way on foot
  mostly begins somewhere else, so the search takes it as a move of its own (`WalkWarp`, one on a way): from a standing cell up to
  three blocks before an edge or a wall, onto a cell behind it, when all of the feet's places in the first cell reach it. The feet
  stop there and click (`Traveler.hopPast`), or click on the run before. Without the mana by then, or refused, another way is planned.
- After a warp there is none until the action bar shows what it left (`AotvMana.isBehind`); with a `manaReserve` that goes for the AOTV too.
- A goal that only two warps lead to, or one without the mana for it, is `NO_WAY`.

## To an NPC

`/xclipsen path <npc>`, in short `/path <npc>`, walks and warps to an NPC, also on another island, and stops next to it with a look at
it. It clicks nothing. No developer mode, no module and no settings: it runs only by the command, only on SkyBlock and only while no
macro runs. `/path stop`, your own movement keys, an open screen or a macro that starts end it, and the miners' failsafes do
(`docs/bot-safety.md`).

| Piece (`path/`) | What it does |
|---|---|
| `NpcList`, `Npc` | the 606 NPCs with their places (`assets/xclipsen/data/npcs.json`), and the search by name (pure) |
| `NpcVisit` | the walk to one of them: which place first, when it is over and with what (pure, behind `NpcBody`) |
| `NpcPath` | that in the game, and the commands |
| `PathBot`, `PathJob` | the run around it: traveler, failsafes, stops and hooks, also for `/xclipsen dev path goto` and `course` |

- **The list** comes from `scripts/npcs.py`: SkyHanni's island graphs, a few more places from NEU and the wiki, and by hand the other names
  of those SkyHanni calls by what they do ("Bank (Mage)" is Belanor) or misspells. The main lobby is left out. After an update of
  the two repos run it again and put their revisions into the licence files.
- **Names**: case and punctuation do not count. An exact name beats the start of one, that the start of a word, that any part. Among equals
  those on the island you are on count; are there still several, the chat lists them to click. "Rhys (Deep Caverns)" always means one.
- **The Rift**: its NPCs are found only while you are in it, and from there no other island is.
- **The way**: to the nearest of its places, on another island by `/warp` or through portals (`PortalTrip`). Once the NPC is loaded it
  goes on to a place at most three blocks from its head (five behind a counter), with nothing in between. An NPC is known by the name
  above it within 24 blocks of one of its places (5 where others share the name, like the Ticket Masters), or as the one who
  stands at the place itself, unless their name is another one of the list.
- **Not there** for three seconds: on to its next place, at the end "is not here right now" (events, quests, the time of day).
- **No way**: "No way to … from here" with the reason: a locked warp, a place no way on foot leads to, a visit a warp would end (the
  Rift, a dungeon, Kuudra). The walker rides no launch pads and no lift, so most of the Deep Caverns, half of The Park and parts of the
  Golemforge are out of reach.

`/xclipsen dev path status` shows the run, too: its state, the place it is on the way to, whether it sees the NPC, the trip and the guards.

## Developer commands

Developer mode only, on every SkyBlock island; they are not in the menu.

- `/xclipsen dev path goto <x> <y> <z>` travels to the feet block (the floor block works too) with the miners' failsafes,
  mouse lock and stop conditions (`docs/bot-safety.md`); the alarm is the Auto Miner's. A goal in a chunk that is not loaded
  goes by the remembered island, and by the block itself where nothing is remembered; its cell is settled once the chunk is there. Your own movement keys, an open
  screen or `/xclipsen dev path stop` end it. The chat says when it arrived or why it did not. On the ground under water it does
  not end there: it stays, goes up for air and down again twice (at most 3 minutes), says how long it stood and ends at the
  surface (`StayAfloat`). It refuses off SkyBlock, inside a Glacite Mineshaft and while a macro runs or gets ready; starting a macro
  ends it.
- `/xclipsen dev path course` measures with the same walker what it has to assume about Hypixel (`docs/testing.md`, "The course").
- `/xclipsen dev path status` and `record` measure your own movement (`docs/testing.md`). `status` also tells what is known of the island. A recording also runs during a
  `goto`. The traveler's log lines are `[PTDBG t=…] TRAVEL …`, uploaded by privat builds like a recording.

## Sim results

Trips without mining: `scripts/sim-travel.sh` (`docs/testing.md`).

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
  sneak and a walk back after a fall feel.
- `/xclipsen dev path goto`. In the sim (2026-12-25) it arrived on five trips, and `stop`, an opened screen, a foreign
  teleport and a goal nobody can stand on ended or refused it as they should. The player's own keys were not tried.
- Etherwarps where no way on foot leads (`warpWays`): whether Hypixel lands every one of them where the rays say, above all long ones up at the
  side of a block, and what it does with its mana in a row.
- Sprint jumps, sneaking a moment before the step at an edge, `Traveler.isShutIn` and the Leech's warp out of a closed hole.
- The island from before: which `mode` Hypixel names on each island, and an island that was rebuilt since its map was made.
