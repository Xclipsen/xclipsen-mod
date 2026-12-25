# Travel: `/warp` as a step of a trip

Hypixel's travel scrolls (`/warp forge`, `/warp camp`, …) for the bots, in `automation/travel`. A warp is a chat command the
player could type. Nothing else is sent, never more often than the limits below, and nothing outside a running bot trip.

| Piece | What it does |
|---|---|
| `Warps` (`assets/xclipsen/data/warps.json`) | the destinations: id, other names, island, landing, radius, what they need, `usable` (false: `crystals`, `garden`, `home`, `carnival`), and `pads`: the boxes (`x1, y1, z1, x2, y2, z2`, blocks inclusive) within 10 blocks of the landing that throw a player away, nearest first |
| `WarpChoice` | pure: whether and which one shortens a way |
| `WarpLimits` | pure, one for the client: when one may be sent |
| `WarpReply` | pure: Hypixel's answer in a chat line; another player's line never counts |
| `WarpCommand` | one `/warp <id>` with its tries: `Rules.MODULE` for a module's own way to its start (the Commission Macro's `/warp camp`), `Rules.TRIP` for a trip |
| `WarpFlight` | pure: from the command to standing at the landing, by the position of every tick |
| `WarpMemory` | what is locked (per account) and what was measured (shared) |
| `TripWarp` | the rules of a trip and the interface for the traveler |
| `WarpObserver` | pure: looks on at every warp, also the player's own, by commands, chat and arrival, and teaches `WarpMemory` |
| `WarpWatch` | the client's side of it: the observer, the open Fast Travel menu, the last fight. Sends nothing |
| `WarpWorld` | what they see of the game, so the rules can be tested without it |

## Use it in a traveler

One `TripWarp` per traveler. It never moves the player; it says when to.

```kotlin
// A trip starts and its way is planned (once per trip, not after a new plan; not at all when the module wants no warps).
// wayTicks: the time of the planned way alone; null when the plan does not reach the goal, then it is guessed.
tripWarp.begin(goal::distance, ticksPerBlock(), wayTicks)

// Every tick, before the feet are moved.
when (tripWarp.tick(hopping = step.isLanding)) {
	WALK -> Unit                                    // go on as if it was not there
	STAND -> return letGoOfKeys()                   // keys up, no planning; WALK after it: go on as after a pause
	LANDED -> replan(from = feet)                   // same trip; tripWarp.lobbyChanged: another server of the island
	FAILED -> fail(Failure.STUCK, tripWarp.failure) // the alarm
}

// No new etherwarp or transmission while it is out.
if (!tripWarp.isSent) planNextHop()

// Before the trip is given up as stuck: true = keep ticking, a warp is on its way; false = the alarm at once.
if (tripWarp.stuck()) return

// Chat lines, the check for foreign teleports, and the end of the trip (pause, stop).
tripWarp.onMessage(text)
tripWarp.ownTeleport(player.x, player.y, player.z)
tripWarp.cancel()
```

**Pads.** Many warps land beside a pad or portal that leaves the island: `void` 0.7 blocks, `wizard` 1.5, `rift` 2.1, `barn` 2.5,
`park` 3.5, `golem` 3.8, `spider` 4.3, `torrhus` 4.5. At Speed 500 one more tick of running and the slide after it are 1.4 blocks, so for the
four within 3 blocks (`Warp.landsBesidePad`) `STAND` comes as soon as Hypixel says "Warping...", before the teleport. The way from a
landing has to keep off the boxes in `Warps.on(island).flatMap { it.pads }`; `WarpPad.distance(x, z)` is the distance to the
edge. The search does not know them yet: close these cells before a trip may use these warps.

A module whose failsafe stops on a teleport or a server change opens its window while `isSent` (`allowTeleports`) and calls
`adoptLocation` after a `lobbyChanged`. In the Crystal Hollows it stops then, as what it found belongs to the server.

## Rules

- **Choosing**, once when the trip starts: a way under 150 ticks is walked. Else each usable destination of the island costs 50
  ticks (after 5 own measurements their median) plus the way from its landing; the best one is taken if it saves at least 100
  ticks and a quarter of the way alone. Ways without a map are guessed: 1.25 × the straight line, from a landing 1.6 ×.
- **Waiting**: the player walks on the normal way until the teleport comes. The command goes out after a drawn pause of 6 to 18
  ticks in which nothing holds it back, and not at all once the rest of the way is no longer worth it.
- **Limits**: no damage taken or dealt for 8 s, no monster and no mob's name tag (the one with health) within 8 blocks (Goblins and
  Glacite Walkers are player entities, as peaceful NPCs are), no open screen, no item on the cursor, not
  riding, 1 s after any command, 5 s after any warp (also the player's), 30 s after a trip's warp, 4 in 5 minutes, 20 in an
  hour, 1 per trip. The modules' own warps count for 4 and 20 as well. In the Crystal Hollows only a warp seen to keep the server.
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
- **Stuck for good**: the usable destination nearest to the goal, whatever it saves. It keeps every limit but the 30 s and waits at
  most 15 s for them, standing. The second time on a trip or within 60 s, and without a usable destination, it is the alarm.
- **Locked** destinations are kept in `players/<uuid>.json` (`travelWarpsLocked`) until the Fast Travel menu shows them as
  unlocked, a warp there works, or a week is over. The menu also marks locked ones before a bot tries them.
- **Measured** values (landing, view, times, whether the server stayed the same) are the same for every account:
  `travelWarpsLearned` in `config.json`.

`/xclipsen dev path warps` lists every destination with these values, what holds a warp back right now, and the last trip's
choice with its numbers and its end. It needs developer mode and sends nothing.

## Not verified in game

No trip has used a warp on Hypixel yet. Open: how far the body slides after a landing (the last choice says it), the 50 ticks a
warp takes, the wording of a refusal in a fight (the line is logged), whether a warp on the same island ever changes the server,
and whether the list's landings are right where only one source gave them.
The Commission Macro's `/warp camp` runs through the same `WarpCommand` as before.
