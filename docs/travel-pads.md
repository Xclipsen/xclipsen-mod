# Travel: launch pads, portals and lifts

On most islands slime patches and portals move a body that touches them: to another island, to another part of the same one, or
straight up. A bot must never touch the first kind, and can use the other two. Nothing here is connected to the traveler yet; the
lines for it are [below](#connect-it).

| Piece | What it does |
|---|---|
| `TravelPads` (`assets/xclipsen/data/pads.json`) | the list: `on(island)`, `closed(island, x, y, z)`, `links(island, lifts)`, `noAbilities(island, place, menuItem)`, `guard(island, blocks)` |
| `PadGuard` | pure: keeps a trip off the listed pads and off every other slime and portal block. `closed(cell)`, `plan(cells, stands…)` for the search, `keys(…)` for every tick |
| `PadBlocks` | where slime and portal blocks are: `PadBlocks.of(level)` reads the loaded chunks, one palette check per section |
| `PadLink`, `PadRides` | a ride: from a cell three blocks beside the pad straight onto it, and out at `to` |
| `scripts/travel-pads-check.py` | checks the list against the island maps, and tells slime and portals in no box |

## The list

One line per pad: `island`, `kind`, `box` (blocks, inclusive), `to` (the island behind an exit) or `lands` (the standing cell a ride
ends on; without one there is no ride and the pad is only closed), `sure`.

| Kind | Pads | What it does |
|---|---|---|
| `exit` | 29 | leaves the island: slime, a portal, or a place where the island graph has the way to the next island (a ship, a door) |
| `portal` | 7 | portal blocks to another part of the island (End hideout, Rift) |
| `pad_inside` | 35 | slime that throws (Park, Golemforge, Farming Islands) or a teleport pad (Void Sepulture, Hub, Rift) |
| `lift` | 34 | slime under a floor; throws straight up, the body steers onto the floor beside it (25 in the Dwarven Mines, 8 in the Rift, 1 in Golemforge) |

`sure` says where a line comes from: `terrain` (the slime or portal is on the map), `graph` (only the island graphs of
SkyHanni-REPO know the place), or both. **Nobody has used one of them with the bot**; how long a ride takes (`PadLink.ticks`) is an
estimate. The check script finds a floor and head room at every landing.

`noAbilities` lists where Hypixel takes no AOTV and no Etherwarp: the Rift, a Glacite Mineshaft, the Jungle Temple, the Dojo, and a
Dungeon Hub race (told by the item `CANCEL_RACE_ITEM` in the ninth hotbar slot, as SkyHanni does; only its rule "Nothing at all"
forbids them, the list does not tell the rules apart).

After an island changed: `python3 -I scripts/travel-pads-check.py data/islands` (maps: `docs/testing.md`, `bobby-island-report.py`).

## What is closed

A pad's own columns and every cell up to 2 blocks beside them (`PadGuard.MARGIN`), from one below its block to three above it. On stone
a body slides 1.35 blocks at Speed 400 and 1.7 at 500 once the keys are up, and a transmission lands up to a block beside its cell.
Measured on the maps of the 13 islands with pads: of more than 23,000 places in the island graphs, 4 cannot be reached any more, all
of them within 4 blocks of a pad.

- **In no list.** Slime, end portals, nether portals and end gateways that `PadBlocks` finds are closed the same way. On an unknown
  island that is the whole rule. A few patches of slime are decoration (Hub, Galatea, Crimson Isle, Rift); they stay closed too.
- **A start inside the margin.** `/warp void` lands 0.7 blocks beside a pad, `wizard` 1.5. `plan` takes such cells as stands: around
  one, every cell at least as far from the pads as the stand is open. The first steps lead along the pad or away from it, never
  closer. A goal beside a pad is a stand too.
- **No slide onto a pad.** `keys` looks where the wanted keys would let the body come to rest if they went up after this tick. Would
  that touch a pad, it returns the keys whose slide keeps furthest from it. In tests at Speed 100 to 500 (`PadGuardTest`) no walk
  from beside a pad touches it, nor does a body thrown towards it at up to 0.55 blocks per tick. On ice a throw cannot be stopped;
  no pad on the maps has ice within 6 blocks. At Speed 400 a goal in the cell right beside a pad ends up to a block short.

## Connect it

These lines belong into `Traveler`, `WalkSearch` and `HopScan`'s caller. One guard per level and island:

```kotlin
private fun pads(level: ClientLevel): PadGuard {
	val island = LocationTracker.currentIsland
	if (guard == null || level !== guardLevel || island != guardIsland) guard = TravelPads.guard(island, PadBlocks.of(level)) // and keep both
	return guard
}
```

1. **Way** (`planner`, `tickReplan`, `beginWalk`, `survey`): before each plan `guard.refresh()`, then
   `planCells = guard.plan(liveCells or cellsAroundPlayers, start, *goalCells)` for `WalkSearch`, `WalkPath.smooth` and `WalkFollower`.
   Everything that reads the world as it is keeps `liveCells`: rays, `WalkSteering`, `standingCell`.
2. **Keys**, after `steering.update` and before `WalkKeys`, on the ground: `guard.keys(…)`; not null means these keys and no sprint,
   jump or sneak.
3. **Warps**: the way has no closed cell, so a warp aims at none, except near a start or goal beside a pad: `skip` also
   targets whose landing `guard.closed(…)`, and `landingIndex` gives null for a closed cell.
4. **After `/warp`**: the landing is the start of a new plan, which is all it needs. `TripWarp.Step.STAND` before it stays.
5. **Rides**: `val rides = PadRides(liveCells, TravelPads.links(island, lifts))` for `WalkSearch`, whose `expand` adds for each
   `rides.from(cell)` an edge to `link.to` of `link.cost(cell, ticksPerBlock)` blocks and a kind of its own (`RIDE`); the heuristic stays
   admissible. The landings (`link.to`) are stands of that `plan`. A way ends at its first ride: walk to the cell, then straight onto
   `link.board(…)` without `guard.keys`, keys up, and plan again where the feet come to rest near `link.to`. The jump of the position
   is the traveler's own (`ownTeleport`). A ride that does not come within some seconds is banned for the trip.
   A lift needs one thing more: keys towards the floor beside it while the body flies up. So `lifts` stays false until the player
   has ridden one.
6. **No abilities**: `TravelPads.noAbilities(island, place line of the sidebar, item id in slot 9)` not null → walk only. It can
   replace the rules in `PathValues.warpAllowed`.

## Not verified in game

- Every ride: that it throws from any side and to the listed cell, how long it takes, and whether the graph-only teleport pads need a
  jump, a sneak or an unlocked item (Shen's Auction in the Hub needs one, so it has no landing here).
- The lifts: that the slime throws up at all. The graph has an edge 5 to 32 blocks up at each of them.
- That a race in the Dungeon Hub is told by `CANCEL_RACE_ITEM`.
