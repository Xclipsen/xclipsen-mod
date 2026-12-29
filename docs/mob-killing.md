# Mob Killing

A bot that kills the mobs of a list on any island (`mobkill/`, module `MOB_KILLING` in SkyBlock, first built for the Rift Vampires).
It walks and warps with the shared `Traveler` (`docs/travel.md`), hits with a left click and stops through the shared failsafes
(`docs/bot-safety.md`). It sends nothing a player's own keys, mouse and hotbar would not send.

Start: the B launcher, its own key, `/xclipsen mobkilling start|stop`. The list: `/xclipsen mobkilling`. State:
`/xclipsen dev mobkilling status`. Not on private islands, in gardens, dungeons, Kuudra, the Dark Auction or Mineshafts.

| Piece | What it does |
|---|---|
| `MobKillingRule`, `MobTemplate` | one mob of the list; the templates (Hub Ghouls: Crypt Ghoul, Golden Ghoul; Zombie Slayer: the same, and the Revenant Slayer on; Rift Vampires: Thrall, Fledgling, Splatter; Rift Cruxes: Shy, Shadow, Volt, Scribe, Frozille; Puff) |
| `MobScanner`, `MobMatcher` | the mobs of the loaded world every 5 ticks, each with the entry it matches (`EntityLabels`, `MobNametag`: the labels above it) |
| `MobSuggestion` | the kinds of mobs around the player for the list's add view |
| `MobTargeting`, `MobSkips`, `MobContest` | which mob is next, which ones rest, which ones another player is at |
| `MobHits` | the hits sent and what came of them: kills, one-hit mobs, mobs that take no damage |
| `MobFootwork` | the keys in a fight |
| `ImpactAim`, `MobImpacts` | the Wither Impact of a Hyperion: where to look, the mana, the teleport ([Wither Impact](#wither-impact)) |
| `MobHealer` | the heal item |
| `MobPatrol` | the places mobs were seen and killed at |
| `ShutIn` | how long no way has led out of where it stands |
| `FightLog` | the numbers of the fights that take several hits ([Numbers of the fights](#numbers-of-the-fights)) |
| `RiftState` | the Rift Time of the action bar, the Splatter and its hearts |
| `crux/` | the Rift's mobs that cannot be hurt for a while, and the Puffs ([The Rift's cruxes](#the-rifts-cruxes)) |
| `MobSlayer`, `slayer/` | Revenant quests: the own boss and minibosses, Maddox ([Revenant slayer](#revenant-slayer)) |
| `MobKillingBot` | the run, tick by tick |
| `MobKillingHudElement` | what it is doing, its mob, the slayer quest and the Rift Time, above the loot of the run (`docs/loot-tracking.md`) |

## The list

An entry names a mob by what its label says without level and health (`[Lv30] Crypt Ghoul 2,000/2,000❤` is `Crypt Ghoul`), or, for
mobs without a label, by type and armor. All filters that are set must fit. Each entry has a priority (0 to 10) and may have a weapon
slot of its own. When several entries fit, the highest priority counts, then the upper one.

- A real player never matches. Bodies shaped like a player and armor stands with a head count only when their label shows health: the
  others are NPCs and decoration.
- The screen edits a working copy. A running bot keeps the list it was started with.

## Which mob is next

1. All loaded mobs that match count. Left out are those that rest, those another player is at, and slayer bosses whose label names
   another player (`<name>'s SLAYER BOSS`, before October 2026 `Spawned by:`; `SlayerOwnerTag`).
2. With the Revenant slayer on, the own boss and then the own minibosses come before all. A mob that hurt the player in the last 5 s comes first, then the highest priority, then the shortest way. The ways to the nearest 24
   mobs come from one search over 72 blocks; one without a known way counts as 40 blocks plus twice its distance.
3. The current one stays unless another of the same rank is 40 % and 5 blocks nearer.

**No wait between two mobs** (la, 2026-12-28: it stood and looked around after each kill, up to a second):

- The search goes outwards and ends once nothing it could still find would be chosen (`MobTargeting.isSure`).
- While a fight goes on, the ways to the mobs after it are looked up already (`lookAhead`): from where the bot will most likely stand when
  its click leaves, or from the landing of a Wither Impact, again every second. They are good for 2 s.
- When there is nothing to go by yet, the feet run up to 5 ticks' way on towards the nearest mob in sight, and the search begins at the
  cell they run to (`Traveler.survey`, `start`). A mob that comes into reach meanwhile is fought at once.
- **On the way** a slow player sprint-jumps where that is faster (`docs/travel.md`), but none begins that would come down within 5.5 blocks
  of the target: about the last 12 are run, as a fight begins with the feet on the ground.

Another player is at a mob when they swing at it (5 blocks), when it takes damage that is not the bot's with them within 8 blocks, or
when they stand within 3 blocks and look at it. That holds for 5 s. A mob the bot has hit already it keeps.

A mob rests when nothing hurts it (15 s: 6 hits over 2 s without damage; over 15 s for one that flashes red and whose label rounds its
health, from 1M on), when no way leads to it (20 s), when it could not be hit for
5 s (10 s), or when the hearts do not do for a Splatter (15 s).

**No way out** (`ShutIn`): when a trip is given up because the feet are shut in (`Traveler.isShutIn`: all they get to is known, and less than 1000
cells), the bot tries the other mobs and places for 35 s more. In that time a warp of the Aspect of the Leech may take the mana kept for the heal
item, whose 60 mana take 30 s to come back. If none leads out either, it stops with the alarm: "shut in: no way out of here, on foot or by warp". A
fight, a way to a mob, running from the mobs or a break starts the time over. Outside the Rift no warp is planned out of a closed hole, so there it only stops.

## The fight

- **One hit is enough** once an entry's first mob died of one: the bot runs at it, hits and goes on to the next one without waiting; the
  kill is counted when it shows, up to 3 s later. Two survivors of the last six end that, three clean kills in a row bring it back.
- **Others** are kept at the edge of the reach: back when they come closer, after them when they leave, sideways in between. No step
  leads over an edge, into a wall, water or anything harmful, the run still in the body included; where it would, sneaking holds it.
- 7 to 10 clicks a second, only with a mob of the list under the crosshair. A mob beside it that dies within 14 ticks counts as well (Cleave).
- No mob in sight: after 4 ticks it walks to a place where a mob of the current list turned up or died before: near, busy and recent ones
  more often, up to 80 per island. They are kept in `config/Xclipsen/mob-places.json`, written when a run ends. After 10 minutes without a
  mob it ends.

## Wither Impact

A weapon whose text has "Ability: Wither Impact" (a Hyperion, Astraea, Scylla or Valkyrie with all three Wither Scrolls) is right-clicked
into the mobs while there is the mana for it. By the wiki it moves the player up to 10 blocks ahead, then hits everything within 6 blocks,
with a cooldown of 3 ticks. Off with **Wither Impact**; never in the Rift, where the item does not work.

- **Where to look** (`ImpactAim`): at the floor beside a mob, in the middle between two, or at the own feet; the landing is that of an instant
  transmission of 10 blocks (`Transmission`). The look that hits the most mobs counts, turning around is worth half a mob. A mob counts
  within 5 blocks of the landing, also behind a wall (la, 2026-12-28: the hit goes through walls), one within 6 a little. The landing needs
  harmless ground at most 2 blocks below it and no pad.
- **Which mob to go to**: the way to a mob is shared among those one click there hits, so a group is worth a longer way (`MobTargeting`).
- **The feet never stop** (`MobFootwork.onward`; la, 2026-12-28: standing still while it aims is not human). While the camera turns, the
  teleport is under way or the server has not answered yet, they run on towards the mob, and around it within 3 blocks. One mob done, the
  next fight begins in the same tick. No step leads over an edge or into harm, as in every fight.
- **Not at all** when a mob that another player is at, or another player's slayer boss, is within 6.5 blocks of the landing, and not with a
  player, an NPC, an armor stand, a button or a chest under the crosshair. A mob in reach that is an armor stand, or that no click left for in
  2 s, gets the left click.
- **From how far**: up to 15 blocks, so the last part of a way to a mob is a click instead of steps.
- **Mana** (`MobImpacts`): the cost in the item's text and, with a heal item, the mana for one heal; clicks the action bar does not show yet
  are taken off. With less than half of the mana left a single mob in reach gets the left click, and so does everything without mana.
- The next click waits for the teleport, but no longer than the server takes to answer, and at a mob that was hit once for the answer. The
  failsafe takes one jump of up to 13 blocks within 2 s of a click for the bot's own.
- A refusal ("NOT ENOUGH MANA") takes the hits of the last click back, when that was the last use click of all.
- Mobs around a landing that flash or die right after it count as hit by the bot, also those the aim did not count on.

Not measured on Hypixel yet: whether a look at the floor under the feet moves the player to the middle of the block.

## Health

- Below **Heal Below** it right-clicks the item in the **Heal Item** slot. The health is the share of the bar. The client gives a right click at an
  armor stand to that and not to the item, so the bot looks over a mob that is one (a head on an unseen stand), or one in the way, meanwhile.
- Without the mana for it (what the item's text says, else 50) it runs from the mobs until there is some, 2 minutes at most. It only goes where the
  way back is open: nothing on the way there goes down farther than a step or a jump leads up again, ladders aside, and no leap crosses a gap
  (`WalkSearch.leadsBack`).
- In the Rift no warp with the Aspect of the Leech touches the mana for one heal (`TravelOptions.manaReserve`). A warp of tier 2 costs 60,
  the melon 50, so with 100 mana the bot walks all the way. **Warp With Heal Mana** (off by default) lets a warp take it at 90 % health
  or more.
- No item left, or four uses without effect: in the Rift a stop with the alarm, everywhere else it says so once and fights on without.
  With no heal item set it is the same once the health is low.
- **Splatter** (Rift): it takes 8 hearts of the player's most when it is nearly dead, so it is hit only with more than those, healed up
  before. The hearts it knocks out show as heart particles; the bot walks over them while some of its hearts are missing.
  The one that has just taken them is finished off first, before the hearts are picked up: it has little health left then.
- **Rift Time over**: it ends without the alarm one second before, and a world change in the last 20 s counts as that.

Outside the Rift, **Random Breaks** let it stand still for 1 to 3 minutes every 20 to 40.

## Revenant slayer

With **Revenant Slayer** on (off by default; not in the Rift) the bot runs Revenant Horror quests while it kills the zombies of the list.
The template "Zombie Slayer" adds the ghouls of the Crypts and turns it on. The boss comes where the player stands, and afterwards the
bot goes on as before.

| Part | What it does |
|---|---|
| `slayer/SlayerRun` | one run: when the next quest is started, what is the player's, lost quests, the coins spent. Pure, unit tested, as is all of `slayer/`. |
| `slayer/SlayerQuestState`, `SlayerTexts` | the quest by the sidebar and Hypixel's chat lines |
| `slayer/RevenantAttribution`, `OwnBossMemory` | whose the bosses and minibosses are |
| `slayer/MaddoxFlow`, `MaddoxTexts` | the call and the clicks in his menus |
| `slayer/AtonedDangers` | the TNT and the lightning of the boss of tier V |
| `mobkill/MobSlayer` | shows all of them the game and carries out what they say |

**Whom it fights.** `MobSlayer.rules` adds entries for the boss and the five minibosses to the run's list; the player's list stays as it is.

- The own boss is the one whose label names the player, and it stays theirs when that label is not to be seen for a while. It comes before
  everything, then the own minibosses: one that shows up within 15 blocks of the player and 3 s of the chat line. No break
  begins while the boss lives, another player hitting it changes nothing, and it is never left alone for more than 2 s.
- A boss with another name, or with none, is never hit, neither with a click nor by a Wither Impact. A miniboss that is not known to be the
  player's is left alone while another player is within 16 blocks, else it is taken like any mob of the list, before the ghouls.
- **Boss Weapon** and **Miniboss Weapon** are hotbar slots, `Weapon` the module's. With a slot that holds no Hyperion everything there is a
  left click, so a Reaper Falchion makes the kill itself: no Wither Impact is sent while an own miniboss is the next.
- **Tier I to IV** take a Wither Impact like any mob. **Tier V** (Atoned Horror) takes no damage from abilities (la, 2026-12-28): only the
  left click, and no Wither Impact at all while it lives, to save the mana.
- **The boss of tier V** also puts a circle of other blocks under the player, whose TNT heals it: the feet leave it the shortest way and take
  no step onto it. "Boom!" over its head announces lightning within 7 blocks after 5 s: the bot goes 10.5 blocks off, comes back after that.

**The next quest.** Once one is over, lost ones too:

1. It looks at the sidebar for a new one: 3 s, 6 s when the quest completed by itself, 30 s when Auto-Slayer has paid for one in this run.
   Hypixel does not say in the open whether Auto-Slayer is on, so what counts is whether a quest comes.
2. Else, once no mob that has hit it in the last 5 s is alive and its health is above **Heal Below** (with a heal item), it stands still and sends
   `/call maddox` (`/call slayer` when nobody answers), follows the `[OPEN MENU]` link of his answer (only `/cb <id>`) and clicks:
   `Slayer` → the Revenant Horror, `Revenant Horror` → the tier, `Confirm` → Confirm. The items are found by name and text, each click
   comes 0.25 to 0.65 s after the menu. The tier is **Quest Tier** (IV) for the first quest, then that of the last one.
3. An item that is not there, or a menu that does not come within 4 s: nothing is clicked, the menu is closed, the bot says it once and goes on
   without a quest; it tries again after 30 s. The same when its health gets low meanwhile. A menu that comes up to 5 s too late is closed,
   no alarm. Too few coins (**Minimum Purse** and the cost), nobody picking up, a fight: again after 10 to 60 s. No Abiphone, no reception,
   a locked tier: not again in this run.

Any other menu stops the bot as before (`docs/bot-safety.md`). Another slayer's quest is never cancelled: the run does without the
Revenant then. Two quests lost in a row end the run with the alarm. What the quests cost goes off the session's profit (`Costs` in the HUD).

**Not known for sure**, and therefore in the log (INFO, `xclipsen_mod/mobkilling`): every line of his answers, each menu with the names and
texts of its items (among them Auto-Slayer's), each label over the own boss once, the steps of a call. The names of the menus and items
are from guides and other mods, not from a scan; so are the "Boom!", the blocks of the circle and the radius of the lightning. Neither is
known whether a call during a fight is refused.

## The Rift's cruxes

Shy, Volt, Shadow, Scribe and Frozille cannot be hurt for a while in every fight and take Rift Time from a player who goes on as with any
other mob. They have fights of their own in `mobkill/crux`; the Splatter does not need one (its hearts are the bot's business), all other
mobs are fought as before; the Puff has [a farm](#puff). The template "Rift Cruxes" puts the five on the list. The numbers come from eight videos read frame by frame (most
of 2023), guides and other mods, and for Shy, Volt and Shadow from la's log and clips of 2026-12-28; what is still open: [What to measure](#what-to-measure-in-the-fights).

### How it is built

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

While `CruxFights` has the body there is no warp with the Aspect of the Leech (`allowTravel`): it would take the look, and the mana of the
blowgun. The way to a mob may have one.

The tag stays through every phase with the health it had. A phase begins

- with the hit that takes the tag to the mark: Volt, Scribe;
- with the **next** hit that counts, which does no damage: Shy, Shadow. One hit in about ten ticks counts;
- when the mob shows it: a line, a head, blocks, ground that breaks open; or when hits did nothing for 25 ticks.

A mob first seen below its mark had its phase already and is simply hit. Each phase has a limit (Shy 10 s, Volt and Scribe 20 s, Shadow 12 s,
Frozille 16 s); after it the mob is left alone for 10 s, or hit again where that is safe. A tag that is gone for a second means the mob is.

### Their fights

- **Shy** (82 health, then one more hit): the look turns to the far side, level, in 0.3 to 0.5 s once the line ("Look away!", ...) is there, which leaves about 2 s. It follows the
  Shy, which moves, and the feet go 4 blocks off. It turns back 0.3 s after the line is gone. If no line shows within 1.2 s of the last damage it turns all the same, for 4 s.
  The line of *any* Shy within 12 blocks counts, also while the bot travels or fights something else: no look within 80 degrees of it, but to the middle of the widest gap
  between them, or straight up when they are all around. A line that stays for more than 10 s becomes a circle of 12 blocks to keep out of.
- **Volt** (69): hit on until the emerald shows (or 0.8 s), then onto it when the feet are there within 48 ticks of its showing (it strikes after 52), else out of 7 + 3 blocks, with the first steps before the way is found.
  A new emerald comes before each of the three strikes, 74 to 78 ticks after the last one. Out of the circle the bot goes on with other mobs; with none around it comes back for the next emerald. Struck at 7 blocks
  or farther out the circle grows by 3. It is over when the glyphs (`enchant`) fly around it again, after about 11.6 s, or its head shows no lightning any more, or after 12.5 s. The head may be worn by another
  entity at the same place. Volts that others hit only have the circle.
- **Shadow** (85, then one more hit): leaves with that hit, away from it, and runs on in a loop: at each leg to a cell that has another way back than the one there, not over its own track, about 30 blocks around the place, and
  never so that a Shadow behind the feet, as fast as they are, could catch up on the turn. While it is down the ground breaks open over it (`block` and `large_smoke` particles, about three a tick, from 10 ticks after
  the hit on); with no sign of that within 18 ticks it did not dig, and the next hit is that one. It clicks (flint and steel) and comes up 5 ticks later, 52, 95 and 139 ticks after the hit; 15 ticks after the third click it is
  up for good, or when the ground is whole for a second.
- **Gates** between the areas ("Costs 3m00s Rift Time to enter!", "Secure ... to enter"): no way, no run and no first step leads within 3.5 blocks of such a line. They take Rift Time or let nobody through.
- **Scribe** (66): looks at the coal blocks, the one nearest to the look first, and circles at 5.5 blocks from the first block on. A block that is hidden or does not turn in 12 ticks is
  walked over. No fight within 20 blocks of the Temporal Pillar, no step within 12.
- **Frozille** (no health tells, see below): the phase is on with nine new blocks of ice around it or the line "BOOM! in 9.5s" over its tag. One click per block, none again before 6 ticks; the island's own ice, remembered
  before the first hit, is left alone. With ice left a second before the boom the feet run. After it the mob is still there and takes one more hit. Only with 100 % Living Metal in all four
  armor parts and 240 s of Rift Time; else it is skipped, said once in chat, and the Living Stillness is closed for all ways.

### Puff

A farm, not a fight, with a template of its own ("Puff"). Puffs only appear over a player who moves on the Mountaintop (read from the sidebar), hang there and vanish after 100 s. A killed one takes the next within 10 blocks along,
one every half second, and the crux of each is likelier than the last one's, sure from the tenth on. `PuffFarm` decides, `PuffLaps` finds the way:

1. **Collect**: laps with the shared traveler, as high up as there is room for them, only over cells without an edge within two blocks (below there is nothing). Sprint jumps on the straight stretches are the walker's (`docs/travel.md`), only where they are faster than the sprint.
2. **Start** once 13 hang together, or the oldest of them for 80 s: with the Blowgun setting on, it stands and shoots the nearest one it sees (right click, about four shots; six without
   any effect, and it takes another one). The mana for the heal item stays. Without a blowgun, a sight or the mana the weapon does it, as with any other mob, where one hangs within three blocks of the eyes. With none to be
   seen or reached it runs on and looks from there; after 15 s without success it tries again 5 s later.
3. **Chain**: waits until none has gone for 2 s.

Other mobs of the list come first. Drinking a Gravity Splash Potion (vending machine at `16 139 18`) before is worth it: Puffs appear twice as often. The bot does not do that by itself. Without the zone "Mountaintop" it says once
that it has to go up there; it does not go by itself.

### What to measure in the fights

`/xclipsen dev mobkilling status` shows the fights, the circles and the Rift Time lost per ability. The log (INFO, `xclipsen_mod/mobkilling`) has
a line at the beginning and end of each phase with the sounds and particles noticed near the mob, one for each emerald with the way to it, and one for each loss with the state, the
order, the distance and the angle between the look and the mob.

| Constant | Value | Open |
| --- | --- | --- |
| `ShyTactic.SAFE_DEGREES`, `RANGE` | 80 degrees, 12 blocks | 58 to 65 degrees were safe twice, 3 were not; nothing is known in between, nor from which distance a look counts |
| `ShadowTactic.HEALTH` | 85 | it dug in at 71 to 75 and at 79, not at 98 |
| `RunLoop.KEEP_OFF` | 3 | how near a bump has to come up to hit; it hit at 0.96 blocks |
| `VoltTactic.RADIUS`, `RESERVE` | 7, 3 | the real circle: struck at 7.5 blocks, not at 10 and more |
| `CruxFights.HEAD_BESIDE` | 2 | which entity wears the head: the line at the beginning of a phase tells whether it was found |
| `CruxFights.GATE_RADIUS` | 3.5 | how far from its line a gate reaches |
| `FrozilleTactic.CUBE_BLOCKS` | 9 | whether the cube comes at 20 health at all: on the videos at 5, never at 31 or 23 |
| `FrozilleTactic.AGAIN_TICKS`, `CruxFights.ICE_CLICK_TICKS` | 6, 3 | how many clicks the server takes; players break the cube in 4 to 5 s |
| `ScribeTactic.LOOK_TICKS`, `ON_IT_DEGREES` | 12, 7 | a look turns a block at once on the videos; how exact it has to be |
| `ScribeTactic.PILLAR_BLOCKS`, `CruxFights.PILLAR_RADIUS` | 20, 12 | how far the Temporal Pillar pulls |
| `CruxFights.METAL_KEY`, `LivingMetal` | `lm_evo` | how the armor tells its Living Metal (logged once) |
| `CruxFights.SHOT_TICKS`, `PuffFarm.SHOT_BLOCKS` | 8, 24 | how fast and how far the blowgun shoots; whether it flies straight |
| `CruxFights.PUFF_HALF` | 0.22 | whether the shot hits the head that shows or the stand under it |
| `PuffFarm.BATCH` | 13 | whether more in one go is worth the wait |
| `PhaseTactic.VAIN_TICKS` | 25 | hits that do nothing |

## Numbers of the fights

How fast a Fledgling runs and how often it hits is only assumed in the simulation. So the bot measures it (`FightLog`), from its target, the player and
the blows it notes anyway; nothing is searched for it. Every fight that took two hits or more is one line in the log (INFO, `xclipsen_mod/mobkilling`), here with
made-up numbers:

`Mob Killing fight: Fledgling killed: 14.2 s, hits 31, blows taken 5 (10 health, from 1.6 blocks, 2.9 at most, every 20 ticks), runs up at 5 blocks/s`

`/xclipsen dev mobkilling status` has the same for all fights of the run with a kind (`measured=[...]`), averages for one fight.

- The name is that of the entry in the list, so no player's name gets into it. "left" instead of "killed": given up, out of sight for 10 s, or the run ended.
- The hits are the clicks that left at it, not those that did damage: a vanilla server, and the simulation, takes no more than one every
  half a second.
- The time counts the ticks at the mob, not the way there. The blows are those the server or the distance puts down to this mob, also on the way and while it flees.
- The health is what the bar loses within 3 ticks of a blow. Outside the Rift that is a share of the real health.
- Distance, ticks between two blows (up to 100) and speed are the middle value. The distance goes from the eyes to the mob's body as the client shows it.
- The speed counts only ticks in which the mob has run straight at the player for more than 5, from 16 to 3 blocks away.
- Mobs that die of one hit are left out.

## What only the game can show

The tests (`src/test/.../mobkill`) run the rules and, on a simulated body, the feet. Open until somebody has watched it in the game:

- everything in the table [above](#what-to-measure-in-the-fights);
- the labels of the Rift Vampires, and that a click on a Fledgling or on the Splatter's stand counts as a hit;
- whether a Splatter lowers the most health there is, and the particles of its hearts;
- that the run ends by itself with the Rift Time, now that its new sign in the action bar is known;
- how Hypixel shows a mob that takes no damage, and how far the vanilla red flash can be trusted for it;
- the Revenant slayer: Maddox' menus, the labels of the own boss, both attacks of tier V ([above](#revenant-slayer));
- that the edge of the reach keeps the health up against real mobs with the player's own speed and ping.
