package de.xclipsen.testmod

import de.xclipsen.ircbridge.XclipsenIrcBridgeClient
import de.xclipsen.ircbridge.debug.PathGoto
import net.minecraft.client.Minecraft
import net.minecraft.world.phys.Vec3
import org.slf4j.LoggerFactory

/**
 * `/xclipsen dev path course` in the travel world, as the player types it (`XCLIPSEN_TRIP_COURSE=quick` or `full` for
 * scripts/sim-travel.sh): one course from the start of every chosen trip of the island, each in a lobby of its own. It runs on
 * the wall clock; what it measured is in the log's `COURSE` lines. Client thread only.
 */
object TravelCourse {
	private val LOGGER = LoggerFactory.getLogger("xclipsen_testmod/trips")
	private const val STAND_TICKS = 60
	private const val SETTLE_LIMIT = 600
	private const val START_REACHED = 2.0

	private val wanted = System.getenv("XCLIPSEN_TRIP_COURSE")?.trim().orEmpty()
	private var starts: List<TravelTrip> = emptyList()
	private var index = 0
	private var ticks = 0
	private var standing = 0
	private var began = false

	val enabled: Boolean get() = wanted.isNotEmpty()

	/** Every course is over: the run may end early. */
	var finished = false
		private set

	fun start(island: TravelIsland) {
		starts = TripList.select(island.trips, System.getenv("XCLIPSEN_TRIP_TRIPS").orEmpty().split(',', ' ').filter(String::isNotEmpty)).distinctBy { it.start }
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
			player.connection.sendCommand("xclipsen dev path course" + if (wanted == "full") " full" else "")
			began = true
		} else if (!PathGoto.isRunning) {
			ticks = 0
			if (++index == starts.size) finished = true
		}
	}
}
