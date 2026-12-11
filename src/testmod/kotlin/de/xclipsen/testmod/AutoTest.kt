package de.xclipsen.testmod

import de.xclipsen.ircbridge.LocationTracker
import net.minecraft.client.Minecraft
import net.minecraft.client.Screenshot
import net.minecraft.client.gui.screens.PauseScreen
import net.minecraft.core.BlockPos
import net.minecraft.world.level.block.Blocks
import net.minecraft.world.level.block.state.BlockState
import net.minecraft.world.phys.Vec3
import org.slf4j.LoggerFactory

/**
 * Unattended bot run for `./gradlew runTestmodAuto`: once the test world is loaded it gives the kit, starts the bot of
 * the run's scenario ([AutoTestScenario], `-Dxclipsen.autotest.mode=hideonleaf|spotfarm|travel`, default hideonleaf on
 * Galatea and spotfarm in the hub),
 * takes a screenshot every [SCREENSHOT_INTERVAL_TICKS] and closes the game after the configured number of seconds
 * (`-Dxclipsen.autotest=<seconds>`) or when the scenario is complete. Everything else is read from latest.log afterwards.
 */
object AutoTest {
	private val LOGGER = LoggerFactory.getLogger("xclipsen_testmod/autotest")

	private const val PROPERTY = "xclipsen.autotest"
	private const val SETTLE_TICKS = 60
	private const val KIT_TO_START_TICKS = 40
	const val SCREENSHOT_INTERVAL_TICKS = 300
	private const val RESTART_DELAY_TICKS = 100
	private const val MAX_SECONDS = 1800

	private val durationTicks: Int? = System.getProperty(PROPERTY)?.toIntOrNull()?.coerceIn(10, MAX_SECONDS)?.times(20)

	private const val MODE_PROPERTY = "xclipsen.autotest.mode"
	private val MODE: String? = System.getProperty(MODE_PROPERTY)
	private val scenario: AutoTestScenario? = AutoTestScenarios.byId(MODE)
	private var scenarioChecked = false

	private var readyTicks = 0
	private var runTicks = 0
	private var kitGiven = false
	private var started = false
	private var finished = false
	private var stoppedSince = -1
	private var restarts = 0

	val enabled: Boolean get() = durationTicks != null

	fun onEndTick(client: Minecraft) {
		val total = durationTicks ?: return
		// Watching the run in another window must not open the pause menu (the bot stops on any screen).
		if (client.options.pauseOnLostFocus) client.options.pauseOnLostFocus = false
		// A pause menu opened before the option took effect (unfocused window at launch) would stop every bot start.
		if (client.gui.screen() is PauseScreen) {
			client.gui.setScreen(null)
			LOGGER.info("[AutoTest] closed the pause menu")
		}
		if (finished) {
			// Give the integrated server a second to apply the settings reset before quitting.
			if (++closeTicks >= CLOSE_DELAY_TICKS) client.stop()
			return
		}
		val scenario = checkScenario() ?: return
		val player = client.player
		if (player == null || client.level == null || LocationTracker.currentIsland != scenario.island) {
			readyTicks = 0
			return
		}
		readyTicks++
		if (!kitGiven) {
			if (readyTicks < SETTLE_TICKS) return
			// The optional terrain dump for the offline planner benchmark runs first; the bot waits for it.
			if (dumpState == DumpState.PENDING) {
				dumpState = DumpState.RUNNING
				LOGGER.info("[AutoTest] dumping the test terrain to {}", DUMP_FILE)
				TerrainDump.start(client, java.nio.file.Path.of(DUMP_FILE!!)) { ok ->
					dumpState = DumpState.DONE
					LOGGER.info("[AutoTest] terrain dump {}", if (ok) "written" else "failed")
				}
			}
			if (dumpState == DumpState.RUNNING) {
				readyTicks = SETTLE_TICKS
				return
			}
			kitGiven = true
			// Hypixel-like ping for the run; reset again when the run ends so manual sessions keep their settings.
			player.connection.sendCommand("hlt set inputLatency $LATENCY_TICKS")
			player.connection.sendCommand("hlt set inputJitter $JITTER_TICKS")
			AUTOSTEP?.let { player.connection.sendCommand("hlt set autostep $it") }
			player.connection.sendCommand("hlt kit")
			LOGGER.info("[AutoTest] kit requested; bot starts in {} ticks, run lasts {} s", KIT_TO_START_TICKS, total / 20)
			return
		}
		if (!started) {
			if (readyTicks < SETTLE_TICKS + KIT_TO_START_TICKS) return
			// A start position: the player moves there before the bot starts (a running bot stops on a teleport it did
			// not cause) and stands on a platform until the warmup is over.
			val startAt = START_AT
			if (startAt != null && movedAtTicks < 0) {
				movedAtTicks = readyTicks
				moveTo(client, player.uuid, startAt)
				return
			}
			if (startAt != null && readyTicks - movedAtTicks < MOVE_SETTLE_TICKS) return
			started = true
			AutoTestPerf.start()
			scenario.start(client, "initial start", runTicks)
		}

		runTicks++
		if (runTicks == PLATFORM_TICKS) removePlatform(client, player.uuid)
		scenario.tick(client, runTicks)
		AutoTestWalk.sample(player)
		if (runTicks % SCREENSHOT_INTERVAL_TICKS == 0) screenshot(client)
		if (runTicks % 100 == 0) {
			LOGGER.info("[AutoTest t={}] bot running {} fps={} | {}", runTicks, scenario.isRunning, client.fps, scenario.statusLine())
		}

		// The bot stops itself on hard errors; restart it a few times so one run covers several attempts.
		if (scenario.complete) {
			// A scenario with an end of its own (travel: the last leg is done) ends the run below.
		} else if (!scenario.isRunning) {
			if (stoppedSince < 0) {
				stoppedSince = runTicks
				LOGGER.info(
					if (scenario.restartsBot) "[AutoTest t={}] bot stopped on its own: {}" else "[AutoTest t={}] no bot running: {}",
					runTicks, scenario.statusLine(),
				)
				screenshot(client)
			} else if (scenario.restartsBot && runTicks - stoppedSince >= RESTART_DELAY_TICKS && restarts < MAX_RESTARTS) {
				restarts++
				stoppedSince = -1
				scenario.start(client, "restart $restarts/$MAX_RESTARTS", runTicks)
			}
		} else {
			stoppedSince = -1
		}

		if (runTicks >= total || scenario.complete) {
			finished = true
			if (scenario.complete) {
				LOGGER.info("[AutoTest t={}] scenario {} complete after {} restarts; closing the game", runTicks, scenario.id, restarts)
			} else {
				LOGGER.info("[AutoTest t={}] time is up after {} restarts; stopping bot and closing the game", runTicks, restarts)
			}
			scenario.stop("auto test finished")
			scenario.summaryLines().forEach { LOGGER.info("[AutoTest] RUN {}", it) }
			AutoTestPerf.stop()
			LOGGER.info("[AutoTest] {}", AutoTestPerf.line())
			LOGGER.info("[AutoTest] {}", AutoTestWalk.line(SimPlayers.counters(player.uuid).falls.get()))
			player.connection.sendCommand("hlt set inputLatency default")
			player.connection.sendCommand("hlt set inputJitter default")
			if (AUTOSTEP != null) player.connection.sendCommand("hlt set autostep default")
			screenshot(client)
		}
	}

	/**
	 * The run's scenario once it is known to fit this launch; otherwise the run ends with a reason. The default
	 * (hideonleaf in the Galatea world) logs nothing here, so its log stays as it was.
	 */
	private fun checkScenario(): AutoTestScenario? {
		val chosen = scenario
		if (scenarioChecked) return chosen
		scenarioChecked = true
		if (chosen == null) {
			LOGGER.error(
				"[AutoTest] unknown mode '{}' (-D{}; known: {}); closing the game",
				MODE, MODE_PROPERTY, AutoTestScenarios.all.joinToString { it.id },
			)
			finished = true
			return null
		}
		if (TestWorld.selected != chosen.world) {
			LOGGER.error(
				"[AutoTest] mode {} runs in the {} world, but this launch opens {} (-D{}); closing the game",
				chosen.id, chosen.world.id, TestWorld.selected.id, TestWorld.WORLD_PROPERTY,
			)
			finished = true
			return null
		}
		if (chosen.id != AutoTestScenarios.DEFAULT) LOGGER.info("[AutoTest] mode {} in the {} world", chosen.id, chosen.world.id)
		return chosen
	}

	private const val MAX_RESTARTS = 5
	private const val CLOSE_DELAY_TICKS = 20
	private var closeTicks = 0
	/** Measured Hypixel round trip (see [SimSettings.INPUT_LATENCY]): 3 + up to 1 tick jitter. */
	private val LATENCY_TICKS = System.getProperty("xclipsen.autotest.latency")?.toIntOrNull()?.coerceIn(0, 40) ?: 3

	/** `-Dxclipsen.autotest.autostep=true|false`: the Autostep Talisman for this run ([SimSettings.AUTOSTEP]); unset keeps the setting. */
	private val AUTOSTEP = System.getProperty("xclipsen.autotest.autostep")?.toBooleanStrictOrNull()
	private const val JITTER_TICKS = 1

	/**
	 * `-Dxclipsen.autotest.startAt=x,y,z` puts the player there before the bot first starts (a scenario, e.g. above a
	 * shaft): on a glass platform under the feet that goes [PLATFORM_TICKS] after the start, in the last ticks of the
	 * warmup (20 ticks), so the player drops as the bot begins. In the hub world it may also name a [HubMap] point,
	 * e.g. `golden-ghoul-a`.
	 */
	private val START_AT: Vec3? = System.getProperty("xclipsen.autotest.startAt")?.trim()?.let { spec ->
		spec.split(',').mapNotNull { it.trim().toDoubleOrNull() }.takeIf { it.size == 3 }?.let { Vec3(it[0], it[1], it[2]) }
			?: HubMap.point(spec)?.feet
	}
	private const val MOVE_SETTLE_TICKS = 20
	private const val PLATFORM_TICKS = 18
	private var movedAtTicks = -1
	/** Server thread only: the platform block and what it replaced. */
	private var platform: BlockPos? = null
	private var replaced: BlockState? = null

	/** `-Dxclipsen.autotest.dumpTerrain=<file>` writes the terrain dump ([TerrainDump]) before the bot starts. */
	private val DUMP_FILE: String? = System.getProperty("xclipsen.autotest.dumpTerrain")?.takeIf { it.isNotBlank() }

	private enum class DumpState { NONE, PENDING, RUNNING, DONE }

	private var dumpState = if (DUMP_FILE != null) DumpState.PENDING else DumpState.NONE

	private fun moveTo(client: Minecraft, playerId: java.util.UUID, destination: Vec3) {
		val server = client.singleplayerServer ?: return
		server.execute {
			val target = server.playerList.getPlayer(playerId) ?: return@execute
			val floor = BlockPos.containing(destination.x, destination.y - 0.5, destination.z)
			replaced = target.level().getBlockState(floor)
			platform = floor
			target.level().setBlockAndUpdate(floor, Blocks.GLASS.defaultBlockState())
			AotvSimulation.teleport(target, destination)
			LOGGER.info("[AutoTest] moved the player to {} on a platform at {} for the start", destination, floor.toShortString())
		}
	}

	private fun removePlatform(client: Minecraft, playerId: java.util.UUID) {
		val server = client.singleplayerServer ?: return
		server.execute {
			val floor = platform ?: return@execute
			val level = server.playerList.getPlayer(playerId)?.level() ?: return@execute
			level.setBlockAndUpdate(floor, replaced ?: Blocks.AIR.defaultBlockState())
			platform = null
			LOGGER.info("[AutoTest t={}] removed the start platform at {}", runTicks, floor.toShortString())
		}
	}

	/** Moves the player (server side, like a `/tp`) without a platform; for scenarios that reset between parts. */
	fun teleportPlayer(client: Minecraft, playerId: java.util.UUID, destination: Vec3) {
		val server = client.singleplayerServer ?: return
		server.execute {
			val target = server.playerList.getPlayer(playerId) ?: return@execute
			AotvSimulation.teleport(target, destination)
		}
	}

	fun screenshot(client: Minecraft) {
		try {
			// Saved with a timestamp under run/screenshots; the log line ties it to the run tick.
			Screenshot.grab(client, true)
			LOGGER.info("[AutoTest t={}] screenshot taken", runTicks)
		} catch (exception: RuntimeException) {
			LOGGER.warn("[AutoTest t={}] screenshot failed", runTicks, exception)
		}
	}
}
