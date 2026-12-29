# Ways over whole islands

Read by `scripts/cross-walks.sh` (`docs/testing.md`, "Crossings without the game"), one file per island, in the format of the
simulation's trip lists (`src/testmod/resources/xclipsen_testmod_trips/README.md`). `XCLIPSEN_TRIP_DIR=<this folder> scripts/sim-travel.sh hub 40,60`
runs them in the game's client. 19 islands, December 2026.

- **`<island>.txt`** (830 lines): `40` to `59` are crossings (`a` there, `b` back): the farthest ends, the longest ways, highest to deepest place, up to 1,315
  blocks of way. `60` and up are tours (`Tour n, leg m`): 5 to 8 goals in a row, each leg starts where the last one ended. Where an island falls into parts no foot
  connects, every part has its own ("part A" is the biggest).
- **`places/<island>.tsv`**: name, feet cell, part. Between these the walks draw 60 more ways an island, `r1` to `r60`.
- **`extra/`** (numbers from 70): stairs, bridges, tunnels and deep edges the crossings miss. **`daily/`** (from 100): ways of a normal session, from a warp to an
  NPC, a mob or a fishing spot. **`edges/`** (850 ways): from `101a` on they begin on a ladder or a vine, from `201a` on beside an abyss; walk them when something changes at
  edges, drops or climbs. `XCLIPSEN_CROSS_LISTS=scripts/cross-walks/edges scripts/cross-walks.sh hub`; nothing is drawn in these three.
- **`pads.csv`**: launch pads, portals and lifts, whose touch ends a walk or does nothing there. What the mod itself keeps away from is `pads.json` (`docs/travel-pads.md`).
- Column 7: `foot` = a way on foot with steps up to 1.25 and drops up to 3 blocks, dry feet and all pads closed; `-` = none like that, it takes a warp, a leap or a deeper drop.
  It was found by a search of its own on the maps, not by the walker.
- **Not there:** Backwater Bayou (no map), Mineshafts, Kuudra, dungeon runs, Private Island. Lotus Atoll is the known rim only, the Crystal Hollows and the Garden are one
  lobby and one player's plots.

The places come from the stored maps and from SkyHanni's island graphs (licence: `src/main/resources/assets/xclipsen/licenses/skyhanni-repo.txt`). The numbers of the ways stay as
they are, results of different days are compared by them: new ways get new numbers.
