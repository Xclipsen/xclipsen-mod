# Auto Fairy Souls

A bot that collects the missing Fairy Souls is planned. What exists so far is its memory: the list of the souls, and what each
SkyBlock profile has found of it. Recording runs always, also with every module off. It only looks on: no command, no menu click,
no packet of its own. Package `fairysouls/`, plus `SkyBlockProfile`.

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
| `FairySoulTracker` | the callbacks and the tick |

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
answer, and per island the menu's count with its age and what is known, missing and unsure.

## Simulation

`XCLIPSEN_SIM_SCENARIO=fairysouls scripts/sim-autotest.sh` hangs the souls of an island into the test world, with menus, tab list and
answers (`docs/testing.md`, "Fairy Soul simulation"); `XCLIPSEN_SIM_BOT=check` tests the reading alone.

## What only the game can show

- which entity a click hits (armor stand or interaction entity) and how far it stands from the listed place: the log has a line
  `Fairy Soul: ...` for every answer
- the exact answers in the chat, also with SkyHanni and Skyblocker hiding or changing lines
- the tab list's line, and whether it counts the island or all souls
- how long the menu is behind a find
- "Profile ID: ..." after a profile switch and on every island
