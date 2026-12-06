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
`src/gametest/resources/fabric.mod.json`. `CoreScreenshots` (title and `/xclipsen` settings) is the example.
To add, say, the minigame hub, create `src/gametest/kotlin/de/xclipsen/ircbridge/gametest/MinigameScreenshots.kt`:

```kotlin
object MinigameScreenshots : ScreenshotProvider {
	override fun registerScreenshots(screens: ScreenshotScreens) {
		screens.register("hub", "Minigame hub") { MinigameHubScreen(parent = null) }
		screens.register(
			name = "hub-tictactoe",
			description = "Hub after picking Tic-Tac-Toe",
			script = {
				click(120.0, 80.0)      // GUI-scaled coordinates, as the screen sees them
				waitTicks(2)
				capture("selected")     // saves hub-tictactoe-selected_gui2.png
			},
		) { MinigameHubScreen(parent = null) }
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
