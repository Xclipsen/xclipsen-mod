# Auto Fairy Souls

A macro of the Macro Launcher (SkyBlock, off by default) that goes to the Fairy Souls the played SkyBlock profile still misses, on the
island the player is on or on all islands in a row, right-clicks them, and exchanges them at Tia the Fairy at the end. Under it lies a memory: the list of the souls, and what each profile has found of it.
Recording runs always, also with every module off, and only looks on: no command, no menu click, no packet of its own. Package
`fairysouls/`, plus `SkyBlockProfile`.

## Pieces

| Piece | What it does |
|---|---|
| `FairySouls` | the 277 souls with a fixed place, from `assets/xclipsen/data/fairy-souls.json` |
| `SkyBlockProfile` | which profile is played: the id from Hypixel's chat line "Profile ID: ...", the name from its other profile lines and the tab list. Reset on a switch and on a disconnect |
| `FairySoulProfile` | what is known of one profile; saved per profile id in the account's file (`fairySoulProgress` in `config/Xclipsen/players/<uuid>.json`) |
| `SoulLedger` | puts the evidence together (pure) |
| `FairySoulMenu` | reads the counts of the open "Fairy Souls Guide" and of the tab list (pure) |
| `SoulImport` | what SkyHanni and Skyblocker wrote down before, once per profile |
| `FairySoulSaver` | writes the newest state, in the background or at once |
| `FairySoulTracker` | the callbacks and the tick; its `listener` hears every answer |
| `AutoFairySoulsBot` | the bot in the game: start, stop, failsafes, menus, trips, deaths. Implements `IslandBody` and `SoulBody` |
| `IslandRun` | the whole run: the counts, island by island, Tia (pure, behind `IslandBody`) |
| `IslandOrder` | which island next, and which ones not and why (pure) |
| `WorkshopSeason` | when Jerry's Workshop is open (pure) |
| `SoulRun` | the run over one island, state by state (pure, behind `SoulBody`) |
| `SoulOrder` | which soul next (pure) |
| `SoulRecipes` | the known ways to 65 hard souls, from `assets/xclipsen/data/fairy-soul-recipes.json` |
| `RecipeWalk` | the next goal on such a way (pure) |
| `SoulWarp` | the etherwarp such a way names, onto one block from right where the feet are |
| `DigSteps`, `DigHands` | breaks the blocks such a way names, or blows a wall open: which one, for how long, when it is enough (pure, behind `DigBody`), and that in the game |
| `EntityClick` | turns to an entity and right-clicks it: a soul's stand or Tia |
| `TiaVisit`, `TiaInGame` | the visit to Tia the Fairy: her place, next to her, a click (pure, behind `TiaBody`), and that in the game |
| `TiaExchange` | the exchange in her menu, a `MenuWalk` per opening |
| `UnplacedSouls` | hints for the 18 souls without a fixed place (pure) |
| `SoulCountWalk` | the way through the menus to the counts, a `MenuWalk` |
| `SoulExit` | the `/warp` out of a place no way leads on from |
| `SoulStand` | the armor stand that is the soul |
| `SoulStands` | the cells it can be clicked from, and where to aim (pure) |
| `SoulSpots` | the exact places where no middle of a cell will do: beside it, over an edge, in a jump (pure) |
| `automation/travel/SpotSteps` | the last centimetres to such a place, one sneaked tick of a key at a time (pure, knows nothing of souls) |
| `automation/travel/BodySteps` | short ways through water, down onto a ledge and down a ladder, from one known point to the next (pure, knows nothing of souls) |
| `DeathWatch` | tells a death from a foreign teleport (pure) |
| `RandomBreaks` | 1 to 3 minutes every 20 to 40 (pure) |
| `SoulMarks`, `AutoFairySoulsHudElement`, `AutoFairySoulsCommands` | boxes of the souls left out, HUD, commands |
| `SoulProbe` | what the first tests in the game should write down |

The game counts 295 souls. 18 of them have no fixed place on these islands ("Miscellaneous" 17, The Rift 1) and are not in the list.

## How a soul counts as found

Weakest first; stronger evidence replaces weaker, never the other way round, and no entry is ever deleted.

| Evidence | From |
|---|---|
| `IMPORT` | another mod's list, matched by position |
| `ISLAND_FULL` | the menu counts every soul of the island as found |
| `ALREADY_FOUND` | "You have already found that Fairy Soul!" after a click |
| `CLICK` | "SOUL! You found a Fairy Soul!" after a click |

An answer in the chat belongs to the soul clicked last, at most 3 s before: the one within 3 blocks of the clicked entity, if it is at
least a block nearer than the next (two souls in the Hub are 2.4 blocks apart). When that is not clear, nothing is marked; the island's
count only has to be read again (`strays`).

## What is missing

x of y is the game's count for an island, K how many souls of it are known to be found. A `CLICK` after the count was read adds one to x.

| State | Meaning |
|---|---|
| not read, or to be read again | K are found, the rest is unsure |
| y smaller than the list | the count is from before the list grew: as if not read |
| x = y | all are found, and are marked so |
| x = 0 | all are missing |
| K = x | the rest is missing |
| K < x | the rest is unsure: some of them are found. The last find that makes K = x settles it |
| K > x | some of the K are not found: the weakest evidence becomes unsure, a whole kind at once. They come last |

For 10 s after a find a count without it is ignored, because menu and tab list are behind the chat: a lower one after a `CLICK`, one that
is not higher after an answer without a clear click. A menu says what was so when it opened. If the game counts another number of souls
than the list has, the status says so: the count or the list is out of date.

The tab list does not say which count it shows. Its number is only taken when its total is the island's own.

## A run

Start and stop: Macro Launcher, a key of its own, `/xclipsen fairysouls start|stop`. On one island (All Islands off, the default) it
starts on the 16 islands of `FairySouls.islands`, not when all souls there are known to be found; over all islands it starts anywhere on
SkyBlock but where a `/warp` would end something for good (a shaft, a dungeon, Kuudra, the Rift). Only with the profile's id: if that is
unknown it sends `/profileid` once and waits 8 s for the answer. The chat then reminds of the one cost: dying takes coins from the
purse, the bank is safe.

### The islands (`IslandRun`)

| State | What happens | Goes on to |
|---|---|---|
| `COUNT` | only if the count of an island in question is unknown or older than 10 minutes: one look into the "Fairy Souls Guide", which has all islands on one page. `/quests` > "Quest Log" > "Fairy Souls Guide"; if `/quests` opens nothing, once over `/sbmenu`. If it cannot be read, or an island is not in it, the chat says so, and the run goes on with what is known | `CHOOSE` |
| `CHOOSE` | plans the islands anew and takes the first one | `TRAVEL`, `COLLECT`, or the end |
| `TRAVEL` | a `PortalTrip` to the part of the island with the most souls: by `/warp`, or [through portals](travel-warps.md#through-the-portals) where no unlocked one leads | `COLLECT`, `TIA`; `ASIDE` when a fight held it back for a minute; `CHOOSE` when the warp turns out to be locked or the trip fails |
| `ASIDE` | to a place 30 blocks away, 30 s at most, then the trip again, twice at most | `TRAVEL` |
| `COLLECT` | a `SoulRun`; at its end one line in chat | `CHOOSE`; `TRAVEL` when a death or a restart led to another island |
| `TIA` | a `TiaVisit` | the end |

**The order** (`IslandOrder`): the island the player is on, then the one with the most missing souls for its time (the trip, the round,
the souls), and at the end those where nobody can say which souls are missing. Full islands and the ones switched off are no
candidates. Named and left out: Safari (a ticket and an NPC), Jerry's Workshop outside of December and Late Winter, an island whose
count nobody knows, one where only a soul is left that an NPC sells (Crimson Isle), and those `PortalTrip.blocker` refuses, as neither an unlocked `/warp` nor a portal leads there. A warp that is
locked after all is remembered (`WarpMemory`), a portal that does nothing as well, and the island planned again, with another way or
without it; on the way back from a death or a restart that happens once, then the island ends with what was found. Two islands in a row
that Hypixel turns the command down for end the run. A fourth `/warp` to the same place within 10 minutes waits for its time, with a line
in chat and "Next warp in 4 min" in the HUD; the island or Tia is not left out for it. What the player does or is in that holds a `/warp` back
(an open screen, also the chat, a fight) is in the HUD as "No warp: an open screen".

**Closed parts** (`Warps.pocket`: The Park, the Glacite Tunnels, The Barn, ...): the round of `SoulOrder` does one part after the other.
To a soul in another part than the feet a `PortalTrip` leads; without one it is left out at once, as is every other soul there.

**A restart** that was announced (`WarpWatch.restart`), a `/warp` that comes late, or a death on another island only take the player
away: once they stand on an island again (2 s after a death, 3 s after a world change, 30 s at most, then the alarm) the run warps back
and goes on with the same soul. A lobby or limbo is the alarm, by the trip after 20 s. Nothing else explains a new world.

**Tia the Fairy** (Hub, 119.5 65 147.5, since January 2026): only when at least 5 souls surely wait for her. The guide's sum over all
entries says how many were ever found; she takes 5 at a time, so what is over 5 before the run and the ones found in it are there
(`TiaExchange.unspent`). On one island the bot goes to her only in the Hub, else it says how many wait. She is known by the name above
her (`NamedNpc`). Her menu: title "Fairy", item "Exchange Fairy Souls", line "Fairy Souls: x/5", x being the souls that wait. One click
is one exchange, and there is no next one before x has become smaller. If the menu closes, she is clicked again. Any other menu,
item or line ends the visit with a message and the whole menu in the log (`Tia's menu is not the known one`), without a click.

**The end**: one line for all islands, with those not done and why, and the 18 souls without a fixed place with a hint for each
(`UnplacedSouls`), unless the guide says that they are found.

### The souls of an island (`SoulRun`)

| State | What happens | Goes on to |
|---|---|---|
| `COUNT` | only after an answer that belongs to no soul for sure: the guide again | `PICK` |
| `PICK` | plans the round anew and takes its first soul | `GO`, `STAND`, or `DONE` with nothing left |
| `GO` | the shared `Traveler` with `/warp`s, and etherwarps where [no way on foot leads](travel.md#where-no-way-on-foot-leads) (`SOUL_TRIPS`), to within 2.5 blocks of the listed place (`near`), or by a recipe (below) leg by leg | `STAND` once the armor stand is loaded and can be clicked from somewhere |
| `MOVE` | where a recipe says so the body goes on by itself, through water, down onto a ledge or down a ladder. What goes wrong there is tried once more from the start of the recipe | `GO`, `WARP` or `DIG`, or `CLICK` where the recipe ends with it |
| `WARP` | where a recipe names a block it etherwarps onto it from where it is. What goes wrong is tried once more from the start of the recipe | `GO`, `MOVE` or `DIG`, or `CLICK` where the recipe ends with it |
| `DIG` | where a recipe names blocks it breaks them from where it stands or floats, or blows a wall open. What does not break ends the soul; anything else is tried once more from the start of the recipe | `GO` or `MOVE` |
| `STAND` | the `Traveler` to the quickest of the cells that see the stand within reach | `CLICK`, or `STEP` for an exact spot |
| `STEP` | small sneaked steps to the spot in that cell, 4 s at most; else another place, 3 at most | `CLICK` |
| `CLICK` | turns to it and right-clicks with the stand under the crosshair, never beside it. Another place after 3 s without a click that goes out, or at once if a block is in front of every look at it; 3 places of a kind at most | `ANSWER` |
| `ANSWER` | 1 s, then once more from here, then from another place, 8 clicks at most; 3 where a recipe holds the body, and no other place | `PICK` |
| `FREE` | stuck: a `/warp` of the island to an open place | `PICK` |
| `RESPAWN` | after a death or a restart, until the player stands on the island again | `GO` with the same soul |

**The order** (`SoulOrder`): known found ones never, and none that answered in this run, whatever a wrong count makes of it. Missing and
unsure ones by the shortest round: always the nearest next (`WarpChoice.guess`, without `/warp`s; what no way on foot leads to comes
last), then 2-opt and moving short stretches. Only when at most half of the unsure ones can be missing do those of the newest SkyBlock version (`since`) come first, and among older ones the round. It is planned again after every soul.

**No way next to it**, not by etherwarps either, does not mean out of reach: a soul may hang behind a fence or over a gap. So with its armor stand not seen yet the
bot goes on to any place within 5.5 blocks of it (feet to soul) that a way does lead to, once per soul, and again after a `/warp` out. From
there the search for a place to click it from goes on as always. When that finds none, the soul has seen one side of it only: it counts as no way there.

**No way there**, not even that, is held against the place first. The soul waits and comes up once more, after all that were not tried yet, from more
than 24 blocks away or once nothing else is left; the second time it is left out. Two different souls in a row from the same place, with none reached in between, mean that
the bot is stuck: `SoulExit` takes the usable `/warp` of the island (`WarpMemory`) with the shortest guessed way on to a soul, one it did
not take before if there is one, never one that lands right there or in the same closed part. Neither soul counts as failed then; if both
fail in a row again after that, it is theirs and not the place's fault. A soul that nothing leads to from anywhere (`Traveler.isShutOff`)
never counts for that. The shared `WarpLimits` are waited for, up to 5 minutes; a fight or
a mob within 8 blocks may hold the command back for 60 s. From the command to the arrival the failsafes leave out what they leave out
during a trip's own `/warp`. The next time it is stuck after three tries, all souls still open there are left out: on one island the run
ends and says so, over all islands it goes on with the next one. Without a usable `/warp` the souls are left out as "stuck here, no /warp
leads out".

**By a recipe** it goes to a soul the `Traveler` finds no way to or gets stuck on the way to, before that counts against the soul, once a run; where the stored map has no way at all
(`only`) it does not try without. A soul the usual way leads to never needs its recipe. A recipe is a row of steps, and the mod knows six words:

| Word | Meaning |
|---|---|
| `along` | follow SkyHanni's way, a list of places from where the island is entered to the soul |
| `go` | to this feet cell, or within 2.5 blocks of it; to the very cell where a `move`, an `etherwarp`, a `dig` or a `boom` comes next |
| `move` | the body by itself straight to these feet, given as a point |
| `etherwarp` | from right there onto this block |
| `dig` | break these blocks, in this order, from where the body is |
| `boom` | click this block with Superboom TNT in hand |

The way is only a guide: each leg is a goal for the `Traveler`, always the farthest place up to 40 blocks ahead whose chunk is loaded. If no
way leads there it tries half as far, down to the very next place; without a way to that one the soul waits as with no way there. It joins
the way at the place nearest to the feet, a block of height counting as three, and does so again after a death, a `FREE` or a `/warp`. 8
blocks before the end of a leg the next one is named on the run. As soon as the armor stand is loaded, a way to it is looked for as ever:
once on the way, where the soul may still hang behind a wall and the recipe goes on, and at the end. Deaths and the ten minutes count as for
any soul. A place in another closed part of the island is reached by the same trip as a soul there. Where no warp and no portal leads there
(out of the top of the Deep Caverns) the `Traveler` looks for the way on foot all the same: somebody walked it.

**By itself** (`BodySteps`) the body goes where the `Traveler` knows no way: along `move`s, short straight ways nobody searches. That takes
22 souls behind or under water, below a ledge or down a ladder that begins below the rim of its shaft, 2 of them behind blocks as well. The `Traveler` lets go of everything meanwhile.

- *On the ground* it sneaks to the point with `SpotSteps`. It leaves an edge only from where the whole fall, tried out before with
  `WalkMotion` and the same keys, comes to rest on the point's block, or falls into the water there. A fall deeper than the body takes
  (`WalkPhysics.maxDrop`) is none. In the air it steers against its own speed: at Speed 400 one full step flies past a ledge one block wide.
- *Where it begins*: the `Traveler` says it arrived also up to a block beside the cell or a block above it, on the rim of a pond or a shaft. Where the first
  point does not lead on from there, one in the cell itself comes before it. `MoveGroundTest` begins on such rims too.
- *Down a ladder*: a point on one is gone down to. The fall onto the ladder is tried out like any other. On it the body slides by its own
  weight, and no key pushes against the plate, which would climb. Over a floor it slides on down to that; over none, or over a fire, the sneak key holds it at the
  point for as long as it is asked, and an `etherwarp` leads on from there.
- *In water* it goes across at the height of the point before, then up or down, both by looking ahead where the body coasts to. The sprint
  swim is only for more than 20 blocks (one soul), and not begun with Depth Strider, which is too fast for a tunnel. `WalkMotion` knows no water: nothing is tried out there, every tick is steered by where the body is.
- *Breath*: a dive begins with full air. With 2 bubbles left it gives up and comes up.
- It gives up as well when it takes too long, comes more than 2 blocks off the way, falls past the point or into something harmful. All keys
  go up, the `Traveler` takes the body (up in water, out of lava), and the recipe begins anew; after the second time the soul is left out.
- Where the recipe ends with a `move` the soul is clicked from there, with the body held at the point. The rules of the click are the same. All seven such points in water have a
  free look at the head, at any height the body floats at there; `BENDS` in the generator moves a point that has none. At one of them only a crouching body has it, under a
  slab: in water no deeper than a block the bot holds sneak there if that alone frees the look (`SoulStands.isClearCrouched`).
- *Out again*: hardly any place a `move` leads to has a way on. So the first soul no way leads to from there is not held against that soul: the bot gets out by
  `/warp` at once, and not as one of the three tries (a soul nothing leads to from anywhere is left out of that as well). If the recipe itself leads no further after a `move`, the soul's second try begins outside as well.
- The failsafe looks for jumps of more than 6 blocks in a tick. A fall has less than 4, so none of this trips it, and a foreign teleport
  still does.

**By an etherwarp it is told** (`SoulWarp`), because the `Traveler` never lands beside a fire and never clicks off a ladder: 2 souls. It is made from the very place the
step before leads to; none so far needs a search for a cell that sees the block. Before the click it checks that an Aspect of the Void with Etherwarp is in the hotbar and that there is room on the block, and it
waits up to 30 s for the mana. Aim, click, landing and their time limits are `EtherwarpStep`'s, as everywhere: nothing is sent but sneak and the item's own right click. The jump counts as the bot's own for the failsafe; one that ends
somewhere else does not, and stops the run. A failed one says why, and the recipe begins anew, twice at most.

**Behind blocks** (`DigSteps`, `DigHands`) hang 7 souls. Only what the recipe names is touched, first to last; a block that is gone already counts as done.

- *The key* is the player's own attack key, held through `AutomationInput`, and vanilla does the digging. It is down only while the named block is under the fresh crosshair:
  over any other block, over an entity or a player it is up. The camera turns to an open side of the block as in the Auto Miner. TNT is one click of the use key, with the same rule.
- *The tool*: the pickaxe or drill, shovel or axe in the hotbar that suits the block, by Breaking Power first; else the hand the click takes (below). Never the Aspect
  of the Void, which is a shovel, and nothing else with an ability unless it is made for mining. The click then takes its own slot as ever.
- *Limits*: 20 s of the key for one block, 5 s to get one under the crosshair, 3 s for a wall after the TNT, one charge a round. A block may come back twice, as
  something may fall on it. After the last one it waits half a second for the server.
- *The end for the soul*, never tried again: "the gravel in front of it does not break" (with "no shovel in the hotbar" if that is so), "... comes back at once", "... did
  not open for Superboom TNT", or "the game says: ..." after a line of the server that this is not to be broken here or not with this tool, which stops the key at once.
  Without Superboom TNT in the hotbar it does not set out ("no Superboom TNT in the hotbar"). Everything else, a push off the place above all, begins the recipe anew. It digs to one
  soul twice at most in a run, whatever comes in between.
- *Order*: from the top down, so nothing falls, and never the block under the feet. `DigGroundTest` walks every recipe on the stored ground: each block in sight from anywhere in
  the cell, nothing on it that falls, a way on, and at the end a free look at the head.
- Behind the body it may close again (Glacite after 3 minutes, a wall after 30 s): such a place counts as one with no way on, like the end of a `move`.

| Soul | Blocks | Then |
|---|---|---|
| `spider_den_-180_68_-306` | 6 gravel, a heap in front of a hole one block high | an exact spot, 2.75 blocks from it: the only one |
| `spider_den_-194_67_-323` | 11 gravel, stairs down into a barrel; straight down would be a shaft without a way out | from the middle of the cell beside it |
| `the_park_-458_118_-85` | 1 leaves | crouched under stairs, by a `move` that ends at them: standing, a block hides the head by a hair. Crouched the line to it is free, but past a stair by less than the 0.06 blocks of a free look |
| `hub_-207_100_66` | 1 leaves; the place in front of them is reached by etherwarp only | from the middle of the cell it stands in |
| `dwarven_mines_111_160_412` | 7 packed ice (Glacite, Breaking Power 9) | on foot behind the ice |
| `dwarven_mines_-19_121_397` | 1 packed ice, then 4 cracked stone bricks 8 blocks under it, on one breath | on foot behind the wall. What breaks the bricks nobody knows |
| `the_park_-475_100_-65` | a wall for Superboom TNT, a guess: the map is solid there | whatever the search finds |

**Left out** for this run, with the reason: an NPC wants coins for it (`needs`), no way there, stuck, no place to click from, nothing hangs there, clicks without an answer,
never under the crosshair, something in front of it, 3 deaths, more than 10 minutes, an answer that cannot be told to belong to it (then the menu is read
again 11 s later). Nothing of that marks a soul as found. A failsafe failure of the traveler stops the run instead.

**The end** is one line in chat: found now, already found, left out with place and reason (5 by name). The souls left out stay as boxes
with labels, on every island, until they are found, the next run or the disconnect (setting Show Left Out Souls).

**From where** (`SoulStands`): the cells next to it that `ReachStands` names, each checked again as the game picks what is under the
crosshair: a line by the outlines of the blocks, so a corner that only just reaches in counts. A cell with a free look from its middle and
from a quarter of a block off it goes before one that needs its middle. Of all looks that meet the stand it takes the one farthest from any
that meet something else.

**A free look at the head** (`SoulStands.isClear`) comes before all that: Hypixel does not answer every click the game itself lets
through. In la's game (2026-12-29) it gave none, without a word, to those on two souls of which only 3 to 6 % could be seen past a block,
and answered at once from where the line from the eyes to the middle of the head was free. So the three kinds of places (the middle of a
cell, an exact spot, a jump) are first looked for with that line free, with 0.06 blocks of room around it, and then the same three
without. That is a guess at a rule nobody has written down: the log has one line per click with all there is to check it.

**An exact spot** (`SoulSpots`) is only looked for when the bot is as near as the way gets and no middle of a cell with a free look at the head will do (once per
arrival, with the armor stand loaded), or when no way leads to one, or when the soul was not to be clicked from there. The reach and the free look are the same. It tries places up to 0.72 blocks off the middle, which is over the rim of a
block, upright and crouched, and takes the one nearest the middle, upright only where no edge is near, and rather one with a bit of room
around it. The `Traveler` goes to the cell; from there `SpotSteps` presses one key for one tick, always sneaking, so no edge lets go. It
works every step out before with the body's own motion (`WalkMotion`) and stops at the first place the soul is seen from as well. At Speed
400 one such tick is a quarter of a block. Where no key leads closer, the camera turns so far that one leads right there, or first to where
the next one does. A body that falls off its spot or into lava leaves it at once: the way to the next place gets it out.

**In a jump** is the last kind: for a soul whose stand comes within reach only from higher up. On such a spot, away from edges, the camera
turns to where the soul will be, the bot jumps and clicks at the first tick with it under the crosshair (it has to be there for 3).

**The click** uses an empty hotbar slot if there is one, else an item without a right-click ability, the held one first; never an
Aspect of the Void, whose right click teleports. The eyes are at most 3 blocks from the stand's box, and the feet not inside it.

**A death** is expected: no fighting, no healing. A jump the traveler did not make holds the bot for up to 1 s; the chat line
"☠ You ..." in that time (also one another mod hides) makes it a death, otherwise it is a foreign teleport and a failsafe stop. While the
body still falls, or is in lava or on fire, the second does not begin, for 15 s at most. After a death it waits up to 30 s to stand on the
island again. A death while the menu is read drops the menu, and it is read again then. Back on another
island it warps back (above).

**Safety**: `docs/bot-safety.md`. Other players do not stop it.

**For the first tests**, only in a private build or with the dev switch, the log gets one line per soul taken (entity type, texture, offset
from the listed place, distance, clicks, answer time) and one per listed place seen from within 16 blocks (entity, particles, whether it is
known as found), a bounded number of them.

## The other mods' files

Read once per profile, on the tracker's own thread, never written, at most 32 MB:

- SkyHanni: `config/skyhanni/config.json`, by account and the profile's name
- Skyblocker: `config/skyblocker/found_fairy_souls.json`, by profile id

Their places are up to 4.3 blocks off, so places and souls are paired one to one, nearest first, up to 5 blocks. What stays over was
removed or moved since. A missing or strange file is ignored and looked for again after the next start of the game.

## Saving

Finds are saved in the background, a few ticks after they were made (`FairySoulSaver`), and at once before `/xclipsen reload` and when the
game closes. What could not be written is tried again at the next world change. A ClickGUI that was open meanwhile does not take finds
back (`adoptRuntimeProgress`). The account's file has a daily backup (`backups/daily/player-<uuid>-<date>.json`, the newest 7); if the file
cannot be read at the start, the found souls come back from the newest backup that can, and the counts have to be read again. A save that
finds broken JSON there keeps a copy (`backups/unreadable-<time>`) and starts the file anew; after a disk error it leaves the file alone.

## The list

`scripts/fairy-souls.py` builds it from the NotEnoughUpdates repo (where a soul hangs, `at`) and the SkyHanni repo (where to stand near
it, `near`). After an update of SkyBlock:

```
python3 -I scripts/fairy-souls.py <NEU repo> <SkyHanni repo> --since <SkyBlock version>
python3 -I scripts/fairy-souls.py <NEU repo> <SkyHanni repo> --check
```

The script knows the menu's number per island and stops when one differs: adjust `ISLANDS` to the menu first. An `id` is frozen, because
the found lists of the players name it: a soul that moved up to 6 blocks keeps it, for a longer way add it to `MOVES`, and the id of a
removed soul goes to `retired`. The spirit cave's soul in The Park is corrected by hand (`CORRECTED`), NEU still has its old place. Put
the revisions into `assets/xclipsen/licenses`.

`scripts/fairy-soul-recipes.py` builds the recipes from the ones worked out offline (`recipes.json`, kept on netcup) and SkyHanni's graphs. A soul whose recipe has a word
the mod does not know stays out and is gone to as any other. After an update of SkyHanni's graphs, or with a new word:

```
python3 -I scripts/fairy-soul-recipes.py data/research/auto-fairy-souls/recipes/recipes.json <SkyHanni repo>
```

Of the 60 offline recipes 29 are in the file, 7 of them behind blocks (`DIGS` in the script), and the 23 souls without stored terrain with SkyHanni's way alone. 13 more, and a better end for `deep_caverns_-53_50_-456`, have steps of their
own (`WAYS` in the script), tried out on the stored map with the bot's own classes. Three needed nothing: `galatea_-620_66_32`, `dungeon_hub_-4_21_-17` and `torrhus_canyon_-554_94_256`, which the direct etherwarp gets to by
itself from every landing that leads there, 18 trips of 18, with a free look at the head (`NEED_NOTHING`).

Those 13, and how sure they are offline (whole trips to the click, most from a `/warp` landing, at Speed 400 with Jump Boost IV):

| Soul | Way | Offline |
|---|---|---|
| `the_park_-339_99_67`, `the_park_-434_121_56`, `the_park_-465_108_-105`, `deep_caverns_-48_202_-463` | `go` only. No launch pad needed; the bot refused them because no `/warp` leads to their part, so the recipe first goes to the landing the `Traveler` finds the way from | 7 of 7, 7 of 7, 5 of 5, 4 of 4 |
| `dwarven_mines_-139_220_-89` | `go` to the edge above it, from there an exact spot. No free look at the head | 2 of 2 |
| `hub_-261_56_115` | `go` above it, no flight needed | 3 of 3, but 2 of them only in the second round |
| `dungeon_hub_-139_46_-1` | SkyHanni's way into the cave, then the direct etherwarp | 5 of 5 from the floor of the cave; the way into it is not stored |
| `deep_caverns_-20_118_-438` | `etherwarp` onto a pillar beside a fire | 1 of 1 |
| `crimson_isle_-480_104_-593` | down a ladder over a fire, `etherwarp` past it from the last rung, out by an open door | 4 of 4 |
| `the_farming_islands_387_78_-365`, `gold_mines_41_62_-330` | down a ladder below its rim; the second one's soul from the water | 3 of 3, 1 of 1 |
| `the_park_-370_89_-44` | down with the end of the river, from the rim: that is just outside the part of `/warp howl`, from where no way leads there | 3 of 3 |
| `spider_den_-301_92_-171` | from the pond beside it, in from its rim | 3 of 3 |

Four of them were also taken in the simulation with the real client, in one run each and without a death: `crimson_isle_-480_104_-593` (before its second `move` got a
point in the cell, where the body stood already), `spider_den_-301_92_-171`, `the_park_-370_89_-44` and `the_farming_islands_387_78_-365`. The others were not tried there.

Still to come, by what it needs. "Reach" is the usual 3 blocks from the eyes to the stand:

| Soul | Needs | Known so far |
|---|---|---|
| `deep_caverns_-53_50_-456` | a look in the game | It is in the file, and the end of it works: from `(-59, 52, -449)` into the stream and crouched, 2 of 2. The way down does not on the stored map, which has none: after `(-65, 100, -472)` on SkyHanni's way the `Traveler` ends up at `(-97, 63, -494)`, both times |
| `crimson_isle_-383_71_-883` | an answer from the game | The `Traveler` gets to `(-386, 69, -883)` in front of the bars, 3 of 3. From the stair `(-384.9, 70, -882.5)` the click would go through the hole in the bars, but on the stored map a player head fills the soul's cell: no free look from anywhere. First see whether that block is really there and whether Hypixel answers all the same; then it is a `go` and a `move` |
| `crimson_isle_-412_58_-935` | lava with a time limit | No place on dry ground is in reach (3.3 from the shore). Jump 2 blocks from `(-412, 60, -931)` to `(-411.5, 59.3, -933)`, click, etherwarp back onto `(-412, 59, -931)`; the lava is one deep |
| `crimson_isle_-606_154_-800` | lava with a time limit | The nearest dry floor is 6 blocks off. Sprint jump of 5 blocks from the rim `(-606, 157, -793)` to `(-605.5, 155.3, -798)`, click, etherwarp back onto `(-606, 156, -793)` |
| `dwarven_mines_155_189_123` | lava with a time limit | 3.8 from the rim. Etherwarp onto `(155, 191, 126)`, off the edge to `(155.5, 190.3, 124.3)`, click, etherwarp back onto `(155, 191, 125)` |
| `galatea_-696_76_-44` | etherwarp in flight | Over the edge at `(-685, 114, -80)`, and while falling (feet between y 102 and 88, about 12 ticks) onto `(-683, 82, -73)`, from there onto `(-700, 77, -43)`. The click then has a place to stand, 9 cm to spare |
| `hub_-195_55_153` | click in flight | No place to stand in reach. Off the leaves at `(-195, 57, 153)` to the south; feet between y 56 and 53.5 for the click, 5 ticks, then etherwarp back onto `(-195, 56, 153)`. Below is the void |
| `the_end_-492_21_-175` | click in flight | No place to stand in reach. Off `(-491, 23, -174)` to the east; feet between y 21 and 18.8, 4 ticks, then etherwarp back onto `(-491, 22, -174)`. Below is the void. But la took it by hand (2026-12-29) and still clicked it 7 s later, so there may be a place after all |

Next to `deep_caverns_-32_17_-464`, which is in the file, the stored map ends.

The other 11 (`edge` and `etherwarp` with nothing but a `go`, or a hop) should need no recipe: the exact stands and the direct etherwarp are meant for them. For a new word: a step in
`SoulRecipes`, what the body does with it in `RecipeWalk` and `SoulRun`, the word in `WORDS` and the kind in `KINDS` of the script, and a
proof on the stored map as in `BodyStepsTest`. Between two `move`s the body goes straight; what
`recipes.json` leaves out goes into `BENDS`, all steps of one's own into `WAYS`, those to a soul behind blocks into `DIGS`, and a better cell for the `Traveler` to end in into `CELLS`: on dry land with room behind it, not at the top of a
waterfall with the void below. The last `move` has to end where the `Traveler` can stand or float (two blocks of air over the water), or there is no way on.

`needs` is filled in by hand, from the wiki. It says what the way to a soul may ask for:

| Word | Meaning |
|---|---|
| `aotv` | no known way on foot: a warp, a grappling hook or a pearl |
| `boom` | a wall for a Superboom TNT |
| `coins` | an NPC wants coins |
| `dig` | blocks to break, by hand or with a tool |
| `drop` | a jump down |
| `fire`, `lava`, `water` | on the way or around the soul |
| `gate` | behind a gate or bars |
| `gems` | three gemstones for the pillars |
| `hotm` | a Heart of the Mountain tier |
| `parkour` | jumps |
| `quest` | a quest opens the way |
| `season` | only while Jerry's Workshop is open |
| `ticket` | a Safari ticket |

## Status

`/xclipsen dev fairysouls status`: the profile, how many souls are known, which files were taken over, the tab list's count, the last
answer, and per island the menu's count with its age and what is known, missing and unsure. Then the run: island, state, soul, found,
left out, menu walk, Tia, death, break, start blocker, last stop, the trip between islands, the traveler and the failsafe.

## Simulation

`XCLIPSEN_SIM_SCENARIO=fairysouls scripts/sim-autotest.sh` hangs the souls of an island, or of several with `/warp` and portals between
them and Tia in the Hub, into the test world, with menus, tab list and answers (`docs/testing.md`, "Fairy Soul simulation"); `XCLIPSEN_SIM_BOT=check` tests the reading alone.

A run whose last soul is taken from the water can end with `RESULT FAILED: still pressed after the end: key.jump` although all went well: `StayAfloat` holds that key on
purpose, also while the body bobs just over the surface, and `SoulRun` allows it only in the water.

## What the game showed

From la's log of 2026-12-29 (15 souls, 13 in the Spider's Den and 2 in The End):

- Every soul is an invisible armor stand, no marker, 0.50 wide and 1.98 high, all with the same head. Its feet are 1.45 blocks below the floor of the listed block, in the
  middle of it, so the middle of the head is 0.25 above that floor. The simulation and the offline tests hang it there too, since then.
- A click is answered 3 to 5 ticks later: "SOUL! You found a Fairy Soul!", or "You have already found that Fairy Soul!".

## What only the game can show

- the answers in the chat with SkyHanni or Skyblocker hiding or changing lines
- the tab list's line, and whether it counts the island or all souls
- how long the menu is behind a find
- "Profile ID: ..." after a profile switch and on every island
- where a death leads on each island, and how the death line reads
- Tia's menu: whether the title is "Fairy", what the count's line says with 5 souls and more, whether an exchange closes the menu, and
  what the item looks like meanwhile. If she is an entity `NamedNpc` does not find, the visit ends with "she is not at ..."
- where a restart puts the player, and how long that takes
- every portal between islands: that a straight walk onto its slime takes the player along, and that they come out beside the one that
  leads back
- the scrolls: whether `/warp barn`, `desert`, `golem`, `spider`, `restless`, `bayou` and `lotus` answer as the others do
- whether `/quests` opens the menu directly, and what its items are called
- whether a click with the held item in hand does anything else
- whether SkyHanni's ways hold: 23 of the 52 souls with a recipe hang where the stored maps have nothing, so nobody has seen the `Traveler` go there. The log has a line
  `on the known way to ...` for every leg, and `by itself from ...` for the ways through water and down
- whether the server corrects the body on those: offline everything was tried with a simulated one only
- whether Hypixel lets the named blocks be broken, with which tool, and what it says if not; whether the cracked bricks under the Great Glacite Lake (`dwarven_mines_-19_121_397`)
  take a pickaxe or want Superboom TNT (then their `dig` becomes a `boom`), and whether the wall of `the_park_-475_100_-65` is where the recipe looks. The log has `digs ...` with the
  blocks and `digging: ...` with how it ended
- which souls end as "no place to click it from", and whether a click from a spot counts (`SoulSpotsTest` has the ground around 15 souls)
- whether a click without a free look at the head is ever answered ("head in sight false" in the log): `the_farming_islands_150_60_-448` has no
  other place (leaves and stairs in front of it)
