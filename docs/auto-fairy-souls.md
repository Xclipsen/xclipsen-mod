# Auto Fairy Souls

A macro of the Macro Launcher (SkyBlock, off by default) that goes to the Fairy Souls the played SkyBlock profile still misses on the
island the player is on, and right-clicks them. Under it lies a memory: the list of the souls, and what each profile has found of it.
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
| `AutoFairySoulsBot` | the bot in the game: start, stop, failsafes, menus, deaths, the click. Implements `SoulBody` |
| `SoulRun` | the run, state by state (pure, behind `SoulBody`) |
| `SoulOrder` | which soul next (pure) |
| `SoulRecipes` | the known ways to 45 hard souls, from `assets/xclipsen/data/fairy-soul-recipes.json` |
| `RecipeWalk` | the next goal on such a way (pure) |
| `SoulCountWalk` | the way through the menus to the counts, a `MenuWalk` |
| `SoulExit` | the `/warp` out of a place no way leads on from |
| `SoulStand` | the armor stand that is the soul |
| `SoulStands` | the cells it can be clicked from, and where to aim (pure) |
| `SoulSpots` | the exact places where no middle of a cell will do: beside it, over an edge, in a jump (pure) |
| `automation/travel/SpotSteps` | the last centimetres to such a place, one sneaked tick of a key at a time (pure, knows nothing of souls) |
| `automation/travel/BodySteps` | short ways through water and down onto a ledge, from one known point to the next (pure, knows nothing of souls) |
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

Start and stop: Macro Launcher, a key of its own, `/xclipsen fairysouls start|stop`. It starts on the 16 islands of `FairySouls.islands`,
not when all souls there are known to be found, and only with the profile's id: if that is unknown it sends `/profileid` once and waits
8 s for the answer. The chat then reminds of the one cost: dying takes coins from the purse, the bank is safe.

| State | What happens | Goes on to |
|---|---|---|
| `COUNT` | only if the island's count is unknown or older than 10 minutes: `/quests` > "Quest Log" > "Fairy Souls Guide". If `/quests` opens nothing, once over `/sbmenu`. If it cannot be read the chat says so, and the run goes on with what is known | `PICK` |
| `PICK` | plans the round anew and takes its first soul | `GO`, `STAND`, or `DONE` with nothing left |
| `GO` | the shared `Traveler` with `/warp`s to within 2.5 blocks of the listed place (`near`), or by a recipe (below) leg by leg | `STAND` once the armor stand is loaded and can be clicked from somewhere |
| `MOVE` | where a recipe says so the body goes on by itself, through water or down onto a ledge. What goes wrong there is tried once more from the start of the recipe | `GO`, or `CLICK` where the recipe ends in the water |
| `STAND` | the `Traveler` to the quickest of the cells that see the stand within reach | `CLICK`, or `STEP` for an exact spot |
| `STEP` | small sneaked steps to the spot in that cell, 4 s at most; else another place, 3 at most | `CLICK` |
| `CLICK` | turns to it and right-clicks with the stand under the crosshair, never beside it. Another place after 3 s without a click that goes out, or at once if a block is in front of every look at it; 3 places of a kind at most | `ANSWER` |
| `ANSWER` | 1 s, then again, 3 clicks at most | `PICK` |
| `FREE` | stuck: a `/warp` of the island to an open place | `PICK` |
| `RESPAWN` | after a death, until the player stands on the island again | `GO` with the same soul |

**The order** (`SoulOrder`): known found ones never, and none that answered in this run, whatever a wrong count makes of it. Missing and
unsure ones by the shortest round: always the nearest next (`WarpChoice.guess`, without `/warp`s; what no way on foot leads to comes
last), then 2-opt and moving short stretches. Only when at most half of the unsure ones can be missing do those of the newest SkyBlock version (`since`) come first, and among older ones the round. It is planned again after every soul.

**No way there** is held against the place first. The soul waits and comes up once more, after all that were not tried yet, from more
than 24 blocks away or once nothing else is left; the second time it is left out. Two different souls in a row from the same place, with none reached in between, mean that
the bot is stuck: `SoulExit` takes the usable `/warp` of the island (`WarpMemory`) with the shortest guessed way on to a soul, one it did
not take before if there is one, never one that lands right there or in the same closed part. Neither soul counts as failed then; if both
fail in a row again after that, it is theirs and not the place's fault. The shared `WarpLimits` are waited for, up to 5 minutes; a fight or
a mob within 8 blocks may hold the command back for 60 s. From the command to the arrival the failsafes leave out what they leave out
during a trip's own `/warp`. After three tries the run ends the next time it is stuck, and says so. Without a usable `/warp` the souls are
left out as "stuck here, no /warp leads out".

**By a recipe** it goes to a soul the `Traveler` finds no way to or gets stuck on the way to, before that counts against the soul, once a run; where the stored map has no way at all
(`only`) it does not try without. A soul the usual way leads to never needs its recipe. A recipe is a row of steps, and the mod knows three words:

| Word | Meaning |
|---|---|
| `along` | follow SkyHanni's way, a list of places from where the island is entered to the soul |
| `go` | to this feet cell, or within 2.5 blocks of it; to the very cell where a `move` comes next |
| `move` | the body by itself straight to these feet, given as a point |

The way is only a guide: each leg is a goal for the `Traveler`, always the farthest place up to 40 blocks ahead whose chunk is loaded. If no
way leads there it tries half as far, down to the very next place; without a way to that one the soul waits as with no way there. It joins
the way at the place nearest to the feet, a block of height counting as three, and does so again after a death, a `FREE` or a `/warp`. 8
blocks before the end of a leg the next one is named on the run. As soon as the armor stand is loaded, a way to it is looked for as ever:
once on the way, where the soul may still hang behind a wall and the recipe goes on, and at the end. Deaths and the ten minutes count as for
any soul.

**By itself** (`BodySteps`) the body goes where the `Traveler` knows no way: along `move`s, short straight ways nobody searches. That takes
14 souls behind or under water, or below a ledge. The `Traveler` lets go of everything meanwhile.

- *On the ground* it sneaks to the point with `SpotSteps`. It leaves an edge only from where the whole fall, tried out before with
  `WalkMotion` and the same keys, comes to rest on the point's block, or falls into the water there. A fall deeper than the body takes
  (`WalkPhysics.maxDrop`) is none. In the air it steers against its own speed: at Speed 400 one full step flies past a ledge one block wide.
- *In water* it goes across at the height of the point before, then up or down, both by looking ahead where the body coasts to. The sprint
  swim is only for more than 20 blocks. `WalkMotion` knows no water: nothing is tried out there, every tick is steered by where the body is.
- *Breath*: a dive begins with full air. With 2 bubbles left it gives up and comes up.
- It gives up as well when it takes too long, comes more than 2 blocks off the way, falls past the point or into something harmful. All keys
  go up, the `Traveler` takes the body (up in water, out of lava), and the recipe begins anew; after the second time the soul is left out.
- Where the recipe ends in the water the soul is clicked from there, with the body held at the point. The rules of the click are the same.
- The failsafe looks for jumps of more than 6 blocks in a tick. A fall has less than 4, so none of this trips it, and a foreign teleport
  still does.

**Left out** for this run, with the reason: no way there, stuck, no place to click from, nothing hangs there, 3 clicks without an answer,
never under the crosshair, something in front of it, 3 deaths, more than 10 minutes, an answer that cannot be told to belong to it (then the menu is read
again 11 s later). Nothing of that marks a soul as found. A failsafe failure of the traveler stops the run instead.

**The end** is one line in chat: found now, already found, left out with place and reason (5 by name). The souls left out stay as boxes
with labels until they are found or the island is left (setting Show Left Out Souls).

**From where** (`SoulStands`): the cells next to it that `ReachStands` names, each checked again as the game picks what is under the
crosshair: a line by the outlines of the blocks, so a corner that only just reaches in counts. A cell with a free look from its middle and
from a quarter of a block off it goes before one that needs its middle. Of all looks that meet the stand it takes the one farthest from any
that meet something else.

**An exact spot** (`SoulSpots`) is only looked for when the bot is as near as the way gets and no middle of a cell will do (once per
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
island it stops with a plain message, without the alarm.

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
answer, and per island the menu's count with its age and what is known, missing and unsure. Then the run: state, soul, found, left out,
menu walk, death, break, start blocker, last stop, the traveler and the failsafe.

## What only the game can show

- which entity a click hits (armor stand or interaction entity) and how far it stands from the listed place: the log has a line
  `Fairy Soul: ...` for every answer
- the exact answers in the chat, also with SkyHanni and Skyblocker hiding or changing lines
- the tab list's line, and whether it counts the island or all souls
- how long the menu is behind a find
- "Profile ID: ..." after a profile switch and on every island
- where a death leads on each island, and how the death line reads
- whether `/quests` opens the menu directly, and what its items are called
- whether a soul is a marker armor stand (then nothing is under the crosshair, and `SoulStand` does not take it)
- whether a click with the held item in hand does anything else
- whether SkyHanni's ways hold: 23 of the 45 souls with a recipe hang where the stored maps have nothing, so nobody has seen the `Traveler` go there. The log has a line
  `on the known way to ...` for every leg, and `by itself from ...` for the ways through water and down
- whether the server corrects the body on those: offline everything was tried with a simulated one only
- which souls end as "no place to click it from", and whether a click from a spot counts: the places come from the armor stand's box as it
  hangs there, offline only a guess (`SoulSpotsTest` has the ground around 14 souls and two guesses)
