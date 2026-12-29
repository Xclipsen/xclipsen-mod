# Travel: `/warp` as a step of a trip

Hypixel's travel scrolls (`/warp forge`, `/warp camp`, …) for the bots, in `automation/travel`. A warp is a chat command the
player could type. Nothing else is sent, never more often than the limits below, and nothing outside a running bot trip.

| Piece | What it does |
|---|---|
| `Warps` (`assets/xclipsen/data/warps.json`) | the destinations: id, other names, island, landing, radius, what they need, `usable` (false: `crystals`, `garden`, `home`, `carnival`, and `rift`: nobody tried what `/warp rift` does to a visit that has already begun) |
| `WarpChoice` | pure: whether and which one shortens a way |
| `WarpLimits` | pure, one for the client: when one may be sent |
| `WarpReply` | pure: Hypixel's answer in a chat line; another player's line never counts |
| `WarpCommand` | one `/warp <id>` with its tries: `Rules.MODULE` for a module's own way to its start (the Commission Macro's `/warp camp`), `Rules.TRIP` for a trip |
| `WarpFlight` | pure: from the command to standing at the landing, by the position of every tick |
| `WarpMemory` | what is locked (per account) and what was measured (shared) |
| `TripWarp` | the rules of a trip and the interface for the traveler |
| `IslandTrip` | brings a bot to [another island](#to-another-island) with `Rules.MODULE`: choice, locked warps, lobby change, restart, loop guard |
| `PortalTrip`, `PortalWalk` | the same [through the portals](#through-the-portals) where no unlocked warp leads (pure), and the steps onto one in the game |
| `ServerRestart` | pure: whether Hypixel announced a restart of this server (chat, sidebar). The client feeds `WarpWatch.restart` all the time, for every bot; the miners' `CampReturn` has its own |
| `WarpObserver` | pure: looks on at every warp, also the player's own, by commands, chat and arrival, and teaches `WarpMemory` |
| `WarpWatch` | the client's side of it: the observer, the open Fast Travel menu, the last fight. Sends nothing |
| `WarpWorld` | what they see of the game, so the rules can be tested without it |

## In the traveler

`Traveler` has one `TripWarp`, used when the module says `TravelOptions(scrolls = true)`; so far Auto Fairy Souls, `/path <npc>`, `/xclipsen dev path goto` and the last stage of `/xclipsen dev path course` do.
It never moves the player; it says when to.

- **A trip begins** (`Traveler.beginScroll`, once per trip): `begin(goal, ticksPerBlock, wayTicks)` as soon as the feet are on their
  first way, so choosing costs no time. `wayTicks` is that way's time when it leads to the goal (without the AOTV
  with what the water on it takes), null when it ends at the border of the loaded world; then it is guessed.
- **Every tick** before the feet move (`tickScroll`): `WALK` changes nothing, the walk goes on under the choice and the command.
  `STAND` comes as soon as Hypixel says "Warping...": it lets go of the keys (in water it stays at the surface), drops a warp in preparation and plans nothing. `LANDED` forgets the way, what was seen and all trouble (`TravelState.warped`, event `SCROLL`) and
  plans from the feet for the same trip. `FAILED` ends the trip as `STUCK`, out of lava as `LAVA`.
- No etherwarp or transmission starts while a warp `isSent`.
- **Nothing works any more** (`scrollOut`: the last step of `WalkRescue` before its alarm, no way, too many replans, lava nothing leads out of): `stuck(leadsOut)`
  may take a warp out of it, one a trip, before that is given up. After no way on, only one that lands nearer to the goal than the
  feet are now counts, or any out of the room when the feet are shut in: fewer than 1,000 cells can be reached, as on a tower they cannot jump off.
- Chat lines go to `onMessage`, the check for foreign teleports asks `ownTeleport`, and a pause or a stop calls `cancel`.

**Landing at rest.** At Speed 500 one more tick of running and the slide after it are 1.4 blocks, and many warps land beside
something: `void` 0.7 blocks from a pad that leaves the island, `wizard` 1.5, `rift` 2.1, `barn` 2.5, `glowing` one block from a
ladder no way leads out of. So the keys are up before the teleport. The way from a landing keeps off the pads with `PadGuard`
(`docs/travel-pads.md`). If the pad list does not load, no warp is usable.

A module whose failsafe stops on a teleport or a server change opens its window while `Traveler.isScrolling` (`allowTeleports`) and
calls `adoptLocation` after the event `SCROLL`, as `PathGoto` does. In the Crystal Hollows it stops when the server changed, as what it
found belongs to the server.

## Rules

- **Choosing**, once when the trip starts: a way under 150 ticks is walked. Else each usable destination of the island costs 50
  ticks (after 5 own measurements their median) plus the way from its landing; the best one is taken if it saves at least 100
  ticks and a quarter of the way alone. How long a way is without a map is [guessed](#guessed-ways).
- **Waiting**: the player walks on the normal way until Hypixel says "Warping...". The command goes out after a drawn pause of 6 to 18
  ticks in which nothing holds it back, and not at all once the rest of the way is no longer worth it.
- **Limits**: no damage taken or dealt for 8 s, no monster and no mob's name tag (the one with health) within 8 blocks (Goblins and
  Glacite Walkers are player entities, as peaceful NPCs are), no open screen, no item on the cursor, not
  riding, 1 s after any command, 5 s after any warp (also the player's; 1.5 s after the answer that a destination is locked or
  unknown), 30 s after a trip's warp, 4 in 5 minutes, 20 in an
  hour, 1 per trip. The modules' own warps count for 4 and 20 as well. In the Crystal Hollows only a warp seen to keep the server.
  An `IslandTrip` keeps the 1 s, the 5 s, the 8 s after a fight and the 60 s after a refusal, but waits for no number.
- **Answers**:

  | Hypixel | Bot |
  |---|---|
  | `Warping...` | waits up to 10 s for the teleport |
  | nothing for 3 s | sends it once more, then walks on; a teleport is known as its own until 10 s after the last command, a late "Warping..." is waited for |
  | `Please wait N seconds between SkyBlock warps` | waits N + 0.5 s, costs no try |
  | `You haven't unlocked this fast travel destination` | locked for this account, next destination or the way on foot |
  | `Unknown destination` | off until the next connection, next destination |
  | `Couldn't warp you!`, or `You can't …`/`You cannot …` within 2 s | walks on, no warp for 60 s; the line is logged |

- **Arrival**: a jump of more than 8 blocks in one tick to within the radius and 4 blocks of height of the landing, then 3 ticks
  on loaded ground without a screen, then 4 to 10 ticks (drawn) of standing. After "Warping..." a jump to another place counts as
  well; two arrivals in a row at the same place replace the list's landing. Another island, a lobby or limbo ends the trip.
- **Stuck for good**: the usable destination with the shortest guessed way to the goal, whatever it saves, but never the one that led
  this trip here. It keeps every limit but the 30 s and waits at
  most 15 s for them, standing. In lava (`urgent`) it goes without the pause, and after 2 s of waiting it is the alarm; the hits of
  the lava itself are no fight. The second time on a trip or within 60 s, and without a usable destination, it is the alarm.
- **Locked** destinations are kept in `players/<uuid>.json` (`travelWarpsLocked`) until the Fast Travel menu shows them as
  unlocked, a warp there works, or a week is over. The menu also marks locked ones before a bot tries them.
- **Measured** values (landing, view, times, whether the server stayed the same) are the same for every account:
  `travelWarpsLearned` in `config.json`.

## Guessed ways

From the feet or a landing to a goal nobody has a map for: (blocks across + 3 × blocks of height) × time per block, from a landing 1.4 ×
that. The time per block is the straight run plus 0.3 ticks for bends, and 0.57 of it with the AOTV. The numbers are fitted to 7,700 offline
crossings (`scripts/cross-walks.sh`) at Speed 100 to 500. Two things no formula knows are in `warps.json`:

- `pockets`: 10 parts of an island the walker gets neither out of nor into, as boxes (the Glacite Tunnels, The Barn, the Void Sepulture,
  the top of the Deep Caverns, the five parts of The Park, the Restless Cave). To the other side of one the way is infinite: any warp
  that lands on the goal's side is worth it, and none that does not is taken. After a warp that led nowhere the boxes are not believed
  any more. They are fitted to everything the walker's own search (climbs, leaps, water, drops, pads as walls) reaches on the island maps
  from every landing, at Speed 400 and 100, with Jump Boost IV and without: no body gets across in either direction, and the
  boxes are wrong about at most 0.3 % of a part and 0.1 % of the island around it.
- `detours`: only a long way around leads from the one place to the other, counted as 300 blocks more, and in that direction only.
  From the landing `dwarves` to the peaks beside the village, from `camp` to the upper floor beside it, and in the Hub from
  anywhere up to the top of the Wizard Tower (stairs around it, then the ladder) and from that top to the hills beside it. At
  Speed 400 the median of these ways is 220 to 370 blocks longer than guessed.

Two ways exist in one direction only, and only for some bodies, so no list has them: at Speed 400 without Jump Boost nothing leads back down
from the top of the Hub's Wizard Tower, and without Jump Boost nothing up onto the Spider Mound (`top`). The search finds that
out. Up there a warp that lands nearer to the goal takes the trip out, and feet that are shut in take any warp ("Nothing works any more").

Checked with 2,097 crossings on 17 islands and the real walks from every landing to 36 goals each (Speed 400, way guessed):

| | Trips | Warps | Saved | Longer | No way from the landing | Not taken, though it had saved 100 ticks |
|---|---|---|---|---|---|---|
| on foot | 1,046 | 159 | 378 ticks each | 1 (159 ticks) | 2 | 133 |
| on foot, rule before | 1,046 | 153 | 321 ticks each | 7 (881 ticks) | 22 | 154 |
| with the AOTV | 1,051 | 83 | 265 ticks each | 0 | 0 | 96 |
| with the AOTV, rule before | 1,051 | 35 | 255 ticks each | 2 (66 ticks) | 2 | 137 |

The rule before guessed the straight line × 1.25, from a landing × 1.6, and knew no boxes.

`/xclipsen dev path warps` lists every destination with these values, what holds a warp back right now, and the last trip's
choice with its numbers and its end. It needs developer mode and sends nothing.

## To another island

`IslandTrip` (one per bot) takes the player to an island by `/warp` from anywhere on SkyBlock. It presses no key and opens no menu:
an island no unlocked warp leads to is `NO_WARP`. `/xclipsen dev path island` uses it, and Auto Fairy Souls and `/path <npc>` with the
[portals](#through-the-portals) around it.

- **Target**: `Target(island, place)`. With a place the usable warp with the shortest [guessed way](#guessed-ways) to it is taken,
  and only one that lands in the same closed part of the island (`pockets`); without one the island's first warp in the list. Name the
  place the bot goes to next: `/warp barn` leads to no place in the Mushroom Desert. A locked or unknown warp is remembered and the
  next best one tried.
- **Arrived**: on the island, in the part of the place, for 1 s without a screen. For 3 s after a world change nothing is believed, as
  the tab list may still name the old island. At the target already it is `ARRIVED` at once and sends nothing.
- **Held back** as listed under [Rules](#rules), but by a mob that only stands there for 10 s at most.

| `failure` | When | Alarm (`isFailsafe`) |
|---|---|---|
| `NO_WARP` | no unlocked warp leads to the island, or to that part of it | no |
| `NOT_FROM_HERE` | in a Mineshaft, the Catacombs, Kuudra's arena or the Rift: a warp would end the visit | no |
| `REFUSED` | turned down or not answered: 3 commands 6 s apart, a minute's pause, 3 more. The next trip waits a minute as well | no |
| `BLOCKED` | a fight (or riding, an item on the cursor) held it back for 60 s: walk away, then `start` again | no |
| `TOO_OFTEN` | a fourth warp to the same target within 10 minutes; one Hypixel turned down does not count | no |
| `NO_ARRIVAL` | "Warping..." three times and never there | yes |
| `LEFT_SKYBLOCK` | in a lobby or limbo for 20 s | yes |

`blocker(target, now)` says before a start why no trip can lead there from here, for a list of islands the bot leaves out. What is locked is only known
once the Fast Travel menu was open or the warp was tried. `noWay` is the same without the loop guard, and `loopWaitMs(goal, now)` how long that one
still holds. `start(target, now, goal)` counts the trip for `goal`, where a way of several trips leads in the end. `stop()` also clears the failure
and what it left behind, so that `skipsGuards` does not rest the next run's guards: read `failureText` before.

### In a bot

The bot calls it all the time it runs, not only on a trip: an announced restart may move the player at any time. Between its runs it
calls nothing, the client itself watches for announcements and world changes (`WarpWatch.restart`). `trip` below is
`IslandTrip(log = trace::write)`, `failsafe` the bot's `BotFailsafe` with `stayOnIsland`, `stayOnServer` and `stopOnWorldChange`.
`debug/PathIsland` does the same.

```kotlin
// every client tick, before everything else and also without a player
val now = System.currentTimeMillis()
val onTrip = trip.state == IslandTrip.State.GOING
val state = trip.tick(now)
if (trip.expectsMove) failsafe.allowTeleports()
client.gui.screen()?.let { screen ->
	BotScreenPolicy.stopCause(BotScreenPolicy.kindOf(screen), travelling = onTrip, hopping = false)?.let { return stop(…, it) }
}
if (player != null && !trip.skipsGuards) {
	failsafe.check(player, moveGuards = !trip.expectsMove)?.let { return stop(it, BotStopCause.FAILSAFE) }
}
if (onTrip) when (state) {
	IslandTrip.State.ARRIVED -> failsafe.start(player, options) // this island, server and hotbar from now on; no window left
	IslandTrip.State.FAILED -> if (trip.failure?.isFailsafe == true) return stop(trip.failureText, BotStopCause.FAILSAFE) else …
	else -> return // the bot moves nothing meanwhile
}

// every chat line, not the action bar
trip.onMessage(text, now)

// world change, not a disconnect, placed behind LocationTracker.reset() in resetPlayerRuntimeState
trip.onWorldChange(now)
if (trip.expectsMove) {
	failsafe.allowTeleports()
	failsafe.adoptLocation() // the island and server it stays on are the next ones that show
	// An announced restart took the player off the island: back to it from wherever they are now.
	if (trip.state != IslandTrip.State.GOING) trip.start(target, now)
}
failsafe.onWorldChange()?.let { return stop(it, BotStopCause.FAILSAFE) }
```

- **`expectsMove`** is true from a command to the arrival, 10 s after an unanswered one, and for 20 s after an announced restart moved the
  player. While the trip only waits (a fight, the pause) it is false: a teleport or world change then is somebody else's and raises the
  alarm.
- **`skipsGuards`**, for 3 s after a world change and as long as a trip waits in a lobby or limbo, is there for the guards that ignore
  `moveGuards`. `BotFailsafe`'s hotbar guard is one: it compares the watched slots every 10 ticks, and the inventory of the new world is
  empty until the server has sent it, a lobby's another one, so it could stop the bot with "slot 1 now holds nothing". Leave the whole
  `check` out while it is true; a world change nobody expects still stops the bot in `onWorldChange`.
- **Death** is the bot's: the trip does not expect that teleport. Where the player comes back, `start` to the same target sends nothing
  when it is the same part of the island and warps back otherwise; the loop guard ends that after three warps.
- A warp within the island is the traveler's and has [its own window](#in-the-traveler). A pause a player would make before typing the
  command is the bot's, before `start`.

`/xclipsen dev path island <island or destination>` does one trip with these failsafes (developer mode); `island stop` ends it, `island status`
shows the state, the guards and every island no trip can lead to. Its lines (`ISLAND TRIP`, `WARP`) are in `latest.log`.

### Through the portals

`PortalTrip` is an `IslandTrip` with the exits of [`pads.json`](travel-pads.md) around it, for islands no unlocked warp leads to; its
members are the same, so the bot's code above stays as it is. **No portal has been taken in the game with it yet.**

- **The way** (`PortalRoutes`, pure): only when `IslandTrip.noWay` refuses the target. The fewest exits, three at most, the first one
  on an island a warp leads to or where the player stands. Only exits whose blocks are on the maps (`sure` with `terrain`): no doors, no
  ships, and nothing to or from the Rift. A portal comes out beside the one that leads back, and has to do so in the closed part of the
  target: The Barn leads to no place in the Mushroom Desert, and the Golemforge only to the top of the Deep Caverns. Without a place any
  part will do.
- **Planned again**, once per `start`: when a warp turns out to be locked or a portal does nothing, and another warp or portal is left.
- **The loop guard** counts the whole way for its target, not for the island of the portal, so the `/warp hub` to a portal is no trip to the
  Hub. Where it hits, the trip does not fail but rests (`REST`, `restMinutes`, one line in chat) until the next warp is allowed. The gaps
  and the pause of `WarpLimits` hold for every one of these commands as before.
- **A portal** (`PortalBody`, in the game `PortalWalk`): the bot's `Traveler` walks to a cell three blocks beside it, the first ones
  `PadGuard` leaves open, from where `PadLink.board` has a straight line onto it. From there the camera turns to it and the forward key
  is held, 3 s at most. If the world has not changed 5 s later it is tried once more, then the portal is closed for this start of the
  game and the trip `NO_WARP`. Checked offline on the island maps: every portal has such cells, and a way on
  foot leads to them from a warp in the same closed part (but for the Dungeon Hub, whose warp has no floor on the map).
- **`expectsMove`** is true from the first step onto a portal until the player stands behind it, not on the way there. The bot keeps
  ticking its traveler while `GOING` without it.
- **`steers`** is true while it walks or boards: `travelling` for `BotScreenPolicy.stopCause` is `GOING` without it, as the player's own
  screen has to stop a bot that steers.
- **Death**: `onAway()` when the player died, `onBack(now)` once they stand again; the way begins anew from there, three times at most.

## Not verified in game

No trip has used a warp on Hypixel yet, only in the offline crossings (players `p1s`, `p1ws`: `docs/testing.md`). Open: whether the body
still moves after a landing (the last choice says it), the 50 ticks a warp takes, the wording of a refusal in a fight (the line is logged), whether a warp on the same island ever changes the server,
and whether the list's landings are right where only one source gave them.
The Commission Macro's `/warp camp` runs through the same `WarpCommand` as before.

No `IslandTrip` has run on Hypixel either. Open: how long after a world change the inventory, the tab list and the island are there (3 s are
assumed), what `/warp winter` answers outside the season, where the landings of `bayou`, `lotus`, `dungeon_hub` and `safari` are, and where
a restart puts the player.
