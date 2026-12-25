package de.xclipsen.testmod

import de.xclipsen.ircbridge.HotbarSwapGuard
import de.xclipsen.ircbridge.HypixelOres
import de.xclipsen.ircbridge.IslandType
import de.xclipsen.ircbridge.automation.AotvItems
import de.xclipsen.ircbridge.automation.AutomationInput
import de.xclipsen.ircbridge.automation.HumanRotation
import de.xclipsen.ircbridge.automation.travel.WalkKeys
import de.xclipsen.ircbridge.automation.travel.WarpGear
import de.xclipsen.ircbridge.autominer.walk.CommissionWalker
import net.minecraft.client.Minecraft
import net.minecraft.client.player.LocalPlayer
import net.minecraft.core.BlockPos
import net.minecraft.world.phys.Vec3
import org.slf4j.LoggerFactory
import java.util.Locale
import java.util.Properties
import kotlin.math.sqrt

/**
 * Travel measurements of the commission walker: with a `trips` line in `walker-sim.properties` (scripts/sim-walker.sh)
 * it puts the player at the start of each fixed trip, lets [CommissionWalker.walkTo] travel to its end with the kit's
 * AOTV (`gear`: all, transmission or none), and logs every tick (position, camera, keys, phase). The report script computes
 * trip ticks, standing before clicks, ticks between chained clicks, warp outcomes, falls and how straight the walk is, so
 * two versions of the walker compare on the same trips. Client thread only.
 */
object WalkerTrips {
	private val LOGGER = LoggerFactory.getLogger("xclipsen_testmod/trips")

	/** Ticks at the start of a trip for the chunks around it to load, and the longest a trip may take. */
	private const val SETTLE_TICKS = 50
	private const val TRIP_TICKS = 900
	private const val TELEPORT_WAIT_TICKS = 200
	private const val START_REACHED = 1.5
	private const val FRAME_MS = 15L

	private class Route(val from: BlockPos, val to: BlockPos)

	private enum class Step { TELEPORT, SETTLE, TRAVEL, DONE }

	private var routes: List<Route> = emptyList()
	private var gear = "all"
	private var walker: CommissionWalker? = null
	private var step = Step.DONE
	private var index = 0
	private var stepTicks = 0

	/** Starts the trips of [properties]; false when it lists none (then [WalkerSim] mines as usual). */
	fun start(properties: Properties): Boolean {
		routes = properties.getProperty("trips").orEmpty().split(';').mapNotNull { entry ->
			val cells = entry.split('>').map { point -> point.split(',').mapNotNull { it.trim().toIntOrNull() } }
			if (cells.size == 2 && cells.all { it.size == 3 }) Route(BlockPos(cells[0][0], cells[0][1], cells[0][2]), BlockPos(cells[1][0], cells[1][1], cells[1][2])) else null
		}
		if (routes.isEmpty()) return false
		gear = properties.getProperty("gear", "all").trim().lowercase(Locale.ROOT)
		val walker = CommissionWalker(::familyOf) { LOGGER.info("[Trips t={}] {}", HotbarSwapGuard.currentTick(), it) }
		walker.listener = { event -> LOGGER.info("[Trips t={}] EVENT {} {}", HotbarSwapGuard.currentTick(), event.kind, event.detail) }
		walker.warpGear = ::warpGear
		this.walker = walker
		AutomationInput.activate()
		AutomationInput.playerMovement = true
		index = 0
		setStep(Step.TELEPORT)
		LOGGER.info("[Trips] START trips={} gear={}", routes.size, gear)
		return true
	}

	val running: Boolean get() = step != Step.DONE

	/** Every trip is over: the run may end early. */
	var finished = false
		private set

	/** Instead of each frame ([de.xclipsen.testmod.mixin.MinecraftRenderFrameMixin]): the smooth camera at about 60 fps. */
	fun onFrame() {
		Thread.sleep(FRAME_MS)
		if (step != Step.TRAVEL) return
		val player = Minecraft.getInstance().player ?: return
		walker?.onFrame(player)
	}

	fun onEndTick(client: Minecraft) {
		if (!running) return
		val player = client.player ?: return
		val walker = walker ?: return
		stepTicks++
		val route = routes[index]
		when (step) {
			Step.TELEPORT -> {
				if (stepTicks == 1) teleport(client, player, route.from)
				if (atStart(player, route) && player.onGround() || stepTicks > TELEPORT_WAIT_TICKS) setStep(Step.SETTLE)
			}
			Step.SETTLE -> {
				if (stepTicks == 1) {
					walker.start(CommissionWalker.Settings(emptySet(), 1.0))
					walker.pause("settling")
					AutomationInput.selectHotbar(player, 0)
				}
				if (stepTicks < SETTLE_TICKS) return
				val began = walker.walkTo(client, route.to.asLong())
				LOGGER.info("[Trips t={}] TRIP {} begin {} -> {} started={} fps={}", HotbarSwapGuard.currentTick(), index + 1, short(route.from), short(route.to), began, client.fps)
				if (began) setStep(Step.TRAVEL) else end("not started")
			}
			Step.TRAVEL -> {
				walker.tick(client)
				trace(player, walker)
				walker.failure?.let { return end("failsafe: $it") }
				when {
					walker.phase == CommissionWalker.Phase.ARRIVED -> end("arrived")
					walker.trip?.outcome == "gave up" || walker.trip?.outcome == "stuck" -> end(walker.trip!!.outcome)
					stepTicks > TRIP_TICKS -> end("timeout")
				}
			}
			Step.DONE -> Unit
		}
	}

	private fun end(outcome: String) {
		val trip = walker?.trip
		LOGGER.info(
			"[Trips t={}] TRIP {} end {} ticks={} walked={} planned={} stalls={} replans={} falls={} offpaths={} warps={} transmissions={} warpFails={} fps={}",
			HotbarSwapGuard.currentTick(), index + 1, outcome, stepTicks, fmt(trip?.walked ?: 0.0), fmt(trip?.path?.length ?: 0.0), trip?.stalls, trip?.replans,
			trip?.falls, trip?.offPaths, trip?.warps, trip?.transmissions, trip?.warpFails, Minecraft.getInstance().fps,
		)
		walker?.stop()
		HumanRotation.clear()
		if (++index < routes.size) return setStep(Step.TELEPORT)
		AutomationInput.deactivate()
		setStep(Step.DONE)
		finished = true
		LOGGER.info("[Trips] FINISHED")
	}

	private fun trace(player: LocalPlayer, walker: CommissionWalker) {
		val keys = buildString {
			if (WalkKeys.forward) append('W')
			if (WalkKeys.left) append('A')
			if (WalkKeys.back) append('S')
			if (WalkKeys.right) append('D')
			if (WalkKeys.jump) append('J')
			if (player.isSprinting) append('R')
			if (AutomationInput.sneak) append('C')
		}
		LOGGER.info(
			"[Trips t={}] TICK {} {} {} {} {} {} {} {} slot={} ground={} fall={} click={}",
			HotbarSwapGuard.currentTick(), index + 1, fmt(player.x), fmt(player.y), fmt(player.z), fmt(player.yRot.toDouble()), fmt(player.xRot.toDouble()),
			keys.ifEmpty { "-" }, walker.phase, player.inventory.selectedSlot, if (player.onGround()) 1 else 0, fmt(player.fallDistance), walker.lastWarpClickTick,
		)
	}

	private fun warpGear(): WarpGear? {
		if (gear == "none") return null
		val aotv = Minecraft.getInstance().player?.let(AotvItems::findAotv) ?: return null
		val etherwarp = gear == "all" && aotv.etherwarp
		return WarpGear(if (etherwarp) aotv.slot else -1, aotv.etherwarpRange, aotv.slot, aotv.transmissionRange)
	}

	private fun atStart(player: LocalPlayer, route: Route): Boolean {
		val dx = route.from.x + 0.5 - player.x
		val dy = route.from.y - player.y
		val dz = route.from.z + 0.5 - player.z
		return sqrt(dx * dx + dy * dy + dz * dz) < START_REACHED
	}

	private fun teleport(client: Minecraft, player: LocalPlayer, to: BlockPos) {
		val server = client.singleplayerServer ?: return
		val id = player.uuid
		server.execute { server.playerList.getPlayer(id)?.let { AotvSimulation.teleport(it, Vec3(to.x + 0.5, to.y.toDouble(), to.z + 0.5)) } }
	}

	private fun setStep(next: Step) {
		step = next
		stepTicks = 0
	}

	private fun familyOf(state: net.minecraft.world.level.block.state.BlockState): String? = HypixelOres.family(state.block, IslandType.DWARVEN_MINES, true)

	private fun short(pos: BlockPos): String = "${pos.x},${pos.y},${pos.z}"

	private fun fmt(value: Double): String = String.format(Locale.ROOT, "%.3f", value)
}
