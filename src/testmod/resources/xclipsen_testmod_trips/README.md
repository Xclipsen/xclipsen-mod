# Trip lists of the travel simulation

One file `<island>.txt` per island, read by `TripList`, run with `scripts/sim-travel.sh <island>` (docs/testing.md). A new
island needs only its file here and its terrain in `data/islands/<island>/` (or `data/<island>-region/`), no code.

The first line says what the island is:

    island | <name> | <IslandType> | <spawn x,y,z> | <dimension>

- `<name>`: the file's name, lower case. `<IslandType>`: what the mod is told, a name of its `IslandType`.
- `<spawn>`: about where a joining player lands. `<dimension>`: `overworld`, `the_nether` or `the_end`, as Bobby's folder; it
  sets the height limits and how fast lava pulls.

Every other line is a trip:

    <island> | <trip> | <name> | <start> | <goal> | <what it proves> | <with> | <extra rules>

- `<trip>`: its number, with a letter where an island has several of it (`4a`, `4b`); `4` on the command line means all of them.
- `<start>` and `<goal>`: feet cells `x,y,z` of the terrain, on a block that carries and not in water (seagrass counts as
  water), unless the trip is about just that.
- `<with>`: `foot` (no warps), `body=x,y,z` (a solid body stands there) and `<sim setting>=<value>` for this trip only
  (`SimSettings`, most of them in the category travel); `-` = nothing.
- `<extra rules>`: checked besides the limits that hold for every trip, see `RULES` in `scripts/sim-travel-report.py`.
