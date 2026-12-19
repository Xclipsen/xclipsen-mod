package de.xclipsen.testmod

import de.xclipsen.ircbridge.autominer.AutoMinerBot
import de.xclipsen.ircbridge.autominer.AutoMinerOptions
import de.xclipsen.ircbridge.IslandType
import de.xclipsen.ircbridge.LocationTracker
import de.xclipsen.ircbridge.XclipsenIrcBridgeClient
import de.xclipsen.ircbridge.hideonleaf.HideonleafBot
import de.xclipsen.ircbridge.hideonleaf.HideonleafMacroOptions
import de.xclipsen.ircbridge.hideonleaf.HideonleafRunStats
import de.xclipsen.ircbridge.automation.safety.BotStopCause
import net.fabricmc.fabric.api.client.command.v2.ClientCommands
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
 *
 * `-Dxclipsen.autotest.scenario=mining` runs the Dwarven Mines mining scenario instead ([tickMining]): the same
 * latency, start position, screenshots and shutdown, with the Auto Miner (`/xclipsen miner start`, once it exists) or
 * the [ScriptedMiner].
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
		if (MINING) {
			tickMining(client, total)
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
			if (HideonleafBot.isRunning) HideonleafBot.stop("auto test finished", BotStopCause.END)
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
	/** `-Dxclipsen.autotest.followBullet=true|false`: Follow Bullet for this run (default: the config's). */
	private val FOLLOW_BULLET = System.getProperty("xclipsen.autotest.followBullet")?.toBooleanStrictOrNull()
	/** `-Dxclipsen.autotest.clickDistance=<blocks>`: Click Distance for this run (default: the config's). */
	private val CLICK_DISTANCE = System.getProperty("xclipsen.autotest.clickDistance")?.toDoubleOrNull()?.takeIf { it.isFinite() }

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
		FOLLOW_BULLET?.let {
			HideonleafMacroOptions.followBullet = it
			XclipsenIrcBridgeClient.instance?.config()?.hideonleafMacroFollowBullet = it
		}
		CLICK_DISTANCE?.let {
			HideonleafMacroOptions.clickDistance = HideonleafMacroOptions.clickDistanceOf(it)
			XclipsenIrcBridgeClient.instance?.config()?.hideonleafMacroClickDistance = HideonleafMacroOptions.clickDistance
		}
		LOGGER.info("[AutoTest] Click Distance {}, Follow Bullet {}", HideonleafMacroOptions.clickDistance, HideonleafMacroOptions.followBullet)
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

	// ── Mining scenario ─────────────────────────────────────────────────

	/** `-Dxclipsen.autotest.scenario=mining`: the Dwarven Mines mining run. */
	private val MINING = System.getProperty("xclipsen.autotest.scenario")?.trim()?.lowercase() == "mining"

	enum class MinerMode { AUTO, MACRO, SCRIPTED, NONE }

	/**
	 * `-Dxclipsen.autotest.miner=auto|macro|scripted|none`: who mines. auto takes the Auto Miner when its command
	 * `/xclipsen miner start` exists and the [ScriptedMiner] otherwise; none only stands there (manual checks).
	 */
	private val MINER_REQUEST: MinerMode = System.getProperty("xclipsen.autotest.miner")?.trim()?.uppercase()
		?.let { name -> MinerMode.entries.firstOrNull { it.name == name } } ?: MinerMode.AUTO
	private var miner = MinerMode.NONE

	private val SETTING_KEY = Regex("[A-Za-z]{1,40}")
	private val SETTING_VALUE = Regex("[A-Za-z0-9_.\\-]{1,20}")

	/** `-Dxclipsen.autotest.set=key=value,key=value`: sim settings for this run (`/hlt set`), reset to default at the end. */
	private val SETTINGS: List<Pair<String, String>> = System.getProperty("xclipsen.autotest.set").orEmpty()
		.split(',').mapNotNull { entry ->
			val parts = entry.split('=', limit = 2).map { it.trim() }
			if (parts.size != 2 || !SETTING_KEY.matches(parts[0]) || !SETTING_VALUE.matches(parts[1])) null else parts[0] to parts[1]
		}

	/** `-Dxclipsen.autotest.gourmandAt=<seconds>` starts the Mithril Gourmand that many seconds into the run. */
	private val GOURMAND_AT_TICKS = System.getProperty("xclipsen.autotest.gourmandAt")?.toIntOrNull()?.takeIf { it >= 0 }?.times(20)

	/**
	 * `-Dxclipsen.autotest.minerConfig=autoMinerMode=fastest,autoMinerMineshaftHunting=true` sets Auto Miner config fields
	 * (`autoMiner*` only: booleans, numbers, strings) for this run; nothing is saved.
	 */
	private val MINER_CONFIG: List<Pair<String, String>> = System.getProperty("xclipsen.autotest.minerConfig").orEmpty()
		.split(',').mapNotNull { entry ->
			val parts = entry.split('=', limit = 2).map(String::trim)
			if (parts.size == 2 && parts[0].startsWith("autoMiner")) parts[0] to parts[1] else null
		}

	private fun applyMinerConfig(config: de.xclipsen.ircbridge.BridgeConfig) {
		for ((name, value) in MINER_CONFIG) {
			val field = runCatching { config.javaClass.getDeclaredField(name) }.getOrNull()
			if (field == null) {
				LOGGER.warn("[AutoTest] unknown Auto Miner field {}", name)
				continue
			}
			field.isAccessible = true
			val parsed: Any? = when (field.type) {
				java.lang.Boolean.TYPE -> value.toBooleanStrictOrNull()
				Integer.TYPE -> value.toIntOrNull()
				java.lang.Long.TYPE -> value.toLongOrNull()
				java.lang.Float.TYPE -> value.toFloatOrNull()
				java.lang.Double.TYPE -> value.toDoubleOrNull()
				String::class.java -> value
				else -> null
			}
			if (parsed == null) {
				LOGGER.warn("[AutoTest] cannot set {} to '{}'", name, value)
				continue
			}
			field.set(config, parsed)
			LOGGER.info("[AutoTest] {} = {} for this run", name, parsed)
		}
	}

	/** `-Dxclipsen.autotest.portalAt=<seconds>` sends the mineshaft portal line that many seconds into the run. */
	private val PORTAL_AT_TICKS = System.getProperty("xclipsen.autotest.portalAt")?.toIntOrNull()?.takeIf { it >= 0 }?.times(20)

	/** Headless runs never grab the mouse, and vanilla only digs with it grabbed ([de.xclipsen.testmod.mixin.MouseHandlerGrabMixin]). */
	val forcesMouseGrab: Boolean get() = MINING && enabled && started && !finished

	private fun tickMining(client: Minecraft, total: Int) {
		val player = client.player
		if (player == null || client.level == null || LocationTracker.currentIsland != IslandType.DWARVEN_MINES) {
			readyTicks = 0
			return
		}
		readyTicks++
		if (!kitGiven) {
			if (readyTicks < SETTLE_TICKS) return
			kitGiven = true
			player.connection.sendCommand("hlt set inputLatency $LATENCY_TICKS")
			player.connection.sendCommand("hlt set inputJitter $JITTER_TICKS")
			SETTINGS.forEach { (key, value) -> player.connection.sendCommand("hlt set $key $value") }
			player.connection.sendCommand("hlt mining kit")
			START_AT?.let { teleport(client, player.uuid, it) }
			LOGGER.info("[AutoTest] mining run: settings {}, miner starts in {} ticks, run lasts {} s", SETTINGS, KIT_TO_START_TICKS, total / 20)
			return
		}
		if (!started) {
			if (readyTicks < SETTLE_TICKS + KIT_TO_START_TICKS) return
			started = true
			player.connection.sendCommand("hlt mining stats reset")
			startMiner(client)
		}

		runTicks++
		if (runTicks == GOURMAND_AT_TICKS) player.connection.sendCommand("hlt mining gourmand start")
		if (runTicks == PORTAL_AT_TICKS) player.connection.sendCommand("hlt mining portal")
		if (miner == MinerMode.SCRIPTED) ScriptedMiner.tick(client)
		if (runTicks % SCREENSHOT_INTERVAL_TICKS == 0) screenshot(client)
		if (runTicks % 100 == 0) {
			val status = when (miner) {
				MinerMode.SCRIPTED -> ScriptedMiner.statusLine()
				MinerMode.MACRO -> AutoMinerBot.statusLine()
				else -> ""
			}
			LOGGER.info("[AutoTest t={}] miner {} fps={} | {}", runTicks, miner, client.fps, status)
		}
		if (runTicks >= total) {
			finished = true
			LOGGER.info("[AutoTest t={}] time is up; stopping the miner and closing the game", runTicks)
			when (miner) {
				MinerMode.MACRO -> {
					LOGGER.info("[AutoTest] RUN Auto Miner: {}", AutoMinerBot.statusLine())
					player.connection.sendCommand("xclipsen miner stop")
				}
				MinerMode.SCRIPTED -> ScriptedMiner.stop(client)
				else -> Unit
			}
			client.options.keyAttack.setDown(false)
			if (miner == MinerMode.SCRIPTED) ScriptedMiner.summaryLines().forEach { LOGGER.info("[AutoTest] RUN {}", it) }
			// The server's statistics: blocks, powder, idle time and the break times it measured.
			client.singleplayerServer?.execute { MiningSimulation.logSummary("auto test end") }
			player.connection.sendCommand("hlt set inputLatency default")
			player.connection.sendCommand("hlt set inputJitter default")
			SETTINGS.forEach { (key, _) -> player.connection.sendCommand("hlt set $key default") }
			screenshot(client)
		}
	}

	private fun startMiner(client: Minecraft) {
		val macroExists = ClientCommands.getActiveDispatcher()?.root?.getChild("xclipsen")?.getChild("miner")?.getChild("start") != null
		miner = when (MINER_REQUEST) {
			MinerMode.AUTO -> if (macroExists) MinerMode.MACRO else MinerMode.SCRIPTED
			else -> MINER_REQUEST
		}
		when (miner) {
			MinerMode.MACRO -> {
				if (!macroExists) LOGGER.warn("[AutoTest] /xclipsen miner start does not exist (yet); the command will fail")
				// A fresh run directory has the module off; enabled for this session only, not saved.
				XclipsenIrcBridgeClient.instance?.config()?.let { config ->
					if (!config.autoMinerModuleEnabled) {
						config.autoMinerModuleEnabled = true
						LOGGER.info("[AutoTest] enabled the Auto Miner module for this run")
					}
					applyMinerConfig(config)
					AutoMinerOptions.apply(config)
				}
				client.player?.connection?.sendCommand("xclipsen miner start")
			}
			MinerMode.SCRIPTED -> ScriptedMiner.start(client)
			else -> Unit
		}
		LOGGER.info("[AutoTest t={}] miner {} (requested {}, Auto Miner command {})", runTicks, miner, MINER_REQUEST, if (macroExists) "found" else "missing")
	}

	/** Mining start position: on the ground, no platform. */
	private fun teleport(client: Minecraft, playerId: java.util.UUID, destination: Vec3) {
		val server = client.singleplayerServer ?: return
		server.execute {
			val target = server.playerList.getPlayer(playerId) ?: return@execute
			AotvSimulation.teleport(target, destination)
			LOGGER.info("[AutoTest] moved the player to {} for the start", destination)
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
