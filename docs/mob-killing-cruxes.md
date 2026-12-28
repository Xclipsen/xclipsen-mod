# Mob Killing: the Rift's crux mobs

Shy, Volt, Shadow, Scribe and Frozille cannot be hurt for a while in every fight and take Rift Time from a player who goes on as with any
other mob. They have fights of their own in `mobkill/crux`; the Splatter does not need one (its hearts are the bot's business), all other
mobs are fought as before; the Puff has [a farm](#puff). The template "Rift Cruxes" puts the five on the list. The numbers come from eight videos read frame by frame (most
of 2023), guides and other mods; **none was measured with this bot**: see [What to measure](#what-to-measure).

## How it is built

| Part | What it does |
| --- | --- |
| `MobTactic` | One per kind of mob, one instance per mob. Gets a `MobView` each tick, answers with a `MobOrder`. No Minecraft client, unit tested. |
| `PhaseTactic` | What all share: hit until the phase begins, dodge, hit again. The time limit is here. |
| `CruxFights` | The driver: shows the tactics the world and carries out their orders with the bot's own means (shared traveler, `MobFootwork`, `HumanRotation`, guarded clicks of `AutomationInput`). Keeps the danger zones and the losses. |
| `RunLoop` | Picks cells of a survey: out of a circle, or on in a run that never leads into a dead end. |
| `DangerZones` | Circles nobody walks into. The bot's survey leaves out mobs whose way leads through one. |
| `WatchedBlocks` | Coal, ice or an emerald that was not there when the fight began. |

`MobKillingBot` asks `CruxFights` in a few places: `watch` every tick, `look` with every scan, `tick` before its own states (true: the
body is taken), `allows` and `isOpen` when it picks a mob, `hidden` so that a mob without a tag is not counted as dead. A mob with a new
fight needs a class, a line in `CruxMobs` and tests in the arena (`CruxArena`, which plays the server's side).

The tag stays through every phase with the health it had. A phase begins

- with the hit that takes the tag to the mark: Volt, Scribe;
- with the **next** hit that counts, which does no damage: Shy, Shadow. One hit in about ten ticks counts;
- when the mob shows it: a line, a head, blocks, a tag that sinks into the ground; or when hits did nothing for 25 ticks.

A mob first seen below its mark had its phase already and is simply hit. Each phase has a limit (Shy 10 s, Volt and Scribe 20 s, Shadow 8 s,
Frozille 16 s); after it the mob is left alone for 10 s, or hit again where that is safe. A tag that is gone for a second means the mob is.

## The fights

- **Shy** (82 health, then one more hit): the look turns to the far side, level, in 0.3 to 0.5 s once the line ("Look away!", ...) is there, which leaves about 2 s. It follows the
  Shy, which moves, and the feet go 4 blocks off. It turns back 0.3 s after the line is gone. If no line shows within 1.2 s of the last damage it turns all the same, for 4 s.
  The line of *any* Shy within 12 blocks counts, also while the bot travels or fights something else: no look within 80 degrees of it, but to the middle of the widest gap
  between them, or straight up when they are all around. A line that stays for more than 10 s becomes a circle of 12 blocks to keep out of.
- **Volt** (69): hit on until the emerald shows (or 0.8 s), then onto it when the way takes under 2 s, else out of 7 + 3 blocks. A new emerald comes before each of the three strikes. Once
  out of the circle it stays out, and the bot goes on with other mobs. Struck at 7 blocks or farther out the circle grows by 3. It comes back first when the head shows no
  lightning any more, at the earliest after 12 s. Volts that others hit only have the circle.
- **Shadow** (85, then one more hit): leaves with that hit, away from it, and runs on in a loop: at each leg to a cell that has another way back than the one there, not past the Shadow and not over its own track,
  about 20 blocks around the place. Back when its tag is up for half a second, not before 4.3 s, after 8 s in any case. A hit that did not make it dig shows after 1.2 s: the next one then.
- **Scribe** (66): looks at the coal blocks, the one nearest to the look first, and circles at 5.5 blocks from the first block on. A block that is hidden or does not turn in 12 ticks is
  walked over. No fight within 20 blocks of the Temporal Pillar, no step within 12.
- **Frozille** (no health tells, see below): the phase is on with nine new blocks of ice around it or the line "BOOM! in 9.5s" over its tag. One click per block, none again before 6 ticks; the island's own ice, remembered
  before the first hit, is left alone. With ice left a second before the boom the feet run. After it the mob is still there and takes one more hit. Only with 100 % Living Metal in all four
  armor parts and 240 s of Rift Time; else it is skipped, said once in chat, and the Living Stillness is closed for all ways.

## Puff

A farm, not a fight, with a template of its own ("Puff"). Puffs only appear over a player who moves on the Mountaintop (read from the sidebar), hang there and vanish after 100 s. A killed one takes the next within 10 blocks along,
one every half second, and the crux of each is likelier than the last one's, sure from the tenth on. `PuffFarm` decides, `PuffLaps` finds the way:

1. **Collect**: laps with the shared traveler, as high up as there is room for them, only over cells without an edge within two blocks (below there is nothing), with jumps on straight and level parts.
2. **Start** once 13 hang together, or the oldest of them for 80 s: with the Blowgun setting on, it stands and shoots the nearest one it sees (right click, about four shots; six without
   any effect, and it takes another one). The mana for the heal item stays. Without a blowgun, a sight or the mana the weapon does it, as with any other mob, where one hangs within three blocks of the eyes. After 15 s without
   success it runs on and tries again 5 s later.
3. **Chain**: waits until none has gone for 2 s.

Other mobs of the list come first. Drinking a Gravity Splash Potion (vending machine at `16 139 18`) before is worth it: Puffs appear twice as often. The bot does not do that by itself. Without the zone "Mountaintop" it says once
that it has to go up there; it does not go by itself.

## What to measure

`/xclipsen dev mobkilling status` shows the fights, the circles and the Rift Time lost per ability. The log (INFO, `xclipsen_mod/mobkilling`) has
a line at the beginning and end of each phase with the sounds and particles noticed near the mob, one for each emerald with the way to it, and one for each loss with the state, the
order, the distance and the angle between the look and the mob.

| Constant | Value | Open |
| --- | --- | --- |
| `ShyTactic.SAFE_DEGREES`, `RANGE` | 80 degrees, 12 blocks | 58 to 65 degrees were safe twice, 3 were not; nothing is known in between, nor from which distance a look counts |
| `ShadowTactic.HEALTH` | 85 | it dug in at 71 to 75 and not at 98; with 23 damage it has 79 |
| `ShadowTactic.DUG_BLOCKS` | 0.9 | how far the tag sinks |
| `CruxFights.BUMP_SOUND` | flintandsteel | whether the click sounds at each bump, and how near |
| `VoltTactic.RADIUS`, `RESERVE` | 7, 3 | the real circle: nobody on the videos walked away |
| `VoltTactic.REACH_TICKS` | 40 | whether the emerald is reached in time; whether it is a block of the world (else the name `SAFE` tells) |
| `FrozilleTactic.CUBE_BLOCKS` | 9 | whether the cube comes at 20 health at all: on the videos at 5, never at 31 or 23 |
| `FrozilleTactic.AGAIN_TICKS`, `CruxFights.ICE_CLICK_TICKS` | 6, 3 | how many clicks the server takes; players break the cube in 4 to 5 s |
| `ScribeTactic.LOOK_TICKS`, `ON_IT_DEGREES` | 12, 7 | a look turns a block at once on the videos; how exact it has to be |
| `ScribeTactic.PILLAR_BLOCKS`, `CruxFights.PILLAR_RADIUS` | 20, 12 | how far the Temporal Pillar pulls |
| `CruxFights.METAL_KEY`, `LivingMetal` | `lm_evo` | how the armor tells its Living Metal (logged once) |
| `CruxFights.SHOT_TICKS`, `PuffFarm.SHOT_BLOCKS` | 8, 24 | how fast and how far the blowgun shoots; whether it flies straight |
| `CruxFights.PUFF_HALF` | 0.22 | whether the shot hits the head that shows or the stand under it |
| `PuffFarm.BATCH` | 13 | whether more in one go is worth the wait |
| `PhaseTactic.VAIN_TICKS` | 25 | hits that do nothing |
