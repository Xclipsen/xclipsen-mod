# Auto Fairy Souls

A macro of the Macro Launcher (SkyBlock, off by default) that goes to the Fairy Souls the played SkyBlock profile still misses on the
island the player is on, and right-clicks them. Under it lies a memory: the list of the souls, and what each profile has found of it.
Recording runs always, also with every module off, and only looks on: no command, no menu click, no packet of its own. Package
`fairysouls/`, plus `SkyBlockProfile`.

**The bot is unfinished: see "State and how to go on" at the end.**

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
| `SoulCountWalk` | the way through the menus to the counts, a `MenuWalk` |
| `SoulStand` | the armor stand that is the soul |
| `SoulStands` | from where it can be clicked, and where to aim (pure) |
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

Start and stop: Macro Launcher, a key of its own, `/xclipsen fairysouls start|stop`. It starts on the 17 islands of `FairySouls.islands`,
not when all souls there are known to be found, and only with the profile's id: if that is unknown it sends `/profileid` once and waits
8 s for the answer. The chat then reminds of the one cost: dying takes coins from the purse, the bank is safe.

| State | What happens | Goes on to |
|---|---|---|
| `COUNT` | only if the island's count is unknown or older than 10 minutes: `/quests` > "Quest Log" > "Fairy Souls Guide". If `/quests` opens nothing, once over `/sbmenu`. If it cannot be read the chat says so, and the run goes on with what is known | `PICK` |
| `PICK` | plans the round anew and takes its first soul | `GO`, `STAND`, or `DONE` with nothing left |
| `GO` | the shared `Traveler` with `/warp`s to within 2.5 blocks of the listed place (`near`) | `STAND` once the armor stand is loaded and can be clicked from somewhere |
| `STAND` | the `Traveler` to the quickest of the places that see the stand within reach | `CLICK` |
| `CLICK` | turns to it and right-clicks with the stand under the crosshair, never beside it. After 3 s without it there: another place, 3 at most | `ANSWER` |
| `ANSWER` | 1 s, then again, 3 clicks at most | `PICK` |
| `RESPAWN` | after a death, until the player stands on the island again | `GO` with the same soul |

**The order** (`SoulOrder`): known found ones never. Missing and unsure ones by the shortest round: always the nearest next (`WarpChoice.guess`,
without `/warp`s; what no way on foot leads to comes last), then 2-opt and moving short stretches. Only when at most half of the unsure ones can be missing do
those of the newest SkyBlock version (`since`) come first, and among older ones the round. It is planned again after every soul.

**Left out** for this run, with the reason: no way there, stuck, no place to click from, nothing hangs there, 3 clicks without an answer,
never under the crosshair, 3 deaths, more than 10 minutes, an answer that cannot be told to belong to it (then the menu is read
again 11 s later). Nothing of that marks a soul as found. A failsafe failure of the traveler stops the run instead.

**The end** is one line in chat: found now, already found, left out with place and reason (5 by name). The souls left out stay as boxes
with labels until they are found or the island is left (setting Show Left Out Souls).

**The click** uses an empty hotbar slot if there is one, else an item without a right-click ability, the held one first; never an
Aspect of the Void, whose right click teleports. The eyes are at most 3 blocks from the stand's box, and the feet not inside it.

**A death** is expected: no fighting, no healing. A jump the traveler did not make holds the bot for up to 1 s; the chat line
"☠ You ..." in that time makes it a death, otherwise it is a foreign teleport and a failsafe stop. After a death it waits up to 30 s to stand
on the island again. Back on another island it stops with a plain message, without the alarm.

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

## State and how to go on

As of 2026-12-29, branch `feat/fairy-souls-bot` with `main` up to #192 (3c17c3b3) merged in, no PR yet. **Everything of the bot is written and nothing was ever compiled, tested or
run**: the server was shut down before the first build. Before anything else:

```
schwer --einmal --egal ./gradlew test --tests 'de.xclipsen.ircbridge.fairysouls.*' --tests 'de.xclipsen.ircbridge.MacroStartSetupTest' --tests 'de.xclipsen.ircbridge.settings.*' --tests 'de.xclipsen.ircbridge.ReleaseNotesTest' -PskipUpload
schwer --einmal --egal ./gradlew jar -PskipUpload
```

1. Make it compile, then make the tests pass. The tests are as untested as the code: look at which of the two is wrong. The tick numbers
   in `SoulRunTest` and the distances in `SoulBotPartsTest` were worked out by hand.
2. Souls that can only be clicked from the edge of a cell (offline count: 7 to 12) may still have no stand, because `ReachStands` looks
   from the middle of a cell. They end as "no place to click it from". Either `ReachStands` gets such stands, or they stay left out.
3. Run it against the simulation of `feat/fairy-souls-sim` (menus, stands, answers).
4. Self-review, screenshots of the settings (`scripts/client-screenshots.sh`, target `nebula-fairysouls`), PR, a private build, and the points under "What only the game can show".

Delete this section when that is done.
