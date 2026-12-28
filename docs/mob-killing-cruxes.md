# Mob Killing: the Rift's crux mobs

Shy, Volt, Shadow, Scribe and Frozille cannot be hurt for a while in every fight and take Rift Time from a player who goes on as with any
other mob. They have fights of their own in `mobkill/crux`; the Splatter does not need one (its hearts are the bot's business), all other
mobs are fought as before. The template "Rift Cruxes" puts the five on the list. Everything here comes from guides and other mods, **nothing
was measured**: see [What to measure](#what-to-measure).

## How it is built

| Part | What it does |
| --- | --- |
| `MobTactic` | One per kind of mob, one instance per mob. Gets a `MobView` each tick, answers with a `MobOrder`. No Minecraft client, unit tested. |
| `PhaseTactic` | What all share: hit until the phase begins, dodge, hit again. The time limit is here. |
| `CruxFights` | The driver: shows the tactics the world and carries out their orders with the bot's own means (shared traveler, `MobFootwork`, `HumanRotation`, guarded clicks of `AutomationInput`). Keeps the danger zones and the losses. |
| `RunLoop` | Picks cells of a survey: out of a circle, or on in a run that never leads into a dead end. |
| `DangerZones` | Circles nobody walks into. The bot's survey leaves out mobs whose way leads through one. |
| `WatchedBlocks` | Coal or ice that was not there when the fight began. |

`MobKillingBot` asks `CruxFights` in a few places: `watch` every tick, `look` with every scan, `tick` before its own states (true: the
body is taken), `allows` and `isOpen` when it picks a mob, `hidden` so that a mob without a tag is not counted as dead. A mob with a new
fight needs a class, a line in `CruxMobs` and tests in the arena (`CruxArena`, which plays the server's side).

A phase begins when the tag's health crosses the mark, when the mob shows it (a line, a head, blocks), or when hits did nothing for 25 ticks. A mob first seen below
its mark had its phase already and is simply hit. Each phase has a limit (20 s, Shadow and Scribe 35 s, Frozille 16 s); after it the mob is
left alone for 10 s.

## The fights

- **Shy** (from 82 health): the look turns to the far side, level, in 0.3 to 0.5 s, and the feet go 4 blocks off. It turns back when the line ("Look away!", ...) is
  gone for half a second and the tag is back, without any line after 8 s. The line of *any* Shy within 12 blocks counts, also while the bot
  travels or fights something else: the look goes to the middle of the widest gap between them, or straight up when they are all around.
  A line that stays for more than 20 s becomes a circle of 12 blocks to keep out of.
- **Volt** (from 69): out of 7 + 3 blocks at once. The bot goes on with others outside the circle and comes back first when the head shows no lightning any more, at the
  earliest after 12 s. Struck at 7 blocks or farther out the circle grows by 3. Volts that others hit have the same circle.
- **Shadow** (gone from 59 on): runs on in a loop, at each leg to a cell that has another way back than the one there, until it came up three times (flint and steel, or
  a loss by its bump) or its tag is back for a second. Never back over its own track, about 20 blocks around the place.
- **Scribe** (from 66): looks at the coal blocks, the one nearest to the look first, standing while it draws and circling at 5.5 blocks after. A block that is hidden or does not turn in 12 ticks is
  walked over. No fight within 20 blocks of the Temporal Pillar, no step within 12.
- **Frozille** (from 31): one click per new block of ice, none again before 6 ticks; the island's own ice, remembered before the first hit,
  is left alone. With ice left after 9 s the feet run to 16 blocks. Only with 100 % Living Metal in all four armor parts and 240 s of
  Rift Time; else it is skipped, said once in chat, and the Living Stillness is closed for all ways.

## What to measure

`/xclipsen dev mobkilling status` shows the fights, the circles and the Rift Time lost per ability. The log (INFO, `xclipsen_mod/mobkilling`) has
a line at the beginning and end of each phase with the sounds and particles noticed near the mob, and one for each loss with the state, the order, the distance and
the angle between the look and the mob.

| Constant | Value | Open |
| --- | --- | --- |
| `ShyTactic.SAFE_DEGREES`, `RANGE` | 90 degrees, 12 blocks | from which angle and distance the server counts a look |
| `ShyTactic.UNSEEN_TICKS`, `QUIET_TICKS` | 160, 10 | how long the phase is, whether the look is checked once or all the time |
| `VoltTactic.RADIUS`, `RESERVE`, `PHASE_TICKS` | 7, 3, 240 | the real circle, the time to the first strike |
| `ShadowTactic.HEALTH`, `BACK_TICKS` | 59, 20 | health or number of hits; whether its tag shows at a bump |
| `CruxFights.BUMP_SOUND` | flintandsteel | whether the click sounds at each bump, and how near |
| `ScribeTactic.ON_IT_DEGREES`, `LOOK_TICKS`, `DRAWING_TICKS` | 7, 12, 20 | how exact and how long a look has to be |
| `ScribeTactic.PILLAR_BLOCKS`, `CruxFights.PILLAR_RADIUS` | 20, 12 | how far the Temporal Pillar pulls |
| `FrozilleTactic.AGAIN_TICKS`, `CruxFights.ICE_CLICK_TICKS` | 6, 3 | how many clicks the server takes |
| `CruxFights.METAL_KEY`, `LivingMetal` | `lm_evo` | how the armor tells its Living Metal (logged once) |
| `PhaseTactic.VAIN_TICKS` | 25 | hits that do nothing |
