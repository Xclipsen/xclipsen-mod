package de.xclipsen.testmod

import de.xclipsen.ircbridge.IslandType
import de.xclipsen.ircbridge.LocationTracker
import de.xclipsen.ircbridge.XclipsenIrcBridgeClient
import de.xclipsen.ircbridge.hideonleaf.HideonleafBot
import de.xclipsen.ircbridge.hideonleaf.HideonleafMacroOptions
import de.xclipsen.ircbridge.hideonleaf.HideonleafRunStats
import de.xclipsen.ircbridge.hideonleaf.HideonleafStopCause
import net.minecraft.client.Minecraft
import net.minecraft.client.Screenshot
import net.minecraft.client.gui.screens.PauseScreen
import net.minecraft.core.BlockPos
import net.minecraft.world.level.block.Blocks
import net.minecraft.world.level.block.state.BlockState
import net.minecraft.world.phys.Vec3
import org.slf4j.LoggerFactory

/**
 * Unattended bot run for `./gradlew runTestmodAuto`: once the Galatea test world is loaded it gives the kit, starts
 * the Hideonleaf bot, takes a screenshot every [SCREENSHOT_INTERVAL_TICKS] and closes the game after the configured
 * number of seconds (`-Dxclipsen.autotest=<seconds>`). Everything else is read from latest.log afterwards.
 */
object AutoTest {
	private val LOGGER = LoggerFactory.getLogger("xclipsen_testmod/autotest")

	private const val PROPERTY = "xclipsen.autotest"
	private const val SETTLE_TICKS = 60
	private const val KIT_TO_START_TICKS = 40
	private const val SCREENSHOT_INTERVAL_TICKS = 300
	private const val RESTART_DELAY_TICKS = 100
	private const val MAX_SECONDS = 1800

	private val durationTicks: Int? = System.getProperty(PROPERTY)?.toIntOrNull()?.coerceIn(10, MAX_SECONDS)?.times(20)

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
		val player = client.player
		if (player == null || client.level == null || LocationTracker.currentIsland != IslandType.GALATEA) {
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
			startBot(client, "initial start")
		}

		runTicks++
		if (runTicks == PLATFORM_TICKS) removePlatform(client, player.uuid)
		if (runTicks % SCREENSHOT_INTERVAL_TICKS == 0) screenshot(client)
		if (runTicks % 100 == 0) {
			LOGGER.info("[AutoTest t={}] bot running {} fps={} | {}", runTicks, HideonleafBot.isRunning, client.fps, HideonleafBot.statusLine())
		}

		// The bot stops itself on hard errors; restart it a few times so one run covers several attempts.
		if (!HideonleafBot.isRunning) {
			if (stoppedSince < 0) {
				stoppedSince = runTicks
				LOGGER.info("[AutoTest t={}] bot stopped on its own: {}", runTicks, HideonleafBot.statusLine())
				screenshot(client)
			} else if (runTicks - stoppedSince >= RESTART_DELAY_TICKS && restarts < MAX_RESTARTS) {
				restarts++
				stoppedSince = -1
				startBot(client, "restart $restarts/$MAX_RESTARTS")
			}
		} else {
			stoppedSince = -1
		}

		if (runTicks >= total) {
			finished = true
			LOGGER.info("[AutoTest t={}] time is up after {} restarts; stopping bot and closing the game", runTicks, restarts)
			if (HideonleafBot.isRunning) HideonleafBot.stop("auto test finished", HideonleafStopCause.END)
			// Whole-run statistics over every restart (each bot stop also logs its own [HLDBG] RUN summary).
			HideonleafRunStats.summaryLines(total = true).forEach { LOGGER.info("[AutoTest] RUN {}", it) }
			player.connection.sendCommand("hlt set inputLatency default")
			player.connection.sendCommand("hlt set inputJitter default")
			screenshot(client)
		}
	}

	private const val MAX_RESTARTS = 5
	private const val CLOSE_DELAY_TICKS = 20
	private var closeTicks = 0
	/** Measured Hypixel round trip (see [SimSettings.INPUT_LATENCY]): 3 + up to 1 tick jitter. */
	private val LATENCY_TICKS = System.getProperty("xclipsen.autotest.latency")?.toIntOrNull()?.coerceIn(0, 40) ?: 3
	private const val JITTER_TICKS = 1
	/** Macro variation for the run (`-Dxclipsen.autotest.variation=0..1`, e.g. 0 for the unvaried bot); unset keeps the default. */
	private val VARIATION = System.getProperty("xclipsen.autotest.variation")?.toFloatOrNull()?.takeIf { !it.isNaN() }?.coerceIn(0.0f, 1.0f)
	/** `-Dxclipsen.autotest.holdClick=<blocks>`: Hold Right-Click on, held from this many blocks from the shulker (0 = off). */
	private val HOLD_DISTANCE = System.getProperty("xclipsen.autotest.holdClick")?.toDoubleOrNull()?.takeIf { it.isFinite() && it > 0.0 }
	/** `-Dxclipsen.autotest.fightDistance=<blocks>`: Fight Distance for this run (default: the config's). */
	private val FIGHT_DISTANCE = System.getProperty("xclipsen.autotest.fightDistance")?.toDoubleOrNull()?.takeIf { it.isFinite() }

	/**
	 * `-Dxclipsen.autotest.startAt=x,y,z` puts the player there before the bot first starts (a scenario, e.g. above a
	 * shaft): on a glass platform under the feet that goes [PLATFORM_TICKS] after the start, in the last ticks of the
	 * warmup (20 ticks), so the player drops as the bot begins.
	 */
	private val START_AT: Vec3? = System.getProperty("xclipsen.autotest.startAt")
		?.split(',')?.mapNotNull { it.trim().toDoubleOrNull() }?.takeIf { it.size == 3 }?.let { Vec3(it[0], it[1], it[2]) }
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

	private fun startBot(client: Minecraft, reason: String) {
		// The bot only runs with its module on; the shared run/ config may have it off (or be fresh), the test needs it on.
		HideonleafMacroOptions.moduleEnabled = true
		VARIATION?.let { HideonleafMacroOptions.variation = it }
		HOLD_DISTANCE?.let {
			HideonleafMacroOptions.holdClick = true
			HideonleafMacroOptions.holdDistance = HideonleafMacroOptions.holdDistanceOf(it)
			XclipsenIrcBridgeClient.instance?.config()?.let { config ->
				config.hideonleafMacroHoldClick = true
				config.hideonleafMacroHoldDistance = HideonleafMacroOptions.holdDistance
			}
			LOGGER.info("[AutoTest] Hold Right-Click on, Hold Distance {}", HideonleafMacroOptions.holdDistance)
		}
		FIGHT_DISTANCE?.let {
			HideonleafMacroOptions.fightDistance = HideonleafMacroOptions.fightDistanceOf(it)
			XclipsenIrcBridgeClient.instance?.config()?.hideonleafMacroFightDistance = HideonleafMacroOptions.fightDistance
		}
		LOGGER.info("[AutoTest] Fight Distance {}", HideonleafMacroOptions.fightDistance)
		// A fresh run directory (scripts/sim-autotest.sh) has the modules off; enabled for this session only, not saved.
		XclipsenIrcBridgeClient.instance?.config()?.let { config ->
			if (!config.hideonleafHelperEnabled || !config.hideonleafMacroEnabled || !HideonleafMacroOptions.moduleEnabled) {
				config.hideonleafHelperEnabled = true
				config.hideonleafMacroEnabled = true
				HideonleafMacroOptions.moduleEnabled = true
				LOGGER.info("[AutoTest] enabled the Hideonleaf Helper and Macro modules for this run")
			}
		}
		val result = HideonleafBot.start(client)
		LOGGER.info("[AutoTest t={}] starting bot ({}, variation {}): {}", runTicks, reason, HideonleafMacroOptions.variation, result ?: "ok")
	}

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

	private fun screenshot(client: Minecraft) {
		try {
			// Saved with a timestamp under run/screenshots; the log line ties it to the run tick.
			Screenshot.grab(client, true)
			LOGGER.info("[AutoTest t={}] screenshot taken", runTicks)
		} catch (exception: RuntimeException) {
			LOGGER.warn("[AutoTest t={}] screenshot failed", runTicks, exception)
		}
	}
}
