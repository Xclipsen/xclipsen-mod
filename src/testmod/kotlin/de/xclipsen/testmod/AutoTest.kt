package de.xclipsen.testmod

import de.xclipsen.ircbridge.autominer.AutoMinerBot
import de.xclipsen.ircbridge.autominer.AutoMinerDriver
import de.xclipsen.ircbridge.autominer.AutoMinerOptions
import de.xclipsen.ircbridge.autominer.CommissionMacro
import de.xclipsen.ircbridge.autominer.CommissionMacroOptions
import de.xclipsen.ircbridge.autominer.RouteMiner
import de.xclipsen.ircbridge.autominer.RouteMinerOptions
import com.mojang.authlib.GameProfile
import de.xclipsen.ircbridge.CommissionTracker
import de.xclipsen.ircbridge.HotbarSwapGuard
import de.xclipsen.ircbridge.HypixelOres
import de.xclipsen.ircbridge.IslandType
import de.xclipsen.ircbridge.LocationTracker
import de.xclipsen.ircbridge.XclipsenIrcBridgeClient
import de.xclipsen.ircbridge.divan.DivanTreasureFeature
import de.xclipsen.ircbridge.divan.DivanTreasureMacro
import de.xclipsen.ircbridge.hideonleaf.HideonleafBot
import de.xclipsen.ircbridge.hideonleaf.HideonleafMacroOptions
import de.xclipsen.ircbridge.hideonleaf.HideonleafRunStats
import de.xclipsen.ircbridge.automation.safety.BotStopCause
import net.fabricmc.fabric.api.client.command.v2.ClientCommands
import net.minecraft.client.Minecraft
import net.minecraft.client.Screenshot
import net.minecraft.client.gui.screens.LevelLoadingScreen
import net.minecraft.client.gui.screens.PauseScreen
import net.minecraft.client.gui.screens.inventory.InventoryScreen
import net.minecraft.client.player.RemotePlayer
import net.minecraft.world.entity.Entity
import net.minecraft.core.BlockPos
import net.minecraft.world.level.block.Blocks
import net.minecraft.world.level.block.state.BlockState
import net.minecraft.world.phys.Vec3
import org.slf4j.LoggerFactory

/**
 * Unattended bot run for `./gradlew runTestmodAuto`: once the Galatea test world is loaded it gives the kit, starts
 * the Hideonleaf bot, takes a screenshot every [SCREENSHOT_INTERVAL_TICKS] ([RENDER_WORLD]) and closes the game after the
 * configured number of seconds (`-Dxclipsen.autotest=<seconds>`). Everything else is read from latest.log afterwards.
 *
 * `-Dxclipsen.autotest.scenario=mining` runs the Dwarven Mines mining scenario instead ([tickMining]): the same
 * latency, start position, screenshots and shutdown, with the Auto Miner (`/xclipsen miner start`, once it exists) or
 * the [ScriptedMiner]. `-Dxclipsen.autotest.scenario=travel` runs the fixed trips of the island ([TravelTrips]),
 * `=divan` the Divan Treasure Macro in the Crystal Hollows ([tickDivan]), `=mobs` a bot that kills mobs ([MobRun]), `=fairysouls` the
 * Fairy Souls of an island ([SoulRun]).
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

	/**
	 * `-Dxclipsen.autotest.renderWorld=true` draws the world as a normal client does and takes the screenshots; by default a
	 * run draws none ([de.xclipsen.testmod.mixin.GameRendererSkipLevelMixin]), so software rendering reaches real frame rates.
	 */
	val RENDER_WORLD = System.getProperty("xclipsen.autotest.renderWorld")?.toBooleanStrictOrNull() ?: false

	/** Per frame. The level loading screen waits for the first drawn chunk, so the world is drawn until it has closed. */
	val skipsWorldRendering: Boolean
		get() = enabled && !RENDER_WORLD && readyTicks > 0 && Minecraft.getInstance().gui.screen() !is LevelLoadingScreen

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
			if (++closeTicks >= CLOSE_DELAY_TICKS) {
				SimVideo.close()
				client.stop()
			}
			return
		}
		if (MINING) {
			tickMining(client, total)
			return
		}
		if (TRAVEL) {
			tickTravel(client, total)
			return
		}
		if (DIVAN) {
			tickDivan(client, total)
			return
		}
		if (MobRun.wanted) {
			readyTicks = if (client.level == null) 0 else readyTicks + 1
			finished = MobRun.tick(client, total)
			return
		}
		if (SoulRun.wanted) {
			readyTicks = if (client.level == null) 0 else readyTicks + 1
			finished = SoulRun.tick(client, total)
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
	internal val LATENCY_TICKS = System.getProperty("xclipsen.autotest.latency")?.toIntOrNull()?.coerceIn(0, 40) ?: 3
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
	val START_AT: Vec3? = System.getProperty("xclipsen.autotest.startAt")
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

	enum class MinerMode { AUTO, MACRO, COMMISSION, ROUTE, SCRIPTED, NONE }

	/**
	 * `-Dxclipsen.autotest.miner=auto|macro|commission|route|scripted|none`: who mines. auto takes the Auto Miner when its
	 * command `/xclipsen miner start` exists and the [ScriptedMiner] otherwise; commission runs the Commission Macro, route
	 * the Route Miner; none only stands there (manual checks).
	 */
	private val MINER_REQUEST: MinerMode = System.getProperty("xclipsen.autotest.miner")?.trim()?.uppercase()
		?.let { name -> MinerMode.entries.firstOrNull { it.name == name } } ?: MinerMode.AUTO
	private var miner = MinerMode.NONE

	private val SETTING_KEY = Regex("[A-Za-z]{1,40}")
	private val SETTING_VALUE = Regex("[A-Za-z0-9_.\\-]{1,20}")

	/** `-Dxclipsen.autotest.set=key=value,key=value`: sim settings for this run (`/hlt set`), reset to default at the end. */
	val SETTINGS: List<Pair<String, String>> = System.getProperty("xclipsen.autotest.set").orEmpty()
		.split(',').mapNotNull { entry ->
			val parts = entry.split('=', limit = 2).map { it.trim() }
			if (parts.size != 2 || !SETTING_KEY.matches(parts[0]) || !SETTING_VALUE.matches(parts[1])) null else parts[0] to parts[1]
		}

	/** `-Dxclipsen.autotest.gourmandAt=<seconds>` starts the Mithril Gourmand that many seconds into the run. */
	private val GOURMAND_AT_TICKS = System.getProperty("xclipsen.autotest.gourmandAt")?.toIntOrNull()?.takeIf { it >= 0 }?.times(20)

	private val MINER_FIELD_PREFIXES = listOf("autoMiner", "commissionMacro", "routeMiner", "autoFairySouls")

	/**
	 * `-Dxclipsen.autotest.minerConfig=autoMinerMode=fastest,routeMinerOres=umber+ruby` sets config fields of the Auto Miner,
	 * the Commission Macro, the Route Miner and Auto Fairy Souls (`autoMiner*`, `commissionMacro*`, `routeMiner*` and `autoFairySouls*` only: booleans, numbers,
	 * strings, lists with `+`) for this run; nothing is saved.
	 */
	private val MINER_CONFIG: List<Pair<String, String>> = System.getProperty("xclipsen.autotest.minerConfig").orEmpty()
		.split(',').mapNotNull { entry ->
			val parts = entry.split('=', limit = 2).map(String::trim)
			if (parts.size == 2 && MINER_FIELD_PREFIXES.any(parts[0]::startsWith)) parts[0] to parts[1] else null
		}

	internal fun applyMinerConfig(config: de.xclipsen.ircbridge.BridgeConfig) {
		for ((name, value) in MINER_CONFIG) {
			val field = runCatching { config.javaClass.getDeclaredField(name) }.getOrNull()
			if (field == null) {
				LOGGER.warn("[AutoTest] unknown miner field {}", name)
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
				MutableSet::class.java -> value.split('+').filterTo(LinkedHashSet(), String::isNotEmpty)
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

	/** `-Dxclipsen.autotest.inventoryAt=<seconds>` opens the inventory that many seconds into the run: the miner has to stop. */
	private val INVENTORY_AT_TICKS = System.getProperty("xclipsen.autotest.inventoryAt")?.toIntOrNull()?.takeIf { it >= 0 }?.times(20)

	/**
	 * `-Dxclipsen.autotest.commissions=true` (or `glacite` for the Glacite Tunnels set) shows the sim's fake commissions
	 * ([SimCommissions]) before the miner starts, for the Commission Macro; the start waits until the
	 * mod's tracker has read them.
	 */
	private val COMMISSIONS_SET = System.getProperty("xclipsen.autotest.commissions")?.trim()?.lowercase()
		?.takeIf { it == "true" || it == SimCommissions.GLACITE || it == SimCommissions.PERIDOT }
	private val COMMISSIONS = COMMISSIONS_SET != null
	private const val COMMISSIONS_WAIT_TICKS = 100
	/**
	 * A slow client can see the [START_AT] teleport late, or fall through chunks it has not loaded yet until the server
	 * puts it back; the miner waits up to this long until the player has stood there [MOVE_SETTLE_TICKS] ticks (else its
	 * teleport failsafe trips).
	 */
	private const val START_AT_WAIT_TICKS = 600
	private const val START_AT_REACHED = 2.0
	private var standingAtStartTicks = 0

	private val WALK_KEYS = setOf("forward", "back", "left", "right", "jump", "sneak", "sprint", "stop")

	/**
	 * `-Dxclipsen.autotest.walk=forward:20,stop:40,left+sneak:20,...` walks the player while the miner runs (the Auto
	 * Miner lets the player move): steps of held movement keys ([WALK_KEYS]; stop holds none) with their ticks, repeated
	 * over the whole run. Forward and the sides follow the camera, which the miner turns.
	 */
	private val WALK: List<Pair<Set<String>, Int>> = System.getProperty("xclipsen.autotest.walk").orEmpty()
		.split(',').mapNotNull { step ->
			val parts = step.split(':').map(String::trim)
			val ticks = parts.getOrNull(1)?.toIntOrNull()?.coerceIn(1, 1200) ?: return@mapNotNull null
			val keys = parts[0].lowercase().split('+').filterTo(HashSet()) { it in WALK_KEYS }
			if (keys.isEmpty()) null else keys to ticks
		}
	private val WALK_CYCLE_TICKS = WALK.sumOf { it.second }
	private var walkKeys: Set<String> = emptySet()

	/**
	 * `-Dxclipsen.autotest.dummy=x,y,z;x,y,z` puts a dummy player (a RemotePlayer only this client sees, feet at the
	 * position) at the first position as the miner starts and moves it to the next one every [DUMMY_MOVE_TICKS]: another
	 * player in the Auto Miner's lines of sight.
	 */
	private val DUMMY_AT: List<Vec3> = positions("xclipsen.autotest.dummy")
	private const val DUMMY_MOVE_TICKS = 300
	private const val DUMMY_ENTITY_ID = -424_242
	private val DUMMY_UUID = java.util.UUID.nameUUIDFromBytes("xclipsen-testmod-dummy-player".toByteArray())
	private var dummy: RemotePlayer? = null

	/**
	 * `-Dxclipsen.autotest.mined=x,y,z;x,y,z`: spots (feet) other players emptied before the start. The ore around them is
	 * bedrock for the whole run.
	 */
	private val MINED: List<Vec3> = positions("xclipsen.autotest.mined")
	private const val MINED_RADIUS = 6

	private fun positions(property: String): List<Vec3> = System.getProperty(property).orEmpty().split(';').mapNotNull { entry ->
		entry.split(',').mapNotNull { it.trim().toDoubleOrNull() }.takeIf { it.size == 3 }?.let { Vec3(it[0], it[1], it[2]) }
	}

	private fun emptySpots(client: Minecraft) {
		val server = client.singleplayerServer ?: return
		if (MINED.isNotEmpty()) server.execute {
			val level = server.playerList.players.firstOrNull()?.level() ?: return@execute
			var blocks = 0
			for (spot in MINED.map(BlockPos::containing)) {
				for (pos in BlockPos.betweenClosed(spot.offset(-MINED_RADIUS, -MINED_RADIUS, -MINED_RADIUS), spot.offset(MINED_RADIUS, MINED_RADIUS, MINED_RADIUS))) {
					if (HypixelOres.family(level.getBlockState(pos).block, IslandType.DWARVEN_MINES, true) == null) continue
					level.setBlockAndUpdate(pos, Blocks.BEDROCK.defaultBlockState())
					blocks++
				}
			}
			LOGGER.info("[AutoTest] {} spots emptied, {} blocks", MINED.size, blocks)
		}
	}

	private fun tickDummy(client: Minecraft) {
		if (DUMMY_AT.isEmpty() || miner == MinerMode.NONE || runTicks % DUMMY_MOVE_TICKS != 1) return
		val level = client.level ?: return
		val pos = DUMMY_AT[(runTicks / DUMMY_MOVE_TICKS) % DUMMY_AT.size]
		val entity = dummy?.takeIf { it.level() === level && !it.isRemoved } ?: RemotePlayer(level, GameProfile(DUMMY_UUID, "SimDummy")).also {
			it.id = DUMMY_ENTITY_ID
			level.addEntity(it)
			dummy = it
		}
		entity.snapTo(pos.x, pos.y, pos.z)
		entity.setOldPosAndRot()
		LOGGER.info("[AutoTest t={}] dummy player at ({},{},{}) box {} tick={}", runTicks, pos.x, pos.y, pos.z, entity.boundingBox, HotbarSwapGuard.currentTick())
	}

	private fun removeDummy(client: Minecraft) {
		if (dummy == null) return
		client.level?.removeEntity(DUMMY_ENTITY_ID, Entity.RemovalReason.DISCARDED)
		dummy = null
	}

	private fun tickWalk(client: Minecraft) {
		if (WALK_CYCLE_TICKS == 0 || miner == MinerMode.NONE) return
		var at = (runTicks - 1) % WALK_CYCLE_TICKS
		for ((keys, ticks) in WALK) {
			if (at < ticks) return setWalk(client, keys)
			at -= ticks
		}
	}

	private fun setWalk(client: Minecraft, keys: Set<String>) {
		if (keys == walkKeys) return
		walkKeys = keys
		val options = client.options
		options.keyUp.setDown("forward" in keys)
		options.keyDown.setDown("back" in keys)
		options.keyLeft.setDown("left" in keys)
		options.keyRight.setDown("right" in keys)
		options.keyJump.setDown("jump" in keys)
		options.keyShift.setDown("sneak" in keys)
		options.keySprint.setDown("sprint" in keys)
		LOGGER.info("[AutoTest t={}] walk {}", runTicks, keys.sorted().joinToString("+").ifEmpty { "stop" })
	}

	/** Headless runs never grab the mouse, and vanilla only digs with it grabbed ([de.xclipsen.testmod.mixin.MouseHandlerGrabMixin]). */
	val forcesMouseGrab: Boolean get() = (MINING || TRAVEL || DIVAN) && enabled && started && !finished || MobRun.isRunning || SoulRun.isRunning

	// ── Travel scenario ─────────────────────────────────────────────────

	/** `-Dxclipsen.autotest.scenario=travel`: the fixed trips; the run ends with the last one. */
	private val TRAVEL = System.getProperty("xclipsen.autotest.scenario")?.trim()?.lowercase() == "travel"

	/** When the trips began, [System.nanoTime]. */
	private var travelSince = 0L

	private fun tickTravel(client: Minecraft, total: Int) {
		SimClock.install()
		val island = TestWorld.world?.travel
		if (client.player == null || client.level == null || island == null || LocationTracker.currentIsland.name != island.type) {
			readyTicks = 0
			return
		}
		readyTicks++
		if (!started) {
			if (readyTicks < SETTLE_TICKS && !SimVideo.enabled) return
			started = true
			travelSince = System.nanoTime()
			// Recorded trips to draw instead of trips to walk.
			if (!SimVideo.start(client)) if (TravelCourse.enabled) TravelCourse.start(island) else TravelTrips.start(island)
		}
		runTicks++
		if (TravelCourse.enabled) TravelCourse.tick(client) else TravelTrips.tick(client)
		val over = TravelTrips.finished || TravelCourse.finished || SimVideo.finished
		// On the wall clock: the trips' ticks are much shorter ([SimClock]).
		if (!over && (SimVideo.enabled || System.nanoTime() - travelSince < total * 50_000_000L)) return
		finished = true
		LOGGER.info("[AutoTest t={}] {}; closing the game", runTicks, if (over) "every trip is over" else "time is up")
	}

	// ── Divan scenario ──────────────────────────────────────────────────

	/** `-Dxclipsen.autotest.scenario=divan`: the Divan Treasure Macro until it stops, the Keepers served, on la's body ([SimDivan]). */
	private val DIVAN = System.getProperty("xclipsen.autotest.scenario")?.trim()?.lowercase() == "divan"
	private const val MARKER_WAIT_TICKS = 1200
	private val DIVAN_SEED = System.getenv("XCLIPSEN_SIM_SEED")?.toLongOrNull() ?: 1L

	private fun tickDivan(client: Minecraft, total: Int) {
		val player = client.player
		if (player == null || client.level == null || LocationTracker.currentIsland != IslandType.CRYSTAL_HOLLOWS) {
			readyTicks = 0
			return
		}
		readyTicks++
		if (!kitGiven) {
			if (readyTicks < SETTLE_TICKS) return
			kitGiven = true
			player.connection.sendCommand("hlt preset p1")
			SETTINGS.forEach { (key, value) -> player.connection.sendCommand("hlt set $key $value") }
			client.singleplayerServer?.let { server -> server.execute { server.playerList.getPlayer(player.uuid)?.let { SimDivan.start(server, it, DIVAN_SEED) } } }
			START_AT?.let { teleport(client, player.uuid, it) }
			XclipsenIrcBridgeClient.instance?.config()?.let { config ->
				config.chScannerModuleEnabled = true
				config.divanMacroModuleEnabled = true
			}
			return
		}
		if (!started) {
			val ready = DivanTreasureFeature.markerPos != null && player.onGround()
			if (readyTicks < SETTLE_TICKS + KIT_TO_START_TICKS || !ready && readyTicks < MARKER_WAIT_TICKS) return
			started = true
			player.connection.sendCommand("xclipsen divan start")
		}
		runTicks++
		if (runTicks % 100 == 0) LOGGER.info("[AutoTest t={}] fps={} | {}", runTicks, client.fps, DivanTreasureMacro.statusLine())
		if (runTicks < KIT_TO_START_TICKS || DivanTreasureMacro.isRunning && runTicks < total) return
		finished = true
		LOGGER.info("[AutoTest t={}] RUN Divan Treasure Macro: {}", runTicks, DivanTreasureMacro.statusLine())
		if (DivanTreasureMacro.isRunning) DivanTreasureMacro.stop("auto test finished", BotStopCause.END)
	}

	/** The miner runs on game time ([SimClock]) from its start on; the client then draws nothing until it closes. */
	private var minesOnGameTime = false

	/** As [TravelTrips.drawsNothing]. */
	val minesUndrawn: Boolean get() = minesOnGameTime && !RENDER_WORLD

	/** Instead of each frame, or before it ([de.xclipsen.testmod.mixin.MinecraftRenderFrameMixin]). */
	fun onMiningFrame() {
		if (!minesOnGameTime) return
		if (SimClock.running) SimClock.frame(Minecraft.getInstance()) else Thread.sleep(TravelTrips.FRAME_MS)
		AutoMinerBot.onFrame()
	}

	private fun tickMining(client: Minecraft, total: Int) {
		SimClock.install()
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
			emptySpots(client)
			if (COMMISSIONS) player.connection.sendCommand("hlt mining commissions start" + if (COMMISSIONS_SET == "true") "" else " $COMMISSIONS_SET")
			START_AT?.let { teleport(client, player.uuid, it) }
			LOGGER.info("[AutoTest] mining run: settings {}, miner starts in {} ticks, run lasts {} s", SETTINGS, KIT_TO_START_TICKS, total / 20)
			return
		}
		if (!started) {
			if (readyTicks < SETTLE_TICKS + KIT_TO_START_TICKS) return
			if (COMMISSIONS && !CommissionTracker.widgetSeen && readyTicks < SETTLE_TICKS + KIT_TO_START_TICKS + COMMISSIONS_WAIT_TICKS) return
			val startAt = START_AT
			standingAtStartTicks = if (startAt != null && player.onGround() && player.position().distanceTo(startAt) <= START_AT_REACHED) standingAtStartTicks + 1 else 0
			if (startAt != null && standingAtStartTicks < MOVE_SETTLE_TICKS) {
				if (readyTicks < SETTLE_TICKS + KIT_TO_START_TICKS + START_AT_WAIT_TICKS) return
				LOGGER.warn("[AutoTest] the player is not at the start {} after {} ticks; starting anyway", startAt, START_AT_WAIT_TICKS)
			}
			started = true
			player.connection.sendCommand("hlt mining stats reset")
			startMiner(client)
			SimClock.begin()
			minesOnGameTime = SimClock.running
		}

		runTicks++
		if (runTicks == GOURMAND_AT_TICKS) player.connection.sendCommand("hlt mining gourmand start")
		if (runTicks == PORTAL_AT_TICKS) player.connection.sendCommand("hlt mining portal")
		if (runTicks == INVENTORY_AT_TICKS) client.gui.setScreen(InventoryScreen(player))
		if (INVENTORY_AT_TICKS != null && runTicks - INVENTORY_AT_TICKS in 0..5) {
			LOGGER.info("[AutoTest t={}] inventory open={}: sneak={} keys={}", runTicks, client.gui.screen() is InventoryScreen, client.options.keyShift.isDown, listOf(client.options.keyUp, client.options.keyDown, client.options.keyLeft, client.options.keyRight, client.options.keyAttack).map { it.isDown })
		}
		if (miner == MinerMode.SCRIPTED) ScriptedMiner.tick(client)
		if (!finished) {
			tickWalk(client)
			tickDummy(client)
		}
		if (runTicks % SCREENSHOT_INTERVAL_TICKS == 0) screenshot(client)
		if (runTicks % 100 == 0) {
			val status = when (miner) {
				MinerMode.SCRIPTED -> ScriptedMiner.statusLine()
				MinerMode.MACRO -> AutoMinerBot.statusLine(AutoMinerDriver)
				MinerMode.COMMISSION -> AutoMinerBot.statusLine(CommissionMacro)
				MinerMode.ROUTE -> AutoMinerBot.statusLine(RouteMiner)
				else -> ""
			}
			LOGGER.info("[AutoTest t={}] miner {} fps={} | {}", runTicks, miner, client.fps, status)
		}
		if (runTicks >= total) {
			finished = true
			LOGGER.info("[AutoTest t={}] time is up; stopping the miner and closing the game", runTicks)
			when (miner) {
				MinerMode.MACRO -> {
					LOGGER.info("[AutoTest] RUN Auto Miner: {}", AutoMinerBot.statusLine(AutoMinerDriver))
					player.connection.sendCommand("xclipsen miner stop")
				}
				MinerMode.COMMISSION -> {
					LOGGER.info("[AutoTest] RUN Commission Macro: {}", AutoMinerBot.statusLine(CommissionMacro))
					player.connection.sendCommand("xclipsen commissionmacro stop")
				}
				MinerMode.ROUTE -> {
					LOGGER.info("[AutoTest] RUN Route Miner: {}", AutoMinerBot.statusLine(RouteMiner))
					player.connection.sendCommand("xclipsen routeminer stop")
				}
				MinerMode.SCRIPTED -> ScriptedMiner.stop(client)
				else -> Unit
			}
			client.options.keyAttack.setDown(false)
			setWalk(client, emptySet())
			removeDummy(client)
			if (miner == MinerMode.SCRIPTED) ScriptedMiner.summaryLines().forEach { LOGGER.info("[AutoTest] RUN {}", it) }
			// The server's statistics: blocks, powder, idle time and the break times it measured.
			client.singleplayerServer?.let { server -> server.execute { MiningSimulation.logSummary(server, "auto test end") } }
			player.connection.sendCommand("hlt set inputLatency default")
			player.connection.sendCommand("hlt set inputJitter default")
			SETTINGS.forEach { (key, _) -> player.connection.sendCommand("hlt set $key default") }
			screenshot(client)
			SimClock.end()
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
			MinerMode.COMMISSION -> {
				XclipsenIrcBridgeClient.instance?.config()?.let { config ->
					if (!config.commissionMacroModuleEnabled) {
						config.commissionMacroModuleEnabled = true
						LOGGER.info("[AutoTest] enabled the Commission Macro module for this run")
					}
					applyMinerConfig(config)
					CommissionMacroOptions.apply(config)
				}
				client.player?.connection?.sendCommand("xclipsen commissionmacro start")
			}
			MinerMode.ROUTE -> {
				XclipsenIrcBridgeClient.instance?.config()?.let { config ->
					if (!config.routeMinerModuleEnabled) {
						config.routeMinerModuleEnabled = true
						LOGGER.info("[AutoTest] enabled the Route Miner module for this run")
					}
					applyMinerConfig(config)
					RouteMinerOptions.apply(config)
				}
				client.player?.connection?.sendCommand("xclipsen routeminer start")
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

	fun screenshot(client: Minecraft) {
		if (!RENDER_WORLD) return
		try {
			// Saved with a timestamp under run/screenshots; the log line ties it to the run tick.
			Screenshot.grab(client, true)
			LOGGER.info("[AutoTest t={}] screenshot taken", runTicks)
		} catch (exception: RuntimeException) {
			LOGGER.warn("[AutoTest t={}] screenshot failed", runTicks, exception)
		}
	}
}
