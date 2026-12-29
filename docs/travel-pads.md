# Travel: launch pads, portals and lifts

On most islands slime patches and portals move a body that touches them: to another island, to another part of the same one, or
straight up. A bot must never touch the first kind, and could use the other two. The traveler keeps off all of them
([below](#in-the-traveler)); it takes no rides yet. Only `PortalTrip` walks onto an exit, on purpose and with the traveler
stopped ([docs/travel-warps.md](travel-warps.md#through-the-portals)).

| Piece | What it does |
|---|---|
| `TravelPads` (`assets/xclipsen/data/pads.json`) | the list: `on(island)`, `links(island, lifts)`, `noAbilities(island, place, menuItem)`, `guard(island, blocks)` |
| `PadGuard` | pure: keeps a trip off the listed pads and off every other slime and portal block. One per thread. `closed(cell)`, `plan(cells, start, goals…)` for a search, `along(cells, ways…)` for the feet on what it found, `keys(cells, body, wanted)` for every tick |
| `PadKeys` | pure: what `PadGuard.keys` does. Lets the body slide on in the live world (`WalkMotion`) and picks the keys whose slide ends best |
| `PadBlocks` | where slime and portal blocks are, one palette check per section: `PadBlocks.of(level)` reads the loaded chunks for the client, `ChunkCells` its own for the planner |
| `PadLink`, `PadRides` | a ride: from a cell three blocks beside the pad straight onto it, and out at `to` |
| `scripts/travel-pads-check.py` | checks the list against the island maps, and tells slime and portals in no box |

## The list

One line per pad: `island`, `kind`, `box` (blocks, inclusive), `blocks` (how many of them are slime or portal, where not all are:
most round pads), `to` (the island behind an exit) or `lands` (the standing cell a ride ends on; without one there is no ride and the
pad is only closed), `sure`.

**If the list does not load, nothing travels**: `on` gives null, the guard closes every cell, no `/warp` is usable
(`Warp.usable`), `noAbilities` always has a reason. The names of the warps stay known, so
`WarpMemory` loses nothing.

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
It counts the slime and portal blocks in every box, so a pad that moved by a single block shows up.

## What is closed

A pad's own columns and every cell up to 2 blocks beside them (`PadGuard.MARGIN`), from one below its block to three above it. On stone
a body slides 1.35 blocks at Speed 400 and 1.7 at 500 once the keys are up, and a transmission lands up to a block beside its cell.
Measured on the maps of the 13 islands with pads: of more than 23,000 places in the island graphs, 4 could not be reached any more, all
of them within 4 blocks of a pad (before the rim could be used).

- **In no list.** Slime, end portals, nether portals and end gateways that `PadBlocks` finds are closed the same way and count as
  exits. On an unknown island that is the whole rule. A few patches of slime are decoration (Hub, Galatea, Crimson Isle, Rift); they
  stay closed too. At the edge of the loaded world the guard asks again for the sections it is missing, once per tick
  (`refresh()`), so slime there is seen as soon as its chunk is.
- **A start or goal inside the margin.** `/warp void` lands 0.7 blocks beside a pad, `wizard` 1.5. `plan` takes the start and the
  goals as stands, and one pad gives way around each of them, the nearest; to all others the 2 blocks stay. Of that pad the cells at
  least as far away as the stand are open, so the first steps lead along the pad or away from it, never closer. The pad's own columns
  open only for a stand that is on it already, no lower than the stand (from a ledge above a pad no way leads down onto it), and
  never for an exit: a goal on one has no way. Unlisted slime opens only under feet that are on it now, or on a floor over it (a
  square in the Rift). The cell the feet are in is always open.
- **The rim, where nothing else leads on.** A trip's own search (`past`) may also stand on the outermost closed cells, those with a
  whole block between them and the pad, for `RIM_COST` (50 blocks of way) each: any other way that is not much longer wins. Leaps stay
  out of it, warps do not land there, and `keys` watches the slide as everywhere. Without it the ladder into the top room of the
  Wizard Tower (Hub, two blocks beside the Rift portal) was a wall, and most of that room out of reach. `along` opens the rim for the
  feet where their way stands in it, or climbs or falls through it. Surveys (a module's choice of its spot) keep the full 2 blocks.
- **No slide onto a pad.** `keys` lets the body slide on in the live world, with the wanted keys for one tick and none after it
  (vanilla's friction, gravity, walls and steps). Would that touch a pad, also one at the foot of the ledge it slides off, a jump's
  or a fall's landing, it returns other keys: of the nine directions the one whose slide ends best. First with the sneak the walk
  wanted; only where no direction keeps the body on its ground, the sneak changes, because it holds the body at an edge.

  The order of what a slide may meet is `PadKeys.End`, best first:

  | | The slide |
  |---|---|
  | `STAYS` | ends on the ground (sneaking: at its edge), off every pad; of several the one that ends furthest from the pads |
  | `RIDE` | touches a pad to another place of the island: a detour. Rather that than over an edge |
  | `DROP` | leaves the ground for harmless ground or water at most 3 blocks below |
  | `EXIT` | touches an exit or unlisted slime: the trip is over |
  | `FALL` | falls deeper, touches lava or another harmful block, or leaves the loaded world |

  In tests at Speed 100 to 500 (`PadKeysTest`) no walk from beside a pad touches it, nor does a body thrown towards it at up to 0.55
  blocks per tick, and on a pad with 1 to 3 blocks of floor around it none is steered over the edge or into lava. On ice a throw
  cannot be stopped; no pad on the maps has ice within 6 blocks. At Speed 400 a goal in the cell right beside a pad ends up to a block
  short.

## In the traveler

- **Two guards.** A guard keeps what it read and belongs to one thread. The client's (`Traveler.pads`) is made anew for another
  level and once the island is known; every search takes its own over the chunks it sees (`Traveler.Sight`, `ChunkCells`).
- **Way.** A search reads `plan(cells, start, goals…)`. The smoothing of what it found, the joints of two ways and the follower's look
  at the ground read `along(cells, ways…)`: walls again, but what a way needs beside a pad stays open around its own cells, also
  once the feet are past them. Rays, `standingCell` and the steering keep the world as it is.
- **Keys.** `keys` gets what `WalkSteering` wants, after it and before `WalkKeys`, in every tick on the ground or in the air, also while
  the feet coast. What it returns goes down, its sneak too; null leaves the wanted keys alone.
- **Warps.** A way has no closed cell, so a warp aims at none, except near a start or goal beside a pad: targets whose landing is
  closed are skipped, and a landing on one leads to no cell of the way. Transmissions along a ladder read the way's own
  world (`along`): from the top of the Wizard Tower the first one leads past the portal, two blocks beside it.
- **After a `/warp`** the landing is the start of a new plan, which is all it needs.
- **No abilities.** With `TravelPads.noAbilities(island, place line of the sidebar, item id in slot 9)` the trip is walked.

**Rides** are not connected: nobody has tried one of them in the game. It would take
`PadRides(liveCells, TravelPads.links(island, lifts))` for `WalkSearch`, whose `expand` adds for each `rides.from(cell)` an edge to
`link.to` of `link.cost(cell, ticksPerBlock)` blocks and a kind of its own; the heuristic stays admissible. The landings (`link.to`)
are goals of that `plan`. A way ends at its first ride: walk to the cell, then straight onto `link.board(…)` without `guard.keys`,
keys up, and plan again where the feet come to rest near `link.to`. The jump of the position is the traveler's own
(`ownTeleport`). A ride that does not come within some seconds is banned for the trip. A lift needs one thing more: keys towards
the floor beside it while the body flies up. So `lifts` stays false until the player has ridden one.

## Not verified in game

- Every ride: that it throws from any side and to the listed cell, how long it takes, and whether the graph-only teleport pads need a
  jump, a sneak or an unlocked item (Shen's Auction in the Hub needs one, so it has no landing here).
- The lifts: that the slime throws up at all. The graph has an edge 5 to 32 blocks up at each of them.
- That a race in the Dungeon Hub is told by `CANCEL_RACE_ITEM`.
