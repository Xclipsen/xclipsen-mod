# Testing

## Unit tests

`./gradlew test` runs the JUnit tests in `src/test` (pure logic, no Minecraft client). They also cover the pure
simulation logic of the testmod (`src/test/kotlin/de/xclipsen/testmod`: dig rules, regeneration, statistics, the list
and the best time of the travel trips).
`WalkBlocksTest` compares what the walker believes of every block state of the game with a body on the block's real shape
(`BlockBody`). Its list `KNOWN` holds what the walker still gets wrong; it may only get shorter, or a mistake that costs a
fall may become one that costs a detour. As in the game `BlockBody` is hurt by every block a move goes through (up or down first,
then across, one axis after the other), not only where it ends, and by lava only as high as it stands.
`WalkRescueTest` runs the way out of a stall (back, aside, jump, hop, `/warp`, alarm) on that body, also through 400 random
small worlds with fire, lava and holes: no step may end in one.
`BlockClimbTest` holds the speeds and key rules for ladders, vines and scaffolding.
`BlockLiquidTest` does the same for water and lava: speeds, banks, falls and the edge of a lava lake; `LiquidCellsTest` and
`LiquidSteeringTest` check the planned prices, ways out and keys against that body for every speed, step height and Jump Boost.

## Headless client screenshots

`scripts/client-screenshots.sh` starts the real Minecraft client with the mod on a virtual X display
(Xvfb, Mesa software rendering), opens the requested screens and saves one PNG per screen and GUI scale.
It exists so UI work can be checked visually on a machine without a GPU or monitor, such as the VPS.

```bash
scripts/client-screenshots.sh                       # title,config at GUI scale 2, 1280x720
scripts/client-screenshots.sh title                 # one screen
scripts/client-screenshots.sh all                   # every registered screen
scripts/client-screenshots.sh list                  # only log the registered names (see the client log)
XCLIPSEN_GUI_SCALES=1,2,3 scripts/client-screenshots.sh config
XCLIPSEN_SCREENSHOT_DIR=/tmp/shots scripts/client-screenshots.sh config
```

PNGs land in `build/client-screenshots/<name>_gui<scale>.png` (scripted extra states:
`<name>-<label>_gui<scale>.png`). The script prints their paths; the full client log is
`build/client-screenshots-run/client.log`.

### What the script does

1. Re-runs itself under the machine-wide Gradle lock (`flock`, file from `XCLIPSEN_GRADLE_LOCK`,
   default `$TMPDIR/xclipsen-gradle.lock`), because the client needs as much memory as a build.
   Inside a build queue that sets `SCHWER_LAUF` the queue watches memory and cores, and the lock covers only this worktree.
   Do not wrap the script in `flock` yourself on the same file: that deadlocks.
2. Aborts with exit code 3 when less than `XCLIPSEN_MIN_AVAILABLE_MB` (default 3072) MB RAM is available.
3. Kills leftovers of an earlier run of this worktree only (its own Xvfb and the client whose working
   directory is `build/run/clientGameTest`). It never touches other Java processes or containers.
4. Runs `./gradlew runClientGameTest` inside `xvfb-run` (screen = window size, 24 bit) with a timeout
   (`XCLIPSEN_TIMEOUT`, default 600 s) and client heap `-Xmx2G` (`XCLIPSEN_CLIENT_XMX`).

| Variable | Default | Meaning |
|---|---|---|
| `XCLIPSEN_SCREENSHOTS` (or first argument) | `title,config` | comma-separated target names, `all`, or `list` |
| `XCLIPSEN_SCREENSHOT_DIR` | `build/client-screenshots` | output folder |
| `XCLIPSEN_GUI_SCALES` | `2` | e.g. `1,2,3`; `0` = auto. Scales that do not fit the window fall back to the largest fitting one (1280x720 allows at most 3) |
| `XCLIPSEN_WINDOW_SIZE` | `1280x720` | framebuffer size of the shots |
| `XCLIPSEN_SETTLE_TICKS` | `5` | client ticks to wait after opening a screen |
| `XCLIPSEN_GRAPHICS_BACKEND` | `OPENGL` | `OPENGL` (Mesa llvmpipe) or `VULKAN` (Mesa lavapipe) |

The same settings work as system properties when the run is started from an IDE
(`xclipsen.screenshots`, `xclipsen.screenshot.dir`, ...).

### Rendering, time and memory (VPS, December 2026)

- Both Minecraft 26.3 backends work in software: OpenGL 4.5 core on Mesa llvmpipe (default) and Vulkan 1.4
  on Mesa lavapipe (`XCLIPSEN_GRAPHICS_BACKEND=VULKAN`). No `MESA_GL_VERSION_OVERRIDE` is needed. The script
  sets `LIBGL_ALWAYS_SOFTWARE=1`, `LP_NUM_THREADS=4` and `VK_DRIVER_FILES=<lavapipe ICD>`; set them yourself to
  override.
- A run of `title,config` takes about 35 s (first run about 45 s, it also downloads ~480 MB of assets into
  the Gradle cache). Opening the world costs about 7 s; every further shot well under a second.
- The client peaks at about 1.8 GB RSS with OpenGL (1.2 GB with Vulkan), on top of the Gradle daemon.
- Expected noise in the client log: no sound device (`Failed to open OpenAL device`, sound is turned off),
  Realms authorization fails for the offline dev account, and with Vulkan a "swapchain out of date" warning
  when the window is resized to the shot size.

### Limitations

- The title screen splash text is random, so title shots differ slightly between runs.
- The client runs offline as `Player0`; nothing that needs a real Mojang session or a server works.
- The mod starts with its default config (the run directory is wiped), so screens show default settings.

### How it is wired

- Loom's `fabricApi { configureTests { ... } }` in `build.gradle.kts` creates the `gametest` source set
  (`src/gametest/kotlin`, `src/gametest/resources`) and the `runClientGameTest` task. The source set is a
  separate dev-only mod (`xclipsen_mod_gametest`), so `./gradlew jar` and the release jar are unchanged and
  `check`/`test` do not start a client.
- `ScreenshotGameTest` is a Fabric client game test (`fabric-client-gametest-api-v1`, part of Fabric API).
  Screens without a player are shot from the title screen; screens that need one share a single flat
  singleplayer world, which is closed again before the client exits. Any failed target makes the run exit
  non-zero after the other targets were still captured.
- `build/run/clientGameTest` is deleted before every run, so each run starts with default options and config.

### Registering a screen

Targets come from `ScreenshotProvider`s listed under the `xclipsen-screenshots` entrypoint in
`src/gametest/resources/fabric.mod.json`. `CoreScreenshots` (title and the `/xclipsen` ClickGUI) is the example.
A provider for the minigame hub looks like this (the real `MinigameScreenshots.kt` also scripts the hub's tabs,
every match board, the solo games and the Invites screen):

```kotlin
object MinigameScreenshots : ScreenshotProvider {
	override fun registerScreenshots(screens: ScreenshotScreens) {
		screens.register("hub", "Minigame hub") { MinigameHubScreen(null, MinigameFixtures.controller(), null) }
		screens.register(
			name = "hub-tictactoe",
			description = "Hub after picking Tic-Tac-Toe",
			script = {
				click(120.0, 80.0)      // GUI-scaled coordinates, as the screen sees them
				waitTicks(2)
				capture("selected")     // saves hub-tictactoe-selected_gui2.png
			},
		) { MinigameHubScreen(null, MinigameFixtures.controller(), null) }
	}
}
```

and list it next to `CoreScreenshots`:

```json
"xclipsen-screenshots": [
  { "adapter": "kotlin", "value": "de.xclipsen.ircbridge.gametest.CoreScreenshots" },
  { "adapter": "kotlin", "value": "de.xclipsen.ircbridge.gametest.MinigameScreenshots" }
]
```

Rules for targets:

- Names use `a-z`, `0-9` and `-`. Set `needsWorld = true` when the screen needs a player or level.
- The factory runs on the client thread and must not block or send packets; local screens only.
- Every target first saves a base shot with the cursor parked outside the window (no hover states).
  The optional `script` then runs on the game-test thread with `ScreenshotDriver`: `click`, `hover`,
  `clickWidget { predicate }`, `clickButton(label)` (vanilla buttons), `pressKey(InputConstants.KEY_...)`,
  `type(text)`, `waitTicks(n)`, `onClient { client -> ... }` and `capture(label)`. `driver.context` exposes the
  full Fabric `ClientGameTestContext` for anything else.
- Screens that talk to the backend should be fed local or fake state in the factory; a headless run must not
  depend on network access.

## Terrain of all islands

`scripts/bobby-island-report.py --merge` finds every SkyBlock island in the Bobby caches below the given folders and writes one merged region
folder per island, with a table in `README.md` (chunks, known floors, dates, sources). It only reads the caches and can simply run again when
new ones arrive; unchanged region files come from its cache file, so a second run takes seconds.

```bash
python3 -I scripts/bobby-island-report.py --islands <bobby root>...               # table only: which folder holds which island
python3 -I scripts/bobby-island-report.py --merge=data/islands --jobs 8 <bobby root>...
```

- An island is recognised by places where players stand, `scripts/bobby-island-floors.txt` (60 per island, spread over the whole island, from the
  island graphs of SkyHanni-REPO). "34 of 60" known floors therefore also tells how much of an island is missing.
- The newest copy of a chunk wins. Chunks that a neighbour island's lobby cuts off or sends empty do not count, a chunk that is empty in a visit
  to the island itself does (Hypixel rebuilds islands: the Hub's east side changed in December 2026).
- Bobby saves a chunk only when it leaves the view, not when the player leaves the island. Around the last position a square of about 9x9 chunks is
  missing, on small islands everything. To record an island, walk from one end to the other and back until every part was out of view once.
- Crystal Hollows, Garden, Catacombs and Kuudra differ between lobbies or players; the fullest folder is copied.

**The maps the mod plans with** beyond the loaded world (`docs/travel.md`, "The island from before") are made of these copies:
`scripts/island-files.sh` writes one file for each island that is the same in every lobby into `build/island-files`, about 5 MB for all of them, reads each one back
and prints a table (chunks, places, ladders, bytes, times). `--upload` puts them onto the mod backend for every player, only on la's word. Run it again
when the copies or `IslandFile.VERSION` changed.

## Mining simulation (Dwarven Mines)

The testmod (`src/testmod`) has a second test world, `dwarven_test`: the Dwarven Mines from a Bobby cache, with
Hypixel-style server-side mining, as a test bed for the Auto Miner. Every Gradle run here takes `-PskipUpload`:
`runTestmodClient` and `runTestmodAuto` depend on `jar`, whose `uploadPrivateBuild` finalizer would otherwise put the
build into the `privat` channel (`scripts/sim-autotest.sh` always passes it).

**Terrain.** `scripts/bobby-island-report.py <bobby folders>` tells which cached folders are which island (village
floor, Mithril, Glacite Hard Stone, Crystal Hollows bounds, identical maps) and lists the Mithril-rich 64×64 boxes. In
the cache on `netcup` (`feat/auto-miner` worktree, `data/bobby-hypixel/`) only folder 679 is the Dwarven Mines, with
the Glacite Tunnels; there is no Crystal Hollows or Mineshaft folder. Merge it into the gitignored `data/` folder
(the box value needs `=` because it starts with a minus):

```bash
python3 -I scripts/bobby-island-report.py <bobby>/*              # <bobby>: the folder holding the numbered caches
python3 -I scripts/bobby-island-report.py --mithril-map <bobby>/679
python3 -I scripts/merge-bobby-regions.py --box=-272,271,-256,575 data/dwarven-region <bobby>/679
```

**Run.** `auto` (the default) starts the Auto Miner by `/xclipsen miner start` (module switched on for the run);
`scripted` is the old reference miner, which snaps the camera to the nearest visible ore and holds the attack key.

```bash
XCLIPSEN_SIM_SCENARIO=mining scripts/sim-autotest.sh 120
XCLIPSEN_SIM_SCENARIO=mining XCLIPSEN_SIM_LATENCY=0 XCLIPSEN_SIM_SET=inputJitter=0,oreRegenDelay=100 scripts/sim-autotest.sh 60
XCLIPSEN_SIM_SCENARIO=mining XCLIPSEN_SIM_MINER=macro XCLIPSEN_SIM_GOURMAND_AT=10 XCLIPSEN_SIM_START_AT=-55.5,143,137.5 scripts/sim-autotest.sh 300
XCLIPSEN_SIM_SCENARIO=mining XCLIPSEN_SIM_MINER_CONFIG=autoMinerMode=fastest,autoMinerMineshaftHunting=true XCLIPSEN_SIM_PORTAL_AT=60 scripts/sim-autotest.sh 90
XCLIPSEN_SIM_SCENARIO=mining XCLIPSEN_SIM_MINER=commission XCLIPSEN_SIM_COMMISSIONS=1 scripts/sim-autotest.sh 240
XCLIPSEN_SIM_SCENARIO=mining XCLIPSEN_SIM_MINER=route XCLIPSEN_SIM_MINER_CONFIG=routeMinerOres=umber+ruby scripts/sim-autotest.sh 900
XCLIPSEN_SIM_SCENARIO=mining XCLIPSEN_SIM_WALK=left:8,stop:40,right:8,stop:40,jump:5,stop:40,forward+sneak:10,stop:40 scripts/sim-autotest.sh 240
XCLIPSEN_SIM_SCENARIO=mining XCLIPSEN_SIM_DUMMY='-53.5,143,137.5;-55.5,143,139.5' scripts/sim-autotest.sh 240
python3 -I scripts/miner-target-steps.py build/sim-autotest/<label>/client.log   # step distances of the target order
./gradlew runTestmodClient -PskipUpload -PtestmodWorld=dwarven -PtestmodDwarvenRegionDir=$PWD/data/dwarven-region   # manual
```

`XCLIPSEN_SIM_MINER` (`auto`, `macro`, `commission`, `route`, `scripted`, `none`), `XCLIPSEN_SIM_SET` (`key=value,...`, see below),
`XCLIPSEN_SIM_GOURMAND_AT`, `XCLIPSEN_SIM_PORTAL_AT` and `XCLIPSEN_SIM_INVENTORY_AT` (seconds into the run), `XCLIPSEN_SIM_MINER_CONFIG` (miner
settings for the run, `autoMiner<Field>=value,...`, `commissionMacro<Field>=value,...` or `routeMiner<Field>=value,...`,
lists with `+`, not saved), `XCLIPSEN_SIM_COMMISSIONS=1` (the fake commissions below, before the start, for the Commission Macro), `XCLIPSEN_SIM_WALK` (`<keys>:<ticks>,...` with `forward`, `back`, `left`, `right`, `jump`,
`sneak`, `sprint` joined by `+`, or `stop`; repeated over the run, relative to the camera the miner turns),
`XCLIPSEN_SIM_DUMMY` (`x,y,z;...`: a player only the client sees, `RemotePlayer` "SimDummy", moved to the next
position every 15 s, for a player in the way of the Auto Miner), `XCLIPSEN_SIM_MINED` (`x,y,z;...`: spots other players
emptied, the ore around them is bedrock) and
`XCLIPSEN_SIM_START_AT` (default `-55.5,143,137.5`, about 166 exposed Mithril in reach) are the mining options; latency, label, terrain and the fresh
world work as for the Hideonleaf runs (`docs/hideonleaf-planner.md`). The world template is
`build/sim-autotest/world-template-dwarven`. `report.txt` (`scripts/sim-mining-report.py`) shows blocks per family,
blocks/min, Mithril Powder (1/2/5 per gray/prismarine/light-blue Mithril, Titanium apart), Tasty Mithril, how the ticks
were spent (digging, waiting on a broken block, idle), the break times the server measured against the expected
ticks, the scripted miner's client-side times (start sent to break seen; 0t when the block went before the dig
showed, as with pingless) and the regeneration delays. The client handles server packets once per frame; `carryOver`
shortens the block after a break it saw late, which the report lists as `carried`.
For `route`, the script also writes `miningSpeed` and `miningSpread` of `XCLIPSEN_SIM_SET` as the stats the mod once read
in the SkyBlock menu (`mining-spread/model.json`), because the route is planned with them.

**Frame rate.** Unattended runs (this scenario and the Hideonleaf one) draw no world, no HUD and no window by default and
take no screenshots, so the client reaches about 100 fps (`maxFps` 120) and the bot's per-frame camera moves as in the
real game. Packets, client ticks, mouse handling, the camera update and the crosshair pick (`client.hitResult`) still run
in every frame; only `GameRenderer.extract`'s level part and the window's present are skipped (`SkipWorldRenderingMixins`).
The mining run itself goes on game time, like the trips ("Game time" below): 60 frames per second of game time, as many ticks per
second as the machine can do, and the same result on a busy one. `XCLIPSEN_TRIP_REALTIME=1` keeps it on the wall clock.
`XCLIPSEN_SIM_RENDER=1` draws everything and takes the screenshots again (`build/sim-autotest/run/screenshots`), at 3 to 13
fps with software rendering. Runs before 2026-12-25 were all at that frame rate, those before 2026-12-27 on the wall clock: compare numbers only within one mode.

**Replay lines** (`MinerReplayTrace`, for watching a run as a replay). While the miner's trace is on (always in the sim; in the
game `/xclipsen dev miner diag on`, which also uploads it, or `/xclipsen dev miner debug on`), each run writes these into the same
`[AMDBG t=<tick>]` lines. A core that the loader got from the `privat` channel (`LoaderBridge.hasPrivateBuild`; the backend serves
that channel only to allowlisted accounts) records and uploads every run on its own, from start to stop, without writing it to
`latest.log`; `/xclipsen dev miner debug off` turns that off until the next start of the game. Builds from `dev` and `stable`
never do:

```
REPLAY v1 module=Commission Macro mod=1.5.0 speed=8344
CAM st=MINING e=-40.500,147.620,358.500 g=1 s=0 k=FS f=12:69.60/-1.80,28:69.84/-1.85
BLK -41,147,360 bedrock
```

- `LINE`: once the Auto Miner planned the standing line of its Mithril vein: the numbers of `/xclipsen dev miner line status`, `at` its
  one-block steps (`<blocks along the line>:<rise>`) and `line` its points about a block apart (`x,feet,z`).
- `REPLAY`: once at the start (or as the trace is switched on during a run); `speed` is the known Mining Speed or `?`.
- `CAM`: one per client tick. `st` engine state, `e` eye position at the end of the tick, `g` on ground, `s` crouching, `k` the
  movement keys the body got in this tick (`F` `B` `L` `R` `J`, `S` = sprint, `-` = none), `f` the camera since the last `CAM`
  line as `<ms since that line>:<yaw>/<pitch>`: one sample per frame, at most one per 12 ms, and the tick itself last. Yaw is not
  wrapped to ±180.
- `BLK`: the new block of every change the client sees within 24 blocks where an ore or bedrock was or is now. Changes farther
  away are not logged, so ore that grows back while the miner is elsewhere stays mined out in a replay.

**Numbers and targets.** `scripts/miner-replay.py` turns the lines into a page (camera, body and blocks as a replay) and a table
of numbers; `--stats-only` prints the table alone, `--compare old.log` puts an older run beside it. The rows from `cam_rest` on
tell how camera and feet flow: read at 30 pictures a second and only while the state is `MINING`, the way a video of a player is
measured. The last column names the range a Mithril run along a vein is built for (`TARGETS` in the script, measured from la
mining by hand). `--hand <csv>` adds such a video as a column of its own (one row per picture: `eye_x`, `eye_z`, `yaw`, `pitch`,
`keys`, `dist`; la's stays in the untracked `data/`):

```bash
python3 -I scripts/miner-replay.py build/sim-autotest/<label>/client.log --stats-only --hand la_trace_30fps.csv
python3 -I tools/miner-replay/test_miner_replay.py
```

**What the server does** (`MiningSimulation`, server thread, only in `dwarven_test`):

- The location override says Dwarven Mines on `mini77D`; the tab area is "Dwarven Mines", the sidebar zone "Glacite
  Tunnels" from z 208 and "Dwarven Base Camp" from z 176. A tab line " Mining Speed: ⸕N" and the player's latency
  (the simulated round trip) are sent as Hypixel's tab widget would.
- The client has hidden, permanent Mining Fatigue IV and never breaks a block. A mixin on
  `ServerPlayerGameMode.handleBlockBreakAction` hands start, abort and stop to the sim, delayed by `inputLatency` and
  `inputJitter` (`InputLatency`). The server counts each player's dig (`MiningDig`), sends the crack stages and breaks
  the block after `HypixelOres.miningTicks(strength, miningSpeed)` server ticks, counted from the first tick after the
  start arrived (a one-tick block breaks in that tick). The held tool needs the ore's Breaking Power (the kit's drill has 10) and the block must be in reach.
- Mined Mithril, Titanium, Umber and Tungsten become bedrock, mined Glacite and gemstones air (`MiningOreRules.leftover`,
  counted in la's Hypixel trace of 2026-12-19). They regenerate after `oreRegenDelay` (Mithril, Titanium),
  `umberTungstenRegenDelay` or `glaciteRegenDelay` (Glacite, gemstones), only over their own leftover, and an ore a player
  stands in waits until they are out of it. Mined Mithril
  turns into Titanium at once instead with `titaniumChance` (Titanium Insanium, 2.1–7.1 % by perk level), which turns
  back into its Mithril (bedrock, then the Mithril) only once it is mined. Before the world saves, every waiting ore and
  every such Titanium is put back.
- `miningSpread` (for gemstones `gemstoneSpread`) takes same-family neighbours by the rule the mod learned
  (`MiningSpreadFeature`).
- `keepProgress`, `carryOver` (+ `carryOverCap`) and `pingless` are Hypixel's high-ping rules of November 2026:
  progress is kept on a block left for another one; ticks spent attacking a block that already broke count for the
  next one; a one-tick block disappears on the client at once and breaks as its start arrives.
- `/hlt mining gourmand start|end` sends the Mithril Gourmand lines ("MITHRIL GOURMAND STARTED!", "Don Expresso is
  leaving in 1 minute!" one minute before the end, "MITHRIL GOURMAND ENDED!"); while it runs, each Mithril block drops
  Tasty Mithril (`MITHRIL_GOURMAND`) with `tastyMithrilChance`, also the ones the player's Pickobulus breaks unless
  `pickobulusTasty` is off (not documented on Hypixel). `/hlt mining portal` (or `portalChance` per tunnel ore)
  sends "WOW! You found a Glacite Mineshaft portal!" and puts the portal's name stand on the floor some blocks away for
  `portalTime` ticks (`SimPortal`; there is no shaft behind it).
- `/hlt mining commissions start|clear` (`SimCommissions`) shows a "Commissions:" tab widget as Hypixel does (Royal
  Mines Titanium 6/10, which never counts as the sim has no Royal Mines zone; Titanium Everywhere 0/4; Mithril Miner
  16/40; Goblin Slayer), advances it with every broken ore of the family (spread included) and sends "<NAME>
  Commission Complete!" when one is done; amounts are small so a run gets through them.
- `/hlt mining` (status), `kit`, `stats [reset]` and `regen`; every value is a sim setting in the `mining` category
  (`/hlt settings mining`, `/hlt set <key> <value>`).

| Setting | Default | Meaning |
|---|---|---|
| `miningSpeed` | 3000 | Mining Speed the server breaks with (gray Mithril 5 ticks, prismarine 8, light blue 15, Titanium 20) |
| `oreRegenDelay` | 300 | Ticks until Mithril and Titanium regenerate (wiki: 15 s) |
| `umberTungstenRegenDelay` | 2400 | The same for Umber and Tungsten (wiki: 2 min) |
| `glaciteRegenDelay` | 3600 | The same for Glacite and gemstones (wiki: 3 min) |
| `titaniumChance` | 0.02 | Chance that mined Mithril turns into Titanium at once |
| `miningSpread`, `gemstoneSpread` | 0 | Mining Spread stat, and the gemstones' own (100 = one extra block on average) |
| `keepProgress`, `carryOver` | true | High-ping rules, see above |
| `carryOverCap` | 5 | Most carried-over ticks (not measured) |
| `pingless` | false | Pingless instant blocks |
| `tastyMithrilChance` | 0.3 | Tasty Mithril per Mithril block during the Gourmand |
| `pickobulusTasty` | true | Mithril the player's Pickobulus breaks drops Tasty Mithril too |
| `gourmandDuration` | 6000 | Gourmand length in ticks (not measured) |
| `portalChance` | 0 | Portal line per Glacite Tunnels ore |
| `glaciteAreaInTab` | false | Also report "Glacite Tunnels" as the tab area (where `HypixelOres` looks for the tunnels) |
| `miningTrace` | true | `[MiningSim] BREAK`, `REGEN` and `TITANIUM` log lines |

**Limits compared with Hypixel.** All latency is client→server (the server's answers arrive at once), so a round trip
of N ticks is modelled as N ticks upstream. The chat lines' exact wording after the first sentence and their colours,
the regeneration delays, the carry-over cap, the Gourmand length and Hypixel's reach are not measured. Hard Stone and
other non-ores never break, a block that regenerates under a still-held attack is not resumed by itself (the client
has to start it again), Mining Speed comes only from the setting (no Haste, abilities or per-family bonuses), and the
stats follow the first player only. There is no Crystal Hollows or Mineshaft terrain. The sidebar zone is only set for
the Glacite part; other Dwarven Mines zones are empty.

## Divan simulation (Mines of Divan)

`XCLIPSEN_SIM_SCENARIO=divan scripts/sim-autotest.sh 900` runs the Divan Treasure Macro as a whole in the cached Crystal Hollows
lobby (`data/islands/crystal_hollows`, the travel world), on la's body with mana and latency, on the wall clock. `SimDivan` is the
Metal Detector game: `TREASURE` readings every 10 ticks while the detector is in the hand, a chest beside the treasure's spot half
a second after the feet are near, the find line, a Scavenged tool every third find and the four Keepers, a villager under a name
stand each. After 12 finds the Keepers get their tools, the macro stops and the client closes. `report.txt` has the finds, the
macro's own lines (every trip with ticks, warps and stalls) and its last status. `XCLIPSEN_SIM_SEED` hides other treasures,
`XCLIPSEN_SIM_START_AT` starts elsewhere, `XCLIPSEN_SIM_SET` changes sim settings (`speed=100`).

How often readings come, where the chest shows up, what a Keeper answers and where they stand on the ground is assumed: the
scenario proves that the macro's steps work together and that it gets everywhere, not that Hypixel behaves this way.

## Fairy Soul simulation (every stored island)

`XCLIPSEN_SIM_SCENARIO=fairysouls` runs Auto Fairy Souls on one island of the travel simulation, on la's body with mana and latency, on
the wall clock, until the bot stops or the time is up:

```bash
XCLIPSEN_SIM_SCENARIO=fairysouls scripts/sim-autotest.sh 900                                              # Spider's Den, nothing found yet
XCLIPSEN_SIM_SCENARIO=fairysouls XCLIPSEN_SIM_ISLAND=the_end scripts/sim-autotest.sh 600
XCLIPSEN_SIM_SCENARIO=fairysouls XCLIPSEN_SIM_SET=soulsFound=8,soulsUnknown=2,soulDeathAt=3 scripts/sim-autotest.sh 900
XCLIPSEN_SIM_SCENARIO=fairysouls XCLIPSEN_SIM_BOT=check XCLIPSEN_SIM_SET=soulsFound=3,soulsUnknown=1 scripts/sim-autotest.sh 180    # no bot
XCLIPSEN_SIM_SCENARIO=fairysouls XCLIPSEN_SIM_ISLAND=jerrys_workshop XCLIPSEN_SIM_ISLANDS=hub,the_park scripts/sim-autotest.sh 900 # in a row, then Tia
```

- **Souls** (`SimFairySouls`): every soul of the mod's own list (`FairySouls`) for the island, a hidden armor stand whose head fills the listed
  block. It is there while the player is within 48 blocks, with portal particles while it is missing and crit ones once it is found. A right or a
  left click within 4 blocks of the eye (vanilla's 3 and one for a player on the move) is answered in the chat, with `SOUL! You found a
  Fairy Soul!` or `You have already found that Fairy Soul!`.
- **Counts**: the tab list has `Area:`, `Fairy Souls: x/y` and `Profile:`. `/quests` opens the Quest Log, `/sbmenu` the SkyBlock Menu;
  from there clicks lead to the "Fairy Souls Guide" as in the scans of 2026-12-28 (`SoulPages`: titles, slots, names, lore). Nothing can be
  taken out of a menu. `/profileid` answers with the profile's id, a new one for every start of the world, so no list of an earlier run counts.
- **Several islands** (`SimIslands`): the world's own one is where the run begins, those of `XCLIPSEN_SIM_ISLANDS` are dimensions of their
  own, made from `data/islands/<name>` when the player first goes there. The bot has All Islands on, with every other island switched off.
  `/warp` leads to every island of the run, to another server with a new world and an unknown island for 1 s; those in
  `XCLIPSEN_SIM_WARPS_LOCKED=spider,park` answer that they are not unlocked. An `exit` of the trip list whose island is in the run takes the
  player along to beside the exit that leads back. The report has a line per island.
- **Tia the Fairy** (`SimTia`) stands in the Hub at the wiki's place, with a name above her and the menu "Fairy": "Exchange Fairy Souls"
  takes 5 a click. What waits for her at the start is the rest of the guide's sum by 5. A click with fewer than 5 left is a failure, and so
  is an own end of a run over several islands with 5 or more left.
- **By hand**, in a travel world: `/hlt souls start [seed]`, `status`, `die` and `stop`.
- **The bot** is started with `/xclipsen fairysouls start`, `BOT` lines name its goals and what it leaves out.
  `autoFairySoulsModuleEnabled` is switched on for the run and `autoFairySoulsBreaksEnabled` off, other fields with
  `XCLIPSEN_SIM_MINER_CONFIG=autoFairySouls<Field>=value`. When it does not start, the run ends at once
  with `RESULT FAILED: no bot ran`; a stop by its failsafe is exit code 1 as well. The latency is the one of la's body p1 (1 tick and up to
  one more), or `XCLIPSEN_SIM_LATENCY`.
- **`XCLIPSEN_SIM_BOT=check`** needs no bot (`SoulCheck`): it goes to the guide with `MenuWalk` from the Quest Log and from the SkyBlock Menu, clicks a
  soul that is found without the mod's knowledge, a missing one with the right and one with the left button, and opens the guide again.
  After every step the mod's own tracker (`FairySoulTracker`) must have read what the server knows: `RUN CHECK ok` or `FAILED` per step. The
  tab list counts the souls only for the step about it, so that the guide's counts can only come from the guide.
- **Report** (`report.txt`): souls found, seconds per soul, warps, `/warp`s, deaths, menus opened, stalls (3 s within 0.75 blocks without a
  menu), and for every soul left why, as the server saw it; the bot's own lines are above it. A click on a soul the mod knew to be found is a
  double visit: `RESULT FAILED` and exit code 1. One that was found without the mod's knowledge may be visited once (`unsure`). Likewise
  a failure: no find although souls were open, a stop with a problem, an open soul on the mod's list of found ones, and a disturbance
  (`soulDeathAt`, `soulDeathInMenu`, `soulStrayAt`, `soulStrayLeaving`) that never came, and a key that is still down 1 s after the end. A run cut by the time
  limit is `ok` with one find, and says so.

| `XCLIPSEN_SIM_SET` | Default | Meaning |
|---|---|---|
| `soulsFound`, `soulsUnknown` | 0 | Souls found before the start, drawn with `XCLIPSEN_SIM_SEED`, and how many of them the mod does not know |
| `soulClicks` | 1 | Clicks a soul takes (1 or 2) |
| `soulMenuLag`, `soulAnswerDelay` | 5, 3 | Ticks until a menu opens and until a soul answers |
| `soulStandUp`, `soulStandAside` | -1.45, 0 | Where the armor stand's feet are, from the listed block's floor and middle |
| `soulDeathAt`, `soulDeathTimes` | 0, 1 | The player dies beside the n-th missing soul they come to, so many times, and stands at the island's spawn |
| `soulDeathInMenu` | 0 | The player dies as the n-th menu has opened (2 = the guide after `/quests`); not opening the guide again is a failure |
| `soulDeathHub` | false | Every death leads to the Hub, which has to be one of the islands |
| `tiaWaiting` | 0 | So many more exchanges wait for Tia since before the run, which the guide does not show |
| `tiaMenuCloses`, `tiaTalksFirst` | false | Tia's menu closes after every exchange instead of opening anew; at the first click on her she only talks |
| `tiaForeignMenu` | false | Tia's menu has another title and other items than the bot knows: nothing may be clicked in it |
| `soulStrayAt` | 0 | Beside the n-th missing soul they come to the server moves the player to the spawn without a word; the bot has to stop with a failsafe |
| `soulStrayLeaving` | false | The last soul of an island brings a hit along; while the bot waits out that fight before its `/warp` to the next island, the server moves the player to the spawn without a word. The bot has to stop with a failsafe |
| `soulStopIn` | never | `step`, `jump`: the run stops the bot by its command, in a sneaked step to a soul's exact spot or in the air as it jumps for one. A bot that goes on is a failure, and 1 s later no key may be down |
| `warpNewServer` | false | A `/warp`, and the moves of `soulStrayAt` and `soulStrayLeaving`, leads to another server of the island: a new world on the client, another server name, and the island is unknown for 1 s |
| `warpServerTicks` | 10 | Ticks from "Warping..." to that server; 0: before the client's next tick, as when the client hangs |
| `soulMenuFewer` | 0 | The guide leaves so many found souls out of the island's count. When it then counts fewer than the mod knows and `soulTab` is off, each known one may be clicked once (`doubted`) |
| `soulTab` | true | The tab list has the line `Fairy Souls: x/y`, always with the right count |
| `soulOthersFound` | true | The guide counts every other island as full (off: as empty) |

`XCLIPSEN_SIM_SOULS_FOUND=id+id?` names the souls found before the start instead, with a `?` behind one the mod does not know.

Assumed and not measured: what a soul's entity is and how high it hangs, its particles, how many clicks it takes, that `/quests` opens the
Quest Log, every delay, whether the tab list counts the island, the lines and the place after a death, where an exit comes out, and what Tia
is, says and does after an exchange. There are no mobs. Souls behind something that Hypixel opens for a player (a wall for TNT, a gate, a
quest) hang where the list says, behind the closed terrain.

No run is open any more (2026-12-29). The longest one, The End with all twelve souls open, ended by itself after 453 s: the bot got itself out
three times (`/warp end`, `drag`, `end`) and then had nothing left to go to. What no run shows is the end by being stuck a fourth time ("stuck
again after 3 times /warp"); that has unit tests only (`SoulRunTest`, `IslandRunTest`).

## Mob simulation (Hub and Rift)

`XCLIPSEN_SIM_SCENARIO=mobs` lets a bot kill Hypixel's mobs in the travel world of the Hub or the Rift, on game time and without
pictures, and counts what came of it:

```bash
XCLIPSEN_SIM_SCENARIO=mobs XCLIPSEN_SIM_ISLAND=rift scripts/sim-autotest.sh 600                 # all vampires, Speed 100
XCLIPSEN_SIM_SCENARIO=mobs XCLIPSEN_SIM_ISLAND=hub XCLIPSEN_SIM_SPEED=250 XCLIPSEN_SIM_SEED=2 scripts/sim-autotest.sh 600
XCLIPSEN_SIM_SCENARIO=mobs XCLIPSEN_SIM_ISLAND=rift XCLIPSEN_SIM_MOBS=splatter,shy scripts/sim-autotest.sh 300
XCLIPSEN_SIM_SCENARIO=mobs XCLIPSEN_SIM_ISLAND=hub XCLIPSEN_SIM_WEAPON=hyperion XCLIPSEN_SIM_SLAYER=4 scripts/sim-autotest.sh 600
python3 -I scripts/sim-mobs-report.py build/sim-autotest/<label>/client.log
```

- **Report** (`report.txt`): kills per hour and per kind with the hits each took, time between kills, damage by what did it, drops (also planned ones) of
  more than 3 blocks, how long the feet stood still and what the bot was at then (teleports do not count as steps), the mobs each Wither Impact hit, client tick p50/p99 (wall clock), and every stop of the bot with its status line. A bot that stops is sent back to
  the start with everything full and started again after 5 s, up to five times. `[MobSim]` lines in `client.log` are the server's side,
  `[MobRun]` the run's.
- **Who fights**: the mod's Mob Killing (`ModFighter` sets its config: the mobs of the run, the slots, no breaks;
  `XCLIPSEN_SIM_HEAL_WARPS=1` turns on Warp With Heal Mana; `XCLIPSEN_SIM_WEAPON=hyperion` gives it a Hyperion in the Hub). `XCLIPSEN_SIM_BOT=scripted` takes `ScriptedFighter` instead, to compare: it
  learns from the server which mobs there are, walks there with the `Traveler`, stands still and clicks. A class of the mod that reads the
  wall clock has to be in `SimClockMixin`. The Shys are only there when `XCLIPSEN_SIM_MOBS` names them.
- **Revenant slayer** (`SlayerSimulation`, `XCLIPSEN_SIM_SLAYER=4` or `5` in the Hub): Maddox' call, link and menus, the quest on the sidebar, a boss
  after 25 kills with its timer and its owner above it, minibosses, for which there is a Reaper Falchion in slot 5 (at tier V also for the boss). The
  boss of tier V takes nothing from a Wither Impact; its TNT circle and its lightning are counted, not felt. `[SlayerSim]` lines tell what happened, the one with `END` in numbers:
  `unexpected` (a click or a command nobody should send) has to be missing there. Its texts are those of the guides and of la's log.
- **Player**: preset `p1` (la's body) with a sword and the AOTV in the Hub, preset `rift` in the Rift: Speed 100, 100 mana with 2 per
  second, a Leech Sword (23 damage) and the Healing Melon in hotbar slot 4 instead of the AOTV. `XCLIPSEN_SIM_SPEED` and `XCLIPSEN_SIM_SET`
  change that; the category Mobs of `SimSettings` has the damage, the hit cooldown, the Rift Time and the vampires' times.
- **By hand**: `/hlt preset rift` and `/hlt mobs start [seed]` in the world `travel_hub` or `travel_rift` (`-PtestmodWorld=`), then
  `/hlt mobs status` and `stop`.
- **What the client sees** is built like Hypixel's: a zombie, a player model with a UUID of version 2 that is not in the player list, or a
  head on an unseen armor stand, and the name with the health on a second armor stand, whose entity id follows the mob's. Hits, melon and
  warps reach the server with the latency of the travel profiles, and the answer to a hit comes `positionDelay` later.
- **Places** (`MobSpots`): the ghouls stand in the Graveyard's crypts. The Stillgore Château (chunks 10 to 17, 2 to 9) is missing in the
  Rift's map, so the vampires stand around the Village Plaza, and the Shys of the Wyld Woods with them.

From hypixelskyblock.minecraft.wiki (December 2026): names, levels, health, what a hit takes in hearts and Rift Time, the melon, the
Splatter's hearts, 14 s until a Crypt Ghoul is back, 8 minutes of Rift Time whose last 10 s no mob takes. **Assumed, never measured**: how
fast the mobs walk, from where they notice the player (the ghouls' 8 blocks are the wiki's), their pause between hits (vanilla's), 8 s until
a vampire is back, 3 s of the Shy's shield from half its health on, how long a Splatter's hearts lie there (10 s) and where, that a picked
heart also heals, the hit cooldown (vanilla's 10 ticks), the health regeneration and the damage per hit in the Hub. Left out: the 60 s of
Rift Time a Shy takes from whoever goes on looking at it, and where a player without hearts or Rift Time ends up (here: back at the start).

## Travel simulation (fixed trips per island)

`scripts/sim-travel.sh [islands] [trips]` sends the mod's walker over fixed trips on SkyBlock's islands and judges how it got
there. One client start per island runs all its trips, nothing is drawn, and the trips run on game time, about 9 times as fast
as on the wall clock ("Game time" below).

```bash
scripts/sim-travel.sh                                       # every island and trip, as la plays (profile P1)
scripts/sim-travel.sh hub,crimson 4,13                      # trips 4a, 4b and 13a ... on two islands
XCLIPSEN_TRIP_PROFILE=P8 XCLIPSEN_TRIP_REPEATS=3 scripts/sim-travel.sh glacite
XCLIPSEN_TRIP_PROFILE=P1,P1b,P2 scripts/sim-travel.sh hub   # one client start for several players, judged apart
XCLIPSEN_TRIP_COMPARE=<earlier client.log> scripts/sim-travel.sh hub    # before -> now, trip by trip
python3 -I scripts/sim-travel-report.py [--compare <logs>] <client.log> ...
```

- **Islands** are data: `src/testmod/resources/xclipsen_testmod_trips/<island>.txt` says what the island is (type, spawn,
  dimension), where its exits, pads and lifts are, and lists its trips with start, goal, what each proves, its disturbance and
  its extra pass rules (format: `README.md` there). A new island needs that file and its terrain, no code; `XCLIPSEN_TRIP_DIR=<folder>` tries lists that are
  not in the repo. Every start and goal was checked in the terrain. Trips 40 to 44 are about water (40, 41) and lava (42 to
  44); a fast body flies further into both, so run them with P4 to P7 too. Trip 48 ends on the ground under water, casts a rod
  there and stays 25 s; with `XCLIPSEN_SIM_RENDER=1` it leaves a picture of the bobber in `build/sim-autotest/run/screenshots`. The best time knows
  no water, so its limit there is a wide one. Trip 23 (`/warp` as a step of the way) is missing until
  the walker can do it.
- **Profiles** (`XCLIPSEN_TRIP_PROFILE`, presets `p0` to `p12` of `SimSettings`, also `/hlt preset p1`): P1 is la's normal body
  (Speed 400, Autostep, Jump Boost IV of the God Potion, 4 to 5 ticks from a warp click to the new position). Each other one
  changes P1: P1b no Jump Boost, P2 no Autostep, P3 Gravity Talisman, P4 to P7 Speed 100, 200, 300, 500, P8 neither Autostep
  nor Jump Boost, P9 beginner (Speed 100, neither, no warps, vanilla falls), P10 bad line and 15 server ticks per second, P11
  mana for five etherwarps, P12 5 % silent refusals and a lag back every 20 s. P0 is how the trips ran before the profiles
  (Speed 350, endless mana), to compare with older logs.
- **Disturbances** (`SimSettings`, category Travel, off by default, random parts from `travelSeed`): `positionDelay`,
  `warpRefuseChance`, `warpRefuseSpots`, `warpRefuseNext`, `warpEdgeMiss` (etherwarps along a block edge, measured 0.6),
  `noWarpRadius`, `lagBackBlocks` with `lagBackAfter`, `lagBackTimes` and `lagBackEvery`, `pushSpeed`, `serverTps`; for
  the player `jumpBoost`, `autostepReturnDelay`, `safeFall`, `maxMana`. A trip line can set them, and
  `XCLIPSEN_TRIP_SET=key=value,...` sets them for every trip.
- **View:** column `aside` counts the ticks a trip moves more than 45 degrees off the view, `start` the ticks to its first step;
  the line below the table adds how many of them come right after a first step and the longest stretch in one go.
- **Game time** (`SimClock`): the clock of both Minecraft's timers and the mod's own code goes on by one frame (60 per second)
  whenever the client has done one, and client and server tick in turn: every packet has arrived before the other side ticks.
  Ticks, keys and camera are those of 20 ticks per second, however fast or busy the machine is. The mod's clocks come from
  `SimClockMixin`; a class of the walker, the camera or the miners that reads `System.nanoTime` or `currentTimeMillis` must be one of its
  targets (`SimClockTargetsTest` finds the missing ones). Two things still take their real time: chunks, a server tick waits
  for them, at most the 50 ms it would last, and searches on the walker's planner thread, where a frame lasts 1/60 s meanwhile.
  `[Trips] CLOCK` in the log says how fast it went; `XCLIPSEN_TRIP_REALTIME=1` runs on the wall clock.
- **Two clients at once:** with `XCLIPSEN_SECOND_LOCK=<flock file of the machine's second heavy job>` a run takes whichever of
  the two locks is free, if two clients leave 4 GB, and `sim-travel.sh` starts two islands at a time (`XCLIPSEN_TRIP_JOBS`).
  Both have their own run directory (`run`, `run-2`) and display. One client takes about 2.4 GB (heap 1200 MB).
- **Best time:** `TripReference` searches the terrain on its own (no code shared with the walker) for about the fewest ticks
  a body needs on foot with this Speed, step and jump height. A trip with warps is compared with the same warps: the best
  time of every walked part plus the ticks the warps took to answer.
- **Another walker:** `TripWalker` is the only class of the trips that knows which walker it drives. Every trip gets a new one,
  so no trip suffers from the one before.
- **Exits, pads and lifts** do nothing here, but a trip that touches one ends there and has failed ("steps on the exit to
  THE_PARK"): on Hypixel the player would be somewhere else.
- **Set backs:** the integrated server checks movement like a vanilla one and puts the player back when it does not believe a
  step ("moved wrongly", for example a sneak over an edge while only one side has the talisman's step height). The report
  counts them; whether Hypixel does the same is not known.

**Terrain.** `data/islands/<island>` (gitignored; `glacite` is a link to `dwarven_mines`), merged from the Bobby caches by
`scripts/bobby-island-report.py --merge`, or else `data/<island>-region`. The trips fit the maps of December 2026: on an older
or newer one a trip may begin or end inside a block, which the log shows as `full=-1` in its `REF` line or as "not started".
The run prints a checksum of the terrain, so two runs on different maps are not compared by mistake.

**What it cannot show.** Hypixel's own movement checks and real lag backs, mobs and players that walk about, blocks only
one side sees, other players' warps, the +50 Speed for 3 s after each AOTV use, whether Feather Falling is in the
attribute, how long planning on the client's own thread takes (time stands still meanwhile, a real player loses frames),
and how the way looks to a person. A refused warp is silent here everywhere, also in areas without warps. The
best time knows no corners and lands a fall within 4 blocks of its edge, so it is a yardstick, not a record. A portal block
takes the player to Minecraft's own Nether or End instead of another island. Lava hurts like in vanilla (4 of 20 health every
10 ticks, then 15 s of fire); how much Hypixel's takes is not known.

## Crossings without the game (whole islands, thousands of walks)

`scripts/cross-walks.sh` sends the shared `Traveler` over whole crossings of every stored island without a client: about 6,000
walks (1,500 km of way) take five minutes on six cores. It is the quick first look before and after every change of the
walker; the travel simulation above and the game stay the proof.

```bash
scripts/cross-walks.sh                              # every island and player, 60 drawn ways an island on top of the lists
scripts/cross-walks.sh hub,crimson                  # two islands
scripts/cross-walks.sh hub 40,60 p1,p1w             # trips and players: p1, p1b, p2, p4 to p8 as above, on foot; w = with warps, s = with /warp (p1s, p1ws)
scripts/cross-walks.sh rift "" rift,riftw          # the Rift's own player: Speed 105, no talisman, 100 mana; w = with the Aspect of the Leech (4 blocks, 60 mana)
scripts/cross-walks.sh trace hub 40a p1             # every tick of one walk, with the walker's own log lines
scripts/cross-walks.sh replay crimson build/sim-autotest/<label>-crimson/client.log     # does the body here move like the client's?
scripts/cross-walks.sh trace hub "57,75,101;38,122,96" p1jw   # a way of your own, any feet cells (p1j: Jump Boost VI)
XCLIPSEN_CROSS_COMPARE="before=<out folder>" scripts/cross-walks.sh     # both side by side
XCLIPSEN_CROSS_REACH=0 scripts/cross-walks.sh                             # to the goal's own cell, not near it (a treasure spot)
```

- **What walks:** the real `Traveler` with its search, path, follower, steering, camera and warps. `CrossGame` stands in for the
  client: objects of the game's classes that were never constructed, with the few methods the walker reads. The keys move
  `BlockBody` on the island's real block shapes; only the chunks within 10 chunks of the player are loaded. `CrossLoader`
  loads the mod once per thread and gives it a clock and random seeds of its own, so a walk is the same every time. A search of
  the planner's thread runs at once and its result shows after a tick per 5,000 cells (`CrossClock`), about what it takes in the game;
  a look for leaps counts for 4 cells, one flown for 20. `JAVA_TOOL_OPTIONS=-Dcross.plans=<file>` writes down beside that what each plan really took.
  When the walker reads something new from the game, the walks fail with a `NullPointerException` in the game's method: override
  that one in `CrossGame`.
- **Unit tests** (`CrossWalkTest`) play it on small made-up islands, also what no trip of the lists brings about, such as a new goal
  while a warp flies (`CrossScenes`).
- **The server's part** (`CrossWalk`): a warp lands 4 to 5 ticks after its click where the mod's own rays say, 1,362 mana with 38 a
  second, the Autostep talisman is off from 2 ticks after a sneak begins until 3 to 4 after it ends. A `/warp` is answered after 4
  ticks and lands after 30 where `warps.json` says, every destination unlocked. A foot on a pad that leaves the island ends the
  walk; lifts and pads inside the island do nothing.
- **Comparing two states** (before a change of the walker is merged): once in a worktree on `main`, once on the branch, with the same islands, players and seeds:

  ```bash
  XCLIPSEN_CROSS_SEEDS=1-8 schwer --ab walks-main scripts/cross-walks.sh hub "" p1,p1j,p1w,p4      # in the worktree on main
  XCLIPSEN_CROSS_SEEDS=1-8 XCLIPSEN_CROSS_COMPARE="main=<that worktree>/build/cross-walks/out" schwer --ab walks-new scripts/cross-walks.sh hub "" p1,p1j,p1w,p4
  ```

  "Way by way" in the report then says what counts: ticks in % with the spread over the seeds, walks that arrive in only one of them, falls, and the ways that lose most.
  What was asked of a change so far: no way lost, no new fall, on average at most 0.1 % slower for each player unless that is the point of it, and a reason for every way
  that takes more than about 1.5 s longer. One seed is a first look: warps fall differently with every seed, a single way by 100 ticks and more. Eight seeds tell.
- **Lists:** `scripts/cross-walks/<island>.txt` (`README.md` there) in the format of the travel simulation's trip lists, so both can
  use them (`XCLIPSEN_TRIP_DIR` there; the other way round `XCLIPSEN_CROSS_LISTS=src/testmod/resources/xclipsen_testmod_trips`). Trips named `Tour n` belong together: goals in a row without a new start.
  `places/<island>.tsv` beside them holds the places between which more ways are drawn.
- **What it judges** (`CrossJudge`): stutter up and down that the planned way does not ask for, to and fro, speed dips, going up or
  back on the way down, jumps with Autostep, sprint jumps that come alone or in a row slower than the run, standing, stalls, late and frequent plans, unplanned falls (apart from them: a ledge that ends a planned
  drop part way down), harm (what a move only goes through, too), key changes, view
  against movement, the forward key down while the view is more than 60 degrees off where the body is 2.5 blocks later (`runs before it looks`),
  turns of 120 degrees and more within half a second with it down (`turns round on the run`; mostly spiral stairs, whose way turns like that), how calm the view is (share of the run it rests,
  degrees a second, turns of more than 40 degrees within 10 ticks), time and length against the simulation's yardstick on dry feet. Findings close together are one incident,
  named after its first one. `slower` is what vanilla's body does at that speed (a step down at Speed 400 costs half the speed
  while the body is in the air) and counts as fine.
- **With the module on for a while:** `JAVA_TOOL_OPTIONS=-Dcross.idle=100` lets 100 ticks go by before the first goal, in which the ground around is
  looked up already (`StandCache`). Without it a walk begins with the goal, the worst case for the first step.
- **With the island known from before:** `JAVA_TOOL_OPTIONS=-Dcross.memory=1` lets every walk remember its whole island, as if the backend's map were there.
- **By etherwarp where no way on foot leads:** `JAVA_TOOL_OPTIONS=-Dcross.warpWays=1` turns `TravelOptions.warpWays` on.
- **Results** in `build/cross-walks/out`: `report.md` (causes with sample places), `walks.tsv`, `incidents.tsv`, `findings.tsv`, `warps.tsv`
  (every warp that was begun: kind, how it ended, ticks and blocks until its click, ticks the feet stood for it, where they were
  then, the cell the server put them in, blocks down to a floor there (-1: none within 6) and blocks they fell until they stood).
- **How true it is:** the eleven Crimson trips of the simulation took the same ticks here within the spread of repeats, on foot and
  with warps. `replay` checks the body itself: it presses the keys and the camera of a client's log on `BlockBody`, tick by tick,
  and prints where it ends up elsewhere (none over 0.05 blocks in two rounds of those trips). Run it after a change of `BlockBody` or
  `WalkMotion` that a client trip exists for: a fault in both looks perfect here. Not in here: other players and mobs, lag
  backs, Hypixel's movement checks, refused warps, pads that throw.

## Show a trip (a video from one command)

"Show me how it walks from A to B" is one command, on `netcup`. A trip of 20 to 30 s is a video after two to four minutes, and
a first look (`<video>.png`, eight moments) after one to two; both paths go to the person who asked.

```bash
scripts/show-trip.sh hub 40,70,60 44,119,93 --aotv both --ref origin/feat/x     # start, goal, on foot and with warps, any commit
scripts/show-trip.sh crimson 90a                                                # a trip of the lists
scripts/show-trip.sh hub 40,70,60 44,119,93 --ref . --client                    # recorded in the game instead: slow, waits for Gradle
scripts/show-trip.sh --help                                                     # runs, player, speed, --alone, --keep
```

- **The answer** on stdout: how many of the runs (5) arrived, seconds (median, best, worst), stops, falls, the run shown and the
  path `data/videos/<island>-<from>-<to>-<foot|aotv>-<commit>.mp4`. The run shown is the median one; if none arrives, the one
  that came nearest, with the place where it ended. A start or goal that is no place to stand moves to the nearest one, and it
  says so. A trip over 45 s runs faster in the video, as the picture says (`--speed 1` against it).
- **What walks** is the walker of `--ref` (default `origin/main`), offline as in the section above, with the walks' own code from
  this checkout, on the machine with more free memory. The picture says "offline gerechnet" or "im Spiel aufgenommen". Launch
  pads, mobs and lag backs are not in it.
- **What draws** is the real game (`SimVideo`), one client on `netcup` and one on `onecom`, that share the pieces and stay
  open for five minutes for the next video. Where the camera behind the player has no room, the building is cut open.
- **What it keeps** in `data/show-trip`: `install` (what Gradle would start, only built again when the drawing code changes),
  `states` (the compiled walkers of the last commits; a new one compiles only what differs), `kotlinc-*`. All of it can go, the
  next video makes it again.

## Show a miner

One or two runs of a mining bot as a video beside each other, for la: through the bot's eyes on top, from behind below, with its
keys, the blocks as they break and grow back, and three numbers of the whole run (`miner-replay.py`).

```bash
scripts/show-miner.sh old/client.log new/client.log                         # "Heute" and "Neu", 20 s from second 30 on
scripts/show-miner.sh client.log --label "Auto Miner" --from 60 --seconds 30
```

The logs come from the mining scenario of `scripts/sim-autotest.sh` (they need its `CAM` and `BLK` lines). Drawn by the same
clients as [a trip](#show-a-trip-a-video-from-one-command), on the map `data/cross-walks/dwarven_mines` (`--island`); 20 s of two runs are 2,400
pictures. The hand does not swing and the block shows no cracks. The video lands in `data/videos/`, a still beside it.

## Path recording (how a player really moves)

Two developer commands measure the player's own movement, for the shared pathfinding, and a third one ([below](#the-course)) walks
by itself. The first two only read: no key, no camera turn, no packet. All write `[PTDBG t=<client tick>]` lines into `latest.log`; a core from the `privat` channel uploads them as well,
through the mining diagnostic's channel (`POST /api/mining/debug`; `/xclipsen dev miner diag status` shows its queue). Developer
mode is needed, so the uploads land on the mod test backend.

- `/xclipsen dev path status`: one block with what the client knows about the body right now: Speed stat and attribute, sprint,
  step height, gravity, jump strength, Jump Boost and the jump height they give, fall attributes, sneaking speed, other movement
  attributes off their default, the block under the feet, movement effects, the AOTV (slot, tuners, range, mana cost from its
  lore), mana, ping, TPS, island, area, zone, Cold, how many chunks are looked up for long plans (`chunksLookedUp`) and whether warps are
  known not to work here; then the walk that runs (`/path`, `goto`, the course) with its guards. `?` = the client does not know
  (Hypixel's ping always reads 1 ms). Sneak for a second within 30 s after it: the step height while sneaking is read too
  (`SNEAK step=0.60, standing=1.20, changedAfter=3t`), which tells the Autostep mode.
- `/xclipsen dev path record [name]` starts a recording and, given again, ends it. It also ends after 5 minutes, on a world
  change, on a disconnect and with developer mode. A bot that runs meanwhile is recorded like a player.

```
RECORD v1 name=corners mod=1.6.0 island=HUB area='Hub'
ATTR speed=330 step=1.20 gravity=0.080 jump=0.42 boost=0 safeFall=3.0 fallDamage=1.00
HELD aspect_of_the_void slot=3
GROUND stone friction=0.600
MOVE p=-2.500,70.000,-69.500 v=0.000,-0.078,0.504 g=1 s=0 r=1 k=FS f=12:69.60/-1.80,50:69.84/-1.85
WARP #1 ether from=-2.500,70.000,-69.500 look=69.84/-1.85 sneak=2 to=0.500,64.050,30.500 d=100.22 open=0 mana=1373
WARPCHAT #1 after=3 refused=1 There are blocks in the way
WARPNONE #1 after=31
SERVERPOS d=29.50 from=0.000,64.000,1.000 to=0.500,64.050,30.500 click=5 warp=#1 off=0.00
HURT hp=40.00>36.50 bar=2190/2400 drop=10.00 landed=3
RECORD end why='by command' ticks=1660 walked=305.2 warped=107.0 teleported=0.0 warps=6 lagbacks=1 tps=19.9
```

- `MOVE`: one per client tick. `p` feet at the end of the tick, `v` velocity after it, `g` on ground, `s` sneak key, `r` sprinting,
  `u=1` only while a screen or the chat is open, `k` and `f` as in the `CAM` replay line.
- `ATTR`, `HELD` (SkyBlock id), `GROUND` (block that carries the feet): at the start and when they change.
- `WARP`: a use click with an AOTV, AOTE or Aspect of the Leech left the client. `sneak` ticks the sneak key was down, `to` predicted feet position and
  `d` its distance (`-` = the ray finds none), `open` earlier clicks without an answer yet. `WARPCHAT`: Hypixel's refusal (no other
  chat is written). `WARPNONE`: no teleport within 30 ticks, or a later click was answered.
- `SERVERPOS`: every server position packet that moves the player: `d` distance, `click` ticks from the click to the first tick at
  the new place, `warp` the click it answers and `off` the distance to its prediction. Under 2 blocks and `warp=-` is a lag back.
- `HURT`: health lost (absorption that only runs out does not count), vanilla hearts and the action bar's health, with the
  fall that ended up to 15 ticks before.

### The course

`/xclipsen dev path course` measures in one go what the pathfinding has to assume about Hypixel. It has no fixed coordinates: it
looks for a place for every stage among the ways of up to 100 blocks around the player (`CoursePlaces`), takes the nearest one next
and leaves a stage out, with the reason, where there is none. The walker is the shared `Traveler`, with the failsafes of
`/xclipsen dev path goto`; the numbers go into a recording named `course`, with `COURSE` lines between the stages.

| Stage | Place | What its line in chat says |
|---|---|---|
| Run | 25 to 40 level, straight blocks | top speed, how far the body coasts without keys, lag backs |
| Steps | a straight flight 4 to 10 blocks high, up and down again | speed up and down, lag backs |
| Drop | a planned drop of 8 to 12 blocks | how deep the fall was, health lost |
| Ladder | a ladder higher than one transmission | whether a rung holds the body after a warp, and how far it sinks |
| Etherwarp past a ladder | a block that shows only behind a ladder | whether the etherwarp goes through |
| Warps | a trip of 60 to 95 blocks on foot and by warp | time, warps, ticks per warp, the worst miss, clicks without a teleport |
| Deep drop (`full`) | a planned drop of 16 to 24 blocks | how deep the fall was, health lost |
| /warp (`full`, last) | the island's `/warp` with the longest way from here | whether it was taken, how long it took, the view after it |

- `course` takes the first six, `course full` all eight, `course stop` (or `goto stop`) ends it. An input of the player ends it too.
- **Safe places only**: no stage starts, leads or ends within two blocks of lava, of anything harmful, of a hole without a bottom or
  of a fall deeper than the body takes; around the landing of a drop it is four blocks. A lag back on the run or the steps ends that stage; nothing is tried a second time.
- **When**: standing on the ground, with at least 70 % health, no fight in the last 10 s, no player within 8 blocks, and not in the
  Catacombs, Kuudra or the Rift. The same lobby has it once in 10 minutes. The stages with warps need an Aspect of the Void with
  Etherwarp in the hotbar and 400 mana.
- **In the simulation**: `XCLIPSEN_TRIP_COURSE=full scripts/sim-travel.sh hub 30a,33` runs one course from the start of each trip named
  (`quick` = without the two of `full`), on the wall clock. There is nothing to pass; read the `COURSE` lines in `client.log`. It
  tests the places and the walk, not the numbers: those are the simulation's own. `goto` types `/xclipsen dev path goto` with the
  goal of each trip instead (hub 48 is on the ground under water), and `stop` ends a course by command, by the W key and by opening
  the chat, and asks for another one in the same lobby, which has to be refused; for a trip to a fishing stand it ends the `goto`
  that stands there instead. What the command says is in the `[Path]` lines, where the body is 5 s later in `COURSE afterwards`.

**Report.** `scripts/path-report.py` (standard library only) turns the recordings of a log into numbers, one column each: time,
length, share on foot and by warp, speeds, stops, jumps, lag backs, warp delay and accuracy, camera rest and speed, degrees per
block, corners (blocks cut, how early the camera turns), drops (drift, damage), key changes and combinations. It reads the miner's
`CAM` lines too (only the ticks the bot walked), so a bot run stands next to a hand run; `-` marks what those lines do not carry.

```bash
python3 -I scripts/path-report.py latest.log --list                    # --list: every warp, drop, corner and lag back too
python3 -I scripts/path-report.py hand.log --name corners --compare build/sim-autotest/walk/client.log
python3 -I tools/miner-replay/test_path_report.py                      # its tests (and test_miner_replay.py next to it)
```

## Online end-to-end test (minigames)

`scripts/minigames-e2e.sh` plays real online matches between the mod client and a website-style player: the
headless client (as above) against a scripted **web guest** through a **local backend**. It proves that a web
player and an in-game player can play each other over the real protocol (`docs/minigames.md`, section 4).

```bash
scripts/minigames-e2e.sh                                  # all online-* targets
scripts/minigames-e2e.sh online-link,online-tictactoe     # a subset (online-link is implied by every target)
XCLIPSEN_BACKEND_DIR=~/workspace/xclipsen-mod-backend scripts/minigames-e2e.sh
```

It needs a backend checkout with `node_modules` (`npm ci`) that contains `scripts/minigame-web-guest-bot.js`
(default: `../xclipsen-mod-backend` next to this repo, else the backend worktree of the same branch).

### What it does

1. Takes the Gradle lock for the whole run (like `client-screenshots.sh`, which it then calls without locking again).
2. Starts the backend from the backend checkout on a free `127.0.0.1` port, with a fresh state file in the work folder,
   a random bot token, `MINIGAMES_WEB_GUESTS=true`, and its working directory in the work folder, so no `.env` is
   read. It never touches another backend instance or its data.
3. Links the client's account the way the Discord bot does in production: backend `scripts/minigame-dev-link.js`
   calls `/api/bot/links/upsert` and `/api/bot/auth/link-code` for `Player0` (offline UUID) and returns a one-time
   link code.
4. Starts the web guest, backend `scripts/minigame-web-guest-bot.js` (`--name WebBot --opponent Player0`): a guest
   session, a long-poll loop over `/events`, accepts invites from the player, plays legal moves with the backend's
   own JS engines (win, else block, else random; Battleship hunts) and follows rematch votes. It has a small local
   control API that the gametest uses to send invites, open lobbies and read the guest's copy of a match.
5. Runs `client-screenshots.sh` with the `online-*` targets of `OnlineMatchE2e` (gametest source set). That provider
   registers its targets only when `XCLIPSEN_E2E_BACKEND` is set, so normal screenshot runs stay offline.
6. Stops the bot (it writes `bot-summary.json`) and the backend, prints the matches the guest saw and the result.
   Every process it started is stopped on exit, also after a failure or Ctrl+C.

| Target | Scenario |
|---|---|
| `online-link` | Points the client at the local backend (dev mode: `devModeEnabled` + `devBackendBaseUrl`), runs `/xclipsen link <code>` and waits until online play connects |
| `online-tictactoe` | The guest invites; accept on the Invites screen; play to the end by clicking the board; both sides must agree on revision, status, result and the whole view, and the result must match the board; Rematch (the guest follows) starts round 2 with the other seat first; Resign + Confirm ends it with reason `resign` on both sides; Leave |
| `online-connectfour` | Invite the guest by typing its name on the hub's Online tab; play to the end; full agreement as above |
| `online-battleship` | The guest opens a lobby; join with the code (typed in lower case on the hub's Online tab); the guest's fleet placement must not reach the client; random fleet (X) and Ready (Enter); play to the end. Every few turns both views are compared: neither side sees more of the enemy than shots and sunk ships, and both agree on every shot. At the end the revealed fleets must equal the fleets both sides placed |

Moves are real clicks: a hidden copy of the board is probed to find where each legal action is, so the test does not
duplicate board geometry. The client clicks at most 8 moves per 3.5 s, below the backend's action limit (10 per 3 s),
which a Battleship hit streak would otherwise reach. Screenshots are named `online-<target>-<step>_gui2.png`
(e.g. `online-tictactoe-finished`).

| Variable | Default | Meaning |
|---|---|---|
| `XCLIPSEN_BACKEND_DIR` | see above | backend checkout to run |
| `XCLIPSEN_E2E_DIR` | `build/minigames-e2e` | work folder: `backend-data/`, `backend.log`, `bot.log`, `bot-summary.json`, `shots/` (replaced per run) |
| `XCLIPSEN_E2E_BOT_NAME` | `WebBot` | the guest's name |
| `XCLIPSEN_E2E_PLAYER` | `Player0` | the client's offline player name (the link code is issued for its offline UUID) |
| `XCLIPSEN_E2E_BOT_DELAY` | `350` | milliseconds the guest waits before each move (the backend allows 20 actions per 3 s) |

All variables of `client-screenshots.sh` apply too. The client log is `build/client-screenshots-run/client.log`;
lines starting with `E2E:` show the link and each agreed match.
