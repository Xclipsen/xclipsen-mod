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
 * `/xclipsen dev path goto` with the trip's goal instead. `stop` ends each in every way a player has ([endings]): a course, after
 * which it asks for another one in the same lobby, or for a trip to a fishing stand the `goto` that stands there. It runs on the
 * wall clock; what it measured is in the log's `COURSE` lines, what the command said in its `[Path]` ones. Client thread only.
 */
object TravelCourse {
	private val LOGGER = LoggerFactory.getLogger("xclipsen_testmod/trips")
	private const val STAND_TICKS = 60
	private const val SETTLE_LIMIT = 600
	private const val START_REACHED = 2.0
	/** Under way with the first stages (a course stopped before one leaves the lobby free), and on the ground under water. */
	private const val STOP_TICKS = 300
	/** What becomes of the body once it is over is looked at so much later. */
	private const val AFTER_TICKS = 100

	private val endings = listOf<Pair<String, (Minecraft) -> Unit>>(
		"the command" to { it.player?.connection?.sendCommand("xclipsen dev path course stop") },
		"the W key" to { it.options.keyUp.setDown(true) },
		"the chat" to { it.gui.setScreen(ChatScreen("", false)) },
	)

	private val wanted = System.getenv("XCLIPSEN_TRIP_COURSE")?.trim().orEmpty()
	private val stops = wanted == "stop"
	private var starts: List<TravelTrip> = emptyList()
	private var index = 0
	private var ticks = 0
	private var standing = 0
	private var began = false
	/** Ticks since it began, and since it was over. */
	private var runs = 0
	private var over = 0

	val enabled: Boolean get() = wanted.isNotEmpty()

	/** Every course is over: the run may end early. */
	var finished = false
		private set

	fun start(island: TravelIsland) {
		starts = TripList.select(island.trips, System.getenv("XCLIPSEN_TRIP_TRIPS").orEmpty().split(',', ' ').filter(String::isNotEmpty)).distinctBy { it.start }
		if (stops) starts = starts.flatMap { trip -> endings.map { trip } }
		XclipsenIrcBridgeClient.instance?.config()?.devModeEnabled = true
		finished = starts.isEmpty()
	}

	fun tick(client: Minecraft) {
		if (finished) return
		val player = client.player ?: return
		val trip = starts[index]
		val start = Vec3.atBottomCenterOf(trip.start)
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
		val goes = wanted == "goto" || stops && trip.stand != null
		val (name, end) = endings[index % endings.size]
		if (!began) {
			standing = if (player.onGround() && player.position().distanceTo(start) < START_REACHED) standing + 1 else 0
			if (standing < STAND_TICKS && ticks < SETTLE_LIMIT) return
			LOGGER.info("[Trips] COURSE {} from {}", trip.id, trip.start.toShortString())
			player.connection.sendCommand(
				"xclipsen dev path " + if (goes) "goto ${trip.goal.x} ${trip.goal.y} ${trip.goal.z}" else if (wanted == "full") "course full" else "course",
			)
			began = true
		} else if (PathGoto.isRunning && over == 0) {
			if (stops && ++runs == STOP_TICKS) end(client)
		} else if (over++ == 0) {
			if (!stops) return
			LOGGER.info("[Trips] COURSE over {} ticks after {}", runs - STOP_TICKS, name)
			client.options.keyUp.setDown(false)
			client.gui.setScreen(null)
			if (!goes) player.connection.sendCommand("xclipsen dev path course")
		} else if (over == AFTER_TICKS) {
			LOGGER.info(
				"[Trips] COURSE afterwards: {}, at {}, head {}, air {}", if (PathGoto.isRunning) "it runs again" else "nothing runs",
				player.position(), if (player.isUnderWater) "under water" else "out of the water", player.airSupply,
			)
			ticks = 0
			if (++index == starts.size) finished = true
		}
	}
}
