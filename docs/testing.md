# Testing

## Unit tests

`./gradlew test` runs the JUnit tests in `src/test` (pure logic, no Minecraft client).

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

## Simulation runs (fake Hypixel)

`scripts/sim-autotest.sh` runs a bot unattended in the testmod's fake Hypixel: the Hideonleaf bot on Galatea, or the
Spot Farming bot and the travel legs in the Hub with simulated Crypt and Golden Ghouls. Worlds, scenarios, settings,
the ghoul spots and the travel legs are described in [simulation.md](simulation.md); the Hideonleaf planner and its
benchmark in [travel-planner.md](travel-planner.md).

Every run ends with one performance line of the client, measured only while the scenario runs:

```
[AutoTest] PERF ticks=<n> tickMs p50=<x> p99=<x> max=<x> over50=<n> frames=<n> frameMs p50=<x> p99=<x> maxAt=<t> firstMs=<x>
```

| Field | Meaning |
|---|---|
| `ticks`, `tickMs` | client ticks and their duration from the first to the last tick listener (every mod's tick work and vanilla's), nearest-rank p50/p99 and the maximum |
| `over50` | ticks longer than the 50 ms budget of a tick |
| `maxAt` | run tick of the longest tick (0 is the tick the scenario started its bot in) |
| `firstMs` | that first tick, with the scenario's setup (a template saved to the config, the bot's start) |
| `frames`, `frameMs` | frames and the client's own frame time (`Minecraft.getFrameTimeNs`: ticks and render, without the frame limiter's wait), sampled once per frame |

`scripts/sim-autotest-report.py` prints it as `perf:` next to the planner's own plan times (`plan ms p50/p95/max` from
the `PLAN#` lines). Software rendering under Xvfb makes frames slow, so compare frame times only between runs on the
same machine; tick times are the better measure of what a bot costs.
