# Route Miner

Mines the ticked ores of the Glacite Tunnels on a fixed round of spots (la 2026-12-28): every ticked ore gets about the same
time, and the round is long enough that a spot has grown back when the run comes by again. Glacite Tunnels only. It is a
driver of the shared mining engine `AutoMinerBot`, walks with `MinerWalk`/`OreTrips`/`Traveler`
([commission-walker.md](commission-walker.md), [travel.md](travel.md)) and shares the spot list, the way over the Base Camp
(`CampReturn`) and the Pickobulus rule (`OreThrows`) with the Commission Macro.

## Pieces

All in `src/main/kotlin/de/xclipsen/ircbridge/autominer/`, the pure ones unit-tested in the same package.

| Piece | What it does |
|---|---|
| `RouteOre` | The thirteen ores: label, family, waypoint colour, config id. Default: Umber and Tungsten. |
| `walk/RoutePlanner` (pure) | Plans the round over `GlaciteSpots`; 5 to 130 ms, so it runs on `TravelPlanner`'s thread. |
| `MiningRoute` (pure) | The route as it is stored, and what a start does about it (below). |
| `RouteRun` (pure) | The run along the spots: which is next, when one is done, the round's times. |
| `RouteMiner` | The driver: plans or takes the route, leads from spot to spot, camp, portal, HUD, status. |
| `RegrowthTimes` | How long the blocks the run mined really took to grow back, per ore (status only). |

## The route

The route is the ordered waypoint group "Route Miner" on the Dwarven Mines: every waypoint is the block to stand on, named
and coloured after its ore. So it shows in the world, with the next spot highlighted, and in the waypoint editor.

`routeMinerBuiltRoute` in the config is the stamp of the planner's last work: the ores, the pace (ticks a block with the player's
Mining Speed and Mining Spread, `MiningRoute.pace`) and a mark of the waypoints. `MiningRoute.check` compares it at every start:

- No route: a new one is planned. New Route in the settings empties the group (`MiningRoute.clear`) for that.
- Still as it was built, but for other ores or a pace more than half apart: a new one is planned. The pace only counts when both
  stats are known, with the tool in hand and without a Mining Speed Boost; a route planned before that is planned anew then.
- Edited: it is walked as it is, whatever is ticked, and the chat says so. Edit Route in the settings opens the waypoint
  editor on it.

What counts of an edited route:

- A waypoint whose name says no ore is mined for all ticked ores.
- Switched-off waypoints and ones without a listed spot of any ore within 32 blocks are left out (`MiningRoute.isSpot`). With
  none left the start ends at once, with the reason.
- A waypoint that is no listed spot is taken from the nearest cell within 2 blocks a way leads to (`OreTrips.Place.reach`).
  Once its chunk is loaded that is searched without a step; without such a cell the spot is left out for the run, with a
  chat line.

## The run

- Start anywhere on SkyBlock: away from the tunnels it warps to the Base Camp first. It begins with the spot that has the
  shortest way over the list (`SpotList.way`) and goes on in order. Nothing is mined on the way.
- A spot is done when two looks in a row find no break worth 60 % of a full one, or, with several ores, after the longest
  stay (the round's length shared by the ores, 30 s at most).
- A spot that is not due back is passed over. With none due, the run waits at the one due first; that is no idle stop. A
  spot others emptied is left at once and counts as mined. With every spot empty for the Idle Timeout the run stops.
- With no spot left that a way leads to, the run stops.
- At 85 Cold, after a freeze to death or a restart: Base Camp, warm up, on with the next spot (`CampReturn`).
- A Glacite Mineshaft portal: a chat line and, with Mineshaft Alert, a sound. The run goes on (la 2026-12-28).
- The failsafes are the engine's and the walk's.

`/xclipsen routeminer start|stop`, `/xclipsen dev routeminer status` (`run(…)`: spot, round, blocks per minute, share of
the time on the way, blocks and seconds of every spot's last visit; `regrowth(…)`).
Simulation: `XCLIPSEN_SIM_MINER=route` ([testing.md](testing.md)).
