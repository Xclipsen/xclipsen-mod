# Spot Farming

A bot mode that farms chosen mobs at a chosen spot: it travels to the spot (walking, etherwarp, instant
transmission), picks the best matching mob there, walks into reach, kills it with the configured item and repeats.
This page is the design and the contract between its parts; it grows with the implementation.

## Scope

- Works on every SkyBlock island. A spot remembers the island it was set on; the bot only farms on that island
  (and in the testmod's dev world, `LocationTracker.currentIslandSource == "dev-override"`).
- Several mob kinds at once, e.g. Golden Ghouls and Crypt Ghouls in the Hub Graveyard crypts.
- Only genuine inputs: key presses through the existing KeyMapping overrides (`AutomationInput`, the movement input of
  the travel layer) and the camera through `HumanRotation`. No extra or unusual packets.
- Never runs together with the Hideonleaf bot.

## Parts

| Part | Package / files | What |
|---|---|---|
| Travel layer | `automation/travel` | The pathfinder extracted from the Hideonleaf bot: planner (A* over standing cells with walk, etherwarp and instant-transmission edges, `docs/hideonleaf-planner.md`) and the executor that runs a plan tick by tick. Used by both bots. |
| Spot Farming | `spotfarm` | Mob rules and matching, target choice, the bot's state machine, settings, ClickGUI, HUD, commands. |
| Simulation | `src/testmod` | The Hub as a second test world (from la's Bobby cache), simulated Crypt Ghouls and Golden Ghouls, unattended runs of the farm bot and of travel legs. |

## Mob detection

Hypixel shows a SkyBlock mob's name on a separate invisible armor stand above the mob, e.g.
`[Lv30] Crypt Ghoul 2,000/2,000❤` or `[Lv60] Golden Ghoul 45k/45k❤`. A mob rule matches on any combination of:

- **Name**: the associated nametag (shared label association with Custom ESP), formatting codes, level prefix and
  health suffix stripped; contains / exact / starts with, case-insensitive.
- **Look**: the entity type id (`minecraft:zombie`); blank matches any living mob (never players or armor stands).
- **Armor**: the worn armor's material (leather, chainmail, iron, golden, diamond, netherite), "none", or an item id
  part, with a minimum number of matching pieces.

Each rule has a priority. Preset *Hub Graveyard Ghouls*: Golden Ghoul (zombie, golden armor, higher priority) and
Crypt Ghoul (zombie, chainmail armor).

## Contracts between the parts

Spot Farming moves only through `spotfarm/SpotFarmTravel`, an adapter onto the travel layer's executor:

```kotlin
internal class SpotFarmTravel {
	enum class Status { IDLE, RUNNING, ARRIVED, FAILED }
	val status: Status
	val failure: String
	val active: Boolean
	fun goTo(player: LocalPlayer, x: Double, y: Double, z: Double, radius: Double, allowTeleports: Boolean, label: String): Boolean
	fun tick(client: Minecraft, player: LocalPlayer): Status
	fun cancel(reason: String)
}
```

The simulation drives the bot through `SpotFarmBot.start(client): String?` (null when started, else the reason),
`SpotFarmBot.stop(reason)`, `SpotFarmBot.isRunning` and `SpotFarmBot.statusLine()`, and reads its log lines:

| Line | Meaning |
|---|---|
| `[SpotFarm] STATE <from> -> <to> (<reason>)` | state change |
| `[SpotFarm] TARGET <label> id=<entity id> at <x,y,z> d=<distance> (<why>)` | target chosen |
| `[SpotFarm] KILL <label> at <x,y,z> after <ms> ms, <hits> hits` | kill counted |
| `[SpotFarm] STOP <reason>` | bot stopped |
| `[AutoTest] LEG <i>/<n> <from> -> <to>: <ARRIVED or FAILED reason> in <ticks> ticks, <teleports> teleports, <falls> falls` | travel test leg |

## Testing

- Unit tests (`src/test`): mob matching (name, type, armor), target choice, slot and item checks, click timing, stats.
- Simulation: `XCLIPSEN_SIM_WORLD=hub scripts/sim-autotest.sh` with the farm and travel scenarios (see
  `docs/testing.md`).
