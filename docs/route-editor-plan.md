# Route editor and route runner: plan

Decided with la on 2027-01-01, who confirmed this plan the same day. Nothing is built yet. Building starts on 2027-01-03 14:00 at the earliest, after
`feat/menu-waypoints` is merged (it rebuilds `WaypointScreen.kt`, `WaypointMap.kt` and `XclipsenNebulaSubScreen.kt`).

A route is an ordered waypoint group whose points have an action. It is made in an editor in the game and a bot walks it in
a circle. First use: a mining round from vein to vein with an Umberella or a Plasmaflux on the way.

## What la decided

| Question | Answer |
|---|---|
| Islands | The route editor and the bot: every open island the pathfinding works on, not Dungeons, Kuudra, Garden and private islands. The freecam alone: everywhere. |
| Types of a point | Move (the bot chooses between walking and warping), Walk (only on foot, all the way there), Etherwarp (onto exactly this block), Place, Mine, Use item, Wait, Click |
| View in the editor | Freecam and the player's own view, a key switches between them |
| Aiming | Crosshair, as in the game; no mouse pointer in the world |
| Choosing the type | The hotbar is replaced by the types: slots 1 to 8, mouse wheel and number keys. Right click sets a point, left click removes the one aimed at |
| Changing a point | Slot 9 is the edit tool: click opens the point's settings, holding moves the point |
| The player's real items | While Alt is held the real hotbar and the clicks are back (the key can be changed) |
| Where a new point goes | To the end; aimed at the line between two points, between these two |
| Mine | Per point: only this block, or the whole vein. Only ores and gemstones of the mining islands at first |
| The vein has not grown back | Per point: go on (default; with every vein empty it waits at the one due first) or wait there |
| Place | Only when needed: none is running, it runs out soon, or it is too far away |
| Click | Blocks and NPCs, left or right per point. A menu that opens is closed, then the route goes on; nothing is clicked in menus |
| A point cannot be done | Left out with a chat line. Three in a row: stop with the alarm. Missing items are named at the start already |
| End | In a circle until the player stops it or a failsafe does |
| Test run | The real thing with every action, from the point aimed at, one round |
| Freecam | Also a module of its own with a key. It stays open while a bot runs, from the first version on, to watch a test run from above |

Set without asking (la may change them): a start begins at the nearest point; undo and redo with Ctrl+Z and Ctrl+Y; changes
are saved at once, like in the new menu; the last settings of a type are taken for the next point of it; other players do not
stop the bot, as with the miners; a server restart or another island ends the run.

## The editor

**Ways in:** a key, "Edit in world" on the Waypoints page, `/xclipsen route edit <name>`. Escape leaves it, back to where it
was opened. It and the page edit the same group, so the map shows every change.

**On the screen** (glass style, turquoise, no emoji or Unicode icons):
- In place of the hotbar a bar that looks like it, with an item as the picture of each type and the name above it. Items drawn
  by the client only; the inventory is never touched.
- At the crosshair: the distance to the player, to the point before, and what a click would do ("Mine: vein, 23 Umber").
- At the top: the route's name, its points and the time of a round once one was run. Keys as a short line that can be hidden.
- In the world: numbered points in the colour of their type, the line in order, the point aimed at highlighted. Points nobody
  can do (no way, no line of sight for the etherwarp) are marked, once the look at them is done.

**The point's settings** (slot 9, mouse pointer free): type, its own options, name, on or off, "Test from here", "Delete".

| Type | Options |
|---|---|
| Move, Walk, Etherwarp | none |
| Place | the deployable: any in the hotbar or named (Umberella, Plasmaflux and the other orbs, lanterns, flares, ...) |
| Mine | block or vein; empty: go on or wait |
| Use item | the item, left or right click |
| Wait | seconds |
| Click | left or right click; block or NPC is what was aimed at |

Place, Mine and Click points sit on the block itself, not where the player stands: the bot looks for a place in reach.
To have it stand somewhere exactly, a Walk or Move point goes before it.

**Drag and drop on the Waypoints page:** type chips dragged onto the map make a point, dragged onto a point they change its type;
points can be dragged on the map and in the list.

**Why it is safe:** the editor sends nothing. The wheel, number keys and clicks are taken before the game sees them, so
`inventory.selectedSlot` stays as it is, and there is no swing, use, attack or slot packet. Writing fake items into the real slots was
ruled out: Hypixel keeps sending the real ones, a click would use the real item, and the bots read the hotbar. In the
freecam the player stands still for the server. Damage, a teleport or a world change closes it while no bot runs.

**Commands:** `/xclipsen route list | new <name> | edit <name> | add <type> [name] | remove <number> | start [name] | stop`,
and `/xclipsen dev route status`. `add` takes the block aimed at.

## The bot

A module "Routes" in `SKYBLOCK` beside Mob Killing, with a start/stop key and a row in the Macro Launcher: chosen route, failsafe
settings, alarm, pickaxe ability, HUD (point, round, time).

- **Ways:** the shared `Traveler` for everything; no walking code of its own. Move: `TravelOptions(warps = true, warpWays = true)`.
  Walk: `warps = false`. Etherwarp: to a cell the target block can be seen from in range (`EtherwarpRays`), then exactly this warp;
  when the mana is missing it waits for it. `scrolls` stays off: no `/warp`.
- **Actions** only with normal keys and the camera: `AutomationInput.selectHotbar`, `clickUse`, `clickAttack`, `HumanRotation`. Each click
  has a guard that the crosshair is on the right block or NPC.
- **Mine** is the engine `AutoMinerBot` with a driver, as `RouteMiner` is one. Spots, regrowth and "due back" come from
  `RouteRun` and `VeinRegrowth`, made general where they know only the Route Miner. In the Glacite Tunnels `CampReturn` warms up at 85 Cold.
- **Place** asks a small state of its own, taken out of `DeploybleFeature`: which deployable of the player's runs, how long and where.
  Today it knows only the time, only while the module is on, and no power orbs. The module's alert stays as it is.
- **Failsafes:** `BotFailsafe` as the Auto Miner has it (held slot, rotation, teleport, low health, island, server, staff and name in
  chat). Any server menu is a failsafe but the one right after a Click point's own click.

## The freecam

Rebuilt from `freecam/` on `origin/feat/spot-farming` (`docs/freecam-picker.md` there), which has the camera, the mixins and tests.
The camera's position is overridden; there is no second entity, so movement packets and `HumanRotation` stay as they are.

- `smartCull = false` the whole time it is open, else Sodium leaves out about half of the sections (found 2026-12-28, not tested in the game).
- It reaches as far as chunks are loaded around the player. Longer routes are made by walking in between.
- **With a bot running**, which the old one refused: the player's movement keys and mouse belong to the camera, the bot's to
  the body. So `WalkKeys.playerPressing` and `BotOwnInput` must not count the camera's keys as the player's own input (they would stop or
  pause the bot), and the bot's key state must not move the camera. Damage does not close it then; the bot's failsafes watch over
  that. A failsafe stop closes it, so that the player sees what happened.

## Model

`XclipsenWaypoint` gets `action` (text, empty: a plain waypoint) and the few option fields of the table above. `etherwarp` and
`etherwarpChain` stay what the keybind "Etherwarp waypoint" reads; the action Etherwarp sets `etherwarp`. Old configs load as they
are: an etherwarp waypoint shows as Etherwarp. Defaults, `copy()`, normalization, limits and export are changed together. The
Skyblocker format keeps working in both directions; the actions go along as extra fields, if Skyblocker ignores those (to check).

## Order of the PRs

Each one is merged by itself, with tests, and is of use without the next.

1. **Actions in the waypoints:** model, config, import and export, type and options on the Waypoints page, type chips to drag. Needs
   `feat/menu-waypoints`.
2. **Freecam** as a module, also with a bot running. Test in the game: an Auto Miner run watched from above.
3. **Editor in the game:** bar, set, remove, move, insert, undo, settings of a point, Alt, both views, commands.
4. **Bot, part 1:** Move, Walk, Etherwarp, Wait, Place, Use item; module, key, launcher, HUD, failsafes, test run from the editor.
5. **Bot, part 2:** Mine, then Click. After that the mining round is complete.

Builds go to `privat` after 2, 3, 4 and 5, each with a short list of what la should try.

**Checks without the game:** unit tests for the model, the order of points, insert and undo, the choice of the next point, Place's "needed" and
which input is taken; screenshots of the page and the bar; routes on the stored island maps with the travel sims.
**Only in the game:** the freecam with Sodium, whether really no click gets through, deployables and their range, how NPC menus close.

## Open facts to look up while building

- Plasmaflux and the other power orbs: name and text of the armour stand, duration, range.
- The ranges of Umberella and lanterns, for "too far away".
- Whether Skyblocker's import ignores unknown fields.
- How much room around the player has to be loaded to check an etherwarp point's line of sight from the freecam.
