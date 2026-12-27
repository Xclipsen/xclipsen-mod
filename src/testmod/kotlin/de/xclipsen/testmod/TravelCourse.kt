package de.xclipsen.testmod

import de.xclipsen.ircbridge.XclipsenIrcBridgeClient
import de.xclipsen.ircbridge.debug.PathGoto
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.screens.ChatScreen
import net.minecraft.world.phys.Vec3
import org.slf4j.LoggerFactory

/**
 * `/xclipsen dev path course` in the travel world, as the player types it (`XCLIPSEN_TRIP_COURSE=quick` or `full` for
 * scripts/sim-travel.sh): one course from the start of every chosen trip of the island, each in a lobby of its own. `goto` types
 * `/xclipsen dev path goto` with the trip's goal instead; `stop` ends a course from the first start in every way a player has
 * ([endings]) and asks for another one in the same lobby. It runs on the wall clock; what it measured is in the log's `COURSE`
 * lines, what the command said in its `[Path]` ones. Client thread only.
 */
object TravelCourse {
	private val LOGGER = LoggerFactory.getLogger("xclipsen_testmod/trips")
	private const val STAND_TICKS = 60
	private const val SETTLE_LIMIT = 600
	private const val START_REACHED = 2.0
	/** Under way with the first stages: a course stopped before one leaves the lobby free. */
	private const val STOP_TICKS = 300
	private const val ASK_TICKS = 20

	private val endings = listOf<Pair<String, (Minecraft) -> Unit>>(
		"the command" to { it.player?.connection?.sendCommand("xclipsen dev path course stop") },
		"the W key" to { it.options.keyUp.setDown(true) },
		"the chat" to { it.gui.setScreen(ChatScreen("", false)) },
	)

	private val wanted = System.getenv("XCLIPSEN_TRIP_COURSE")?.trim().orEmpty()
	private var starts: List<TravelTrip> = emptyList()
	private var index = 0
	private var ticks = 0
	private var standing = 0
	private var began = false
	/** Ticks since the course began, and since it was over ([endings]). */
	private var runs = 0
	private var over = 0

	val enabled: Boolean get() = wanted.isNotEmpty()

	/** Every course is over: the run may end early. */
	var finished = false
		private set

	fun start(island: TravelIsland) {
		starts = TripList.select(island.trips, System.getenv("XCLIPSEN_TRIP_TRIPS").orEmpty().split(',', ' ').filter(String::isNotEmpty)).distinctBy { it.start }
		if (wanted == "stop") starts = endings.map { starts.first() }
		XclipsenIrcBridgeClient.instance?.config()?.devModeEnabled = true
		finished = starts.isEmpty()
	}

	fun tick(client: Minecraft) {
		if (finished) return
		val player = client.player ?: return
		val start = Vec3.atBottomCenterOf(starts[index].start)
		if (ticks++ == 0) {
			standing = 0
			began = false
			runs = 0
			over = 0
			val server = client.singleplayerServer ?: return
			server.execute {
				val target = server.playerList.getPlayer(player.uuid) ?: return@execute
				SimSettings.applyPreset(checkNotNull(SimSettings.preset("p1")))
				SimSettings.applyLive(server)
				SkyblockItems.giveKit(target)
				TravelSimulation.serverName = "course$index"
				AotvSimulation.teleport(target, start)
			}
			return
		}
		if (!began) {
			standing = if (player.onGround() && player.position().distanceTo(start) < START_REACHED) standing + 1 else 0
			if (standing < STAND_TICKS && ticks < SETTLE_LIMIT) return
			LOGGER.info("[Trips] COURSE {} from {}", starts[index].id, starts[index].start.toShortString())
			player.connection.sendCommand(
				when (wanted) {
					"goto" -> starts[index].goal.let { "xclipsen dev path goto ${it.x} ${it.y} ${it.z}" }
					"full" -> "xclipsen dev path course full"
					else -> "xclipsen dev path course"
				},
			)
			began = true
		} else if (wanted == "stop" && over < ASK_TICKS) {
			stop(client)
		} else if (!PathGoto.isRunning) {
			ticks = 0
			if (++index == starts.size) finished = true
		}
	}

	private fun stop(client: Minecraft) {
		val (name, end) = endings[index]
		if (PathGoto.isRunning && over == 0) {
			if (++runs == STOP_TICKS) end(client)
			if (runs == STOP_TICKS + ASK_TICKS) LOGGER.info("[Trips] COURSE goes on after {}", name)
		} else if (over++ == 0) {
			LOGGER.info("[Trips] COURSE over {} ticks after {}", runs - STOP_TICKS, name)
			client.options.keyUp.setDown(false)
			client.gui.setScreen(null)
			client.player?.connection?.sendCommand("xclipsen dev path course")
		} else if (over == ASK_TICKS) {
			LOGGER.info("[Trips] COURSE in the same lobby again: {}", if (PathGoto.isRunning) "it runs" else "refused")
		}
	}
}
