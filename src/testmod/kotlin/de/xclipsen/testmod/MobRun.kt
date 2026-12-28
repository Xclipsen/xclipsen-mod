package de.xclipsen.testmod

import de.xclipsen.ircbridge.LocationTracker
import net.minecraft.client.Minecraft
import net.minecraft.client.player.LocalPlayer
import net.minecraft.world.phys.Vec3
import org.slf4j.LoggerFactory
import java.util.Locale

/** Whoever kills the mobs in a [MobRun]. */
internal interface MobBot {
	val isRunning: Boolean

	/** Null once it runs, else why it does not. */
	fun start(client: Minecraft): String?
	fun stop(reason: String)

	/** What it does, or why it stopped. */
	fun statusLine(): String

	/** What it is at, in a word or two: what a [MobRun] says it stood still for. */
	val doing: String get() = "?"

	/** Every client tick and every frame, for a bot the mod itself does not call. */
	fun tick(client: Minecraft) = Unit
	fun onFrame() = Unit
}

/**
 * An unattended run against the mobs of [MobSimulation] (`scripts/sim-autotest.sh` with `XCLIPSEN_SIM_SCENARIO=mobs`, docs/testing.md):
 * the island's player and mobs, then [BOT] until the time is up. A bot that stops is sent back to the start and started again, as the
 * player would. Everything `scripts/sim-mobs-report.py` counts is in the log. Client thread.
 */
internal object MobRun {
	private val LOGGER = LoggerFactory.getLogger("xclipsen_testmod/mobs")

	/** Who fights: the mod's Mob Killing, or with `XCLIPSEN_SIM_BOT=scripted` the simplest one there is, to compare. */
	private val BOT: MobBot = if (System.getenv("XCLIPSEN_SIM_BOT") == "scripted") ScriptedFighter else ModFighter

	/** `-Dxclipsen.autotest.scenario=mobs`. */
	val wanted = System.getProperty("xclipsen.autotest.scenario")?.trim()?.lowercase() == "mobs"
	private val SEED = System.getenv("XCLIPSEN_SIM_SEED")?.toLongOrNull() ?: 1L
	private val SPEED = System.getenv("XCLIPSEN_SIM_SPEED")?.toIntOrNull()
	private val KINDS = System.getenv("XCLIPSEN_SIM_MOBS").orEmpty()

	private const val SETTLE_TICKS = 60
	private const val MOBS_AFTER = 20
	private const val START_TICKS = 80
	private const val RESTART_TICKS = 100
	private const val MAX_RESTARTS = 5
	private const val STATUS_TICKS = 100
	/** A drop of more blocks than this is a fall. */
	private const val FALL = 3.0

	/** Feet that move fewer blocks in a tick stand (sneaking at Speed 100 is 0.06), and so many ticks of it are to be seen. */
	private const val STILL = 0.04
	private const val STILL_TICKS = 5

	private var ready = 0
	private var prepared = false
	private var ticks = 0
	private var restarts = 0
	private var stoppedAt = -1
	/** Highest place since the feet left the ground, and where they were in the tick before. */
	private var top = Double.NaN
	private var last = Vec3.ZERO

	/** Ticks the feet stand by now, what the bot was at in them, and all such ticks of the run. */
	private var still = 0
	private val stillFor = HashMap<String, Int>()
	private var stillTotal = 0

	/** From the first start of the bot to the end of the run. */
	var isRunning = false
		private set
	/** From the bot's start until the client closes, as [TravelTrips.drawsNothing]. */
	val drawsNothing: Boolean get() = ticks > 0 && !AutoTest.RENDER_WORLD

	/** The mobs of this run: those asked for, or all of the [island] but the Shy, whose shield takes looking away from it. */
	fun kinds(island: String): List<MobKind> = MobKind.select(island, KINDS).filter { it != MobKind.SHY || KINDS.isNotBlank() }

	/** Instead of each frame, or before it. */
	fun onFrame() {
		if (ticks == 0) return
		if (SimClock.running) SimClock.frame(Minecraft.getInstance()) else if (drawsNothing) Thread.sleep(TravelTrips.FRAME_MS)
		if (isRunning) BOT.onFrame()
	}

	/** True once the run is over. */
	fun tick(client: Minecraft, total: Int): Boolean {
		SimClock.install()
		val player = client.player
		val island = TestWorld.world?.travel
		if (player == null || client.level == null || island == null || LocationTracker.currentIsland.name != island.type) {
			ready = 0
			return false
		}
		ready++
		if (!prepared) {
			if (ready < SETTLE_TICKS) return false
			prepared = true
			ready = 0
			applySettings(player, island.name)
			return false
		}
		if (!isRunning) {
			// The server has taken the commands by then.
			if (ready == MOBS_AFTER) startMobs(client, player, island.name)
			if (ready < START_TICKS || !player.onGround()) return false
			isRunning = true
			TickTimes.records = true
			SimClock.begin()
			last = player.position()
			log("START island=${island.name} seed=$SEED: ${BOT.start(client) ?: "ok"}")
		}
		ticks++
		watchStill(player)
		watchFall(player)
		BOT.tick(client)
		if (ticks % STATUS_TICKS == 0) {
			log("STATUS ${text(player.position())} ${BOT.statusLine()}")
			AutoTest.screenshot(client)
		}
		if (ticks < total && keepsGoing(client)) return false
		TickTimes.records = false
		endStill()
		log("STOOD $stillTotal")
		if (BOT.isRunning) BOT.stop("the run is over")
		log("PERF ${TickTimes.line()}")
		log("FINISHED ticks=$ticks restarts=$restarts")
		SimClock.end()
		isRunning = false
		return true
	}

	private fun applySettings(player: LocalPlayer, island: String) {
		val send = player.connection::sendCommand
		send("hlt preset ${if (island == "rift") "rift" else "p1"}")
		SPEED?.let { send("hlt set speed $it") }
		AutoTest.SETTINGS.forEach { (key, value) -> send("hlt set $key $value") }
	}

	private fun startMobs(client: Minecraft, player: LocalPlayer, island: String) {
		val server = client.singleplayerServer ?: return
		val id = player.uuid
		server.execute {
			val target = server.playerList.getPlayer(id) ?: return@execute
			MobSimulation.start(target, kinds(island), SEED, AutoTest.START_AT)?.let { LOGGER.error("[MobRun] {}", it) }
		}
	}

	/** Starts a stopped bot again after a while; false once it has stopped too often. */
	private fun keepsGoing(client: Minecraft): Boolean {
		if (BOT.isRunning) return true
		if (stoppedAt < 0) {
			stoppedAt = ticks
			log("STOP ${BOT.statusLine()}")
			if (restarts == MAX_RESTARTS) return false
			client.singleplayerServer?.let { server -> server.execute(MobSimulation::refresh) }
		}
		if (ticks - stoppedAt < RESTART_TICKS) return true
		stoppedAt = -1
		restarts++
		log("RESTART $restarts: ${BOT.start(client) ?: "ok"}")
		return true
	}

	/** Feet that stand between two teleports stand all the same: only their own steps end it. Before [watchFall], which moves [last] on. */
	private fun watchStill(player: LocalPlayer) {
		if (!BOT.isRunning) return endStill()
		val moved = player.position().subtract(last).horizontalDistance()
		if (moved >= STILL && moved < JUMP) return endStill()
		still++
		stillTotal++
		stillFor.merge(BOT.doing, 1, Int::plus)
	}

	private fun endStill() {
		if (still >= STILL_TICKS) log("STILL $still ${stillFor.maxBy { it.value }.key}")
		still = 0
		stillFor.clear()
	}

	private fun watchFall(player: LocalPlayer) {
		val at = player.position()
		// A warp or the way back to the start is no fall.
		if (at.distanceTo(last) > TELEPORT) top = at.y
		last = at
		if (!player.onGround() && !player.isInWater) {
			top = if (top.isNaN()) at.y else maxOf(top, at.y)
			return
		}
		if (top - at.y > FALL) log("FALL ${String.format(Locale.ROOT, "%.1f", top - at.y)} to ${text(at)}")
		top = at.y
	}

	private fun text(at: Vec3) = String.format(Locale.ROOT, "%.1f,%.1f,%.1f", at.x, at.y, at.z)

	private fun log(text: String) = LOGGER.info("[MobRun t={}] {}", ticks, text)

	private const val TELEPORT = 6.0

	/** More blocks in a tick than feet run, also at Speed 500. */
	private const val JUMP = 2.0
}
