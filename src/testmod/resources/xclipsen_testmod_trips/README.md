# Trip lists of the travel simulation

One file `<island>.txt` per island, read by `TripList`, run with `scripts/sim-travel.sh <island>` (docs/testing.md). A new
island needs only its file here and its terrain in `data/islands/<island>/` (or `data/<island>-region/`), no code.

The first line says what the island is:

    island | <name> | <IslandType> | <spawn x,y,z> | <dimension> [| <with>]

- `<name>`: the file's name, lower case. `<IslandType>`: what the mod is told, a name of its `IslandType`.
- `<spawn>`: about where a joining player lands. `<dimension>`: `overworld`, `the_nether` or `the_end`, as Bobby's folder; it
  sets the height limits and how fast lava pulls.
- `<with>`: holds for every trip of the island, before the trip's own (the Rift: a plain body and no warps).

Then the blocks that move the player on Hypixel, which the simulation does not do. A trip that touches them ends there and
has failed:

    pad | <kind> | <lowest block x,y,z> | <highest block x,y,z> | <where it leads>

- `<kind>`: `exit` leaves the island (launch pads, portals, ships); `pad`, `portal`, `teleport` and `lift` lead to another
  place on it.

Every other line is a trip:

    <island> | <trip> | <name> | <start> | <goal> | <what it proves> | <with> | <extra rules>

- `<trip>`: its number, with a letter where an island has several of it (`4a`, `4b`); `4` on the command line means all of them.
- `<start>` and `<goal>`: feet cells `x,y,z` of the terrain, above a block that carries (also above a slab or stair) and not in water
  (seagrass counts as water), unless the trip is about just that. A start in water or lava is the cell on its bottom: the trip
  begins once the player stands there.
- `<with>`: `foot` (no warps), `body=x,y,z` (a solid body stands there), `stand=<yaw>` (the goal is a place to fish, under water its
  ground: the trip ends on this very cell, then it casts down that way and stays 25 s; `BOBBER` and `STOOD` in the log) and
  `<sim setting>=<value>` for this trip only (`SimSettings`, most of them in the category travel); `-` = nothing.
- `<extra rules>`: checked besides the limits that hold for every trip, see `RULES` in `scripts/sim-travel-report.py`.

`waiting/` holds the lists of islands whose terrain is not recorded yet; a run without island names leaves them out. With the
terrain there: `XCLIPSEN_TRIP_DIR=src/testmod/resources/xclipsen_testmod_trips/waiting scripts/sim-travel.sh lotus_atoll`.
