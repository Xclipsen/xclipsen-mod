package de.xclipsen.testmod

import net.minecraft.client.Minecraft
import net.minecraft.client.player.LocalPlayer
import org.slf4j.LoggerFactory
import java.util.Locale

/**
 * Travel legs across the hub ([HubMap.LEGS]) with the travel layer the bots share ([TravelTripDriver]). Each leg
 * is one trip with teleport shortcuts (AOTV etherwarp and instant transmission) and one walking only, so the report
 * shows what the shortcuts save. The player is put on the trip's start first (a server teleport, outside the trip);
 * the scenario judges arrival itself (within the leg's radius of the target's feet) and logs one line per trip:
 *
 * `[AutoTest] LEG <i>/<n> <from> -> <to>: <ARRIVED or FAILED reason> in <ticks> ticks, <teleports> teleports, <falls> falls, teleports <on|off>, walk <n> moving <n> released <n> brakes`
 *
 * Teleports are the AOTV teleports the server performed, falls the landings after 4+ blocks ([SimPlayers.Counters]),
 * the walk counts [AutoTestWalk]'s during the trip.
 * `-Dxclipsen.autotest.legs=1,3,5-7` picks legs (1-based, default all), `-Dxclipsen.autotest.legModes=both|teleport|walk`
 * the trips per leg (default both), `-Dxclipsen.autotest.legTimeout=<seconds>` limits each trip (default
 * [DEFAULT_LEG_TIMEOUT_SECONDS]). The run ends after the last trip.
 */
object TravelScenario : AutoTestScenario {
	private val LOGGER = LoggerFactory.getLogger("xclipsen_testmod/autotest")

	override val id = "travel"
	override val world = TestWorld.Kind.HUB
	override val restartsBot = false

	private const val DEFAULT_LEG_TIMEOUT_SECONDS = 180
	/** A player this close to a trip's start starts from where they are; farther away they are moved there first. */
	private const val START_TOLERANCE = 3.0
	private const val MOVE_SETTLE_TICKS = 20
	private const val LEG_PAUSE_TICKS = 20
	/** A trip the travel layer ended without a failure but short of the target counts as failed after this long. */
	private const val STOP_GRACE_TICKS = 20

	private class Trip(val leg: HubMap.Leg, val teleports: Boolean) {
		val mode: String get() = if (teleports) "on" else "off"
	}

	private class Result(
		val trip: Trip, val arrived: Boolean, val reason: String, val ticks: Int, val teleports: Int, val falls: Int,
		val walk: AutoTestWalk.Counts,
	)

	private val trips: List<Trip> = run {
		val modes = when (System.getProperty("xclipsen.autotest.legModes")?.trim()?.lowercase(Locale.ROOT)) {
			"teleport", "teleports", "tp" -> listOf(true)
			"walk", "walking" -> listOf(false)
			else -> listOf(true, false)
		}
		selectLegs(System.getProperty("xclipsen.autotest.legs")).flatMap { leg -> modes.map { Trip(leg, it) } }
	}
	private val legTimeoutTicks =
		(System.getProperty("xclipsen.autotest.legTimeout")?.toIntOrNull()?.coerceIn(10, 1800) ?: DEFAULT_LEG_TIMEOUT_SECONDS) * 20

	private enum class Phase { IDLE, MOVING, PAUSE, TRAVELLING, DONE }

	private var driver: TravelDriver? = null
	private var phase = Phase.IDLE
	private var index = 0
	private var phaseTicks = 0
	private var tripTicks = 0
	private var stoppedTicks = 0
	private var baseTeleports = 0
	private var baseFalls = 0
	private var baseWalk = AutoTestWalk.Counts()
	private val results = mutableListOf<Result>()

	override val complete: Boolean get() = phase == Phase.DONE

	override val isRunning: Boolean get() = phase != Phase.DONE

	override fun start(client: Minecraft, reason: String, runTicks: Int) {
		if (phase != Phase.IDLE) return
		driver = AutoTestHooks.travel()
		LOGGER.info(
			"[AutoTest t={}] travel: {} trips over {} legs, at most {} s each ({})",
			runTicks, trips.size, trips.map { it.leg }.distinct().size, legTimeoutTicks / 20, reason,
		)
		begin(client, 0)
	}

	override fun tick(client: Minecraft, runTicks: Int) {
		val player = client.player ?: return
		val travel = driver ?: return
		phaseTicks++
		when (phase) {
			// Between trips too: the travel layer fills its world snapshot around the new start.
			Phase.MOVING -> {
				travel.tick(client, player)
				if (phaseTicks >= MOVE_SETTLE_TICKS) enter(Phase.PAUSE)
			}
			Phase.PAUSE -> {
				travel.tick(client, player)
				if (phaseTicks >= LEG_PAUSE_TICKS) startTrip(client, player, travel)
			}
			Phase.TRAVELLING -> {
				tripTicks++
				val problem = try {
					travel.tick(client, player)
					null
				} catch (exception: RuntimeException) {
					LOGGER.warn("[AutoTest] travel: the travel layer threw", exception)
					"travel layer threw ${exception.javaClass.simpleName}"
				}
				val leg = trips[index].leg
				val distance = player.position().distanceTo(leg.to.feet)
				val failure = problem ?: travel.failure?.takeIf { !travel.active }
				when {
					distance <= leg.radius -> finish(client, player, true, "")
					failure != null -> finish(client, player, false, failure)
					!travel.active && ++stoppedTicks >= STOP_GRACE_TICKS -> finish(client, player, false, "stopped ${blocks(distance)} blocks short")
					tripTicks >= legTimeoutTicks -> finish(client, player, false, "timeout ${blocks(distance)} blocks short")
				}
			}
			Phase.IDLE, Phase.DONE -> Unit
		}
	}

	override fun statusLine(): String {
		val trip = trips.getOrNull(index) ?: return "travel: ${results.count { it.arrived }}/${trips.size} trips arrived"
		val progress = driver?.takeIf { phase == Phase.TRAVELLING }?.let { ", $tripTicks ticks, ${it.status}" } ?: ""
		return "trip ${index + 1}/${trips.size} ${trip.leg.name} teleports ${trip.mode}: ${phase.name.lowercase(Locale.ROOT)}$progress"
	}

	override fun stop(reason: String) {
		val travel = driver
		if (phase == Phase.TRAVELLING && travel != null) {
			if (travel.active) travel.cancel(reason)
			val counters = Minecraft.getInstance().player?.let { SimPlayers.counters(it.uuid) }
			val teleports = (counters?.teleports?.get() ?: baseTeleports) - baseTeleports
			val falls = (counters?.falls?.get() ?: baseFalls) - baseFalls
			record(index, Result(trips[index], false, "run ended", tripTicks, teleports, falls, AutoTestWalk.snapshot() - baseWalk))
		}
		phase = Phase.DONE
	}

	override fun summaryLines(): List<String> {
		val lines = mutableListOf(
			"travel: ${results.count { it.arrived }}/${trips.size} trips arrived, ${results.sumOf { it.ticks }} ticks, " +
				"${results.sumOf { it.teleports }} teleports, ${results.sumOf { it.falls }} falls",
		)
		// What the shortcuts save: legs whose trips both arrived.
		for ((leg, pair) in results.groupBy { it.trip.leg }) {
			val withTeleports = pair.firstOrNull { it.trip.teleports && it.arrived } ?: continue
			val walking = pair.firstOrNull { !it.trip.teleports && it.arrived } ?: continue
			val saved = walking.ticks - withTeleports.ticks
			val percent = if (walking.ticks > 0) saved * 100 / walking.ticks else 0
			lines += "travel: ${leg.name} ${withTeleports.ticks} ticks with teleports vs ${walking.ticks} walking ($saved ticks, $percent% saved)"
		}
		val failed = results.withIndex().filter { !it.value.arrived }
		if (failed.isNotEmpty()) {
			lines += "travel: failed ${failed.joinToString { "${it.index + 1} ${it.value.trip.leg.name} teleports ${it.value.trip.mode} (${it.value.reason})" }}"
		}
		val skipped = trips.size - results.size
		if (skipped > 0) lines += "travel: $skipped trips not run"
		return lines
	}

	private fun begin(client: Minecraft, next: Int) {
		index = next
		val player = client.player
		if (next >= trips.size || player == null) {
			phase = Phase.DONE
			return
		}
		val start = trips[next].leg.from
		val distance = player.position().distanceTo(start.feet)
		if (distance > START_TOLERANCE) {
			LOGGER.info("[AutoTest] trip {}/{}: moving the player to its start {} ({} blocks away)", next + 1, trips.size, start, blocks(distance))
			AutoTest.teleportPlayer(client, player.uuid, start.feet)
			enter(Phase.MOVING)
		} else {
			enter(Phase.PAUSE)
		}
	}

	private fun startTrip(client: Minecraft, player: LocalPlayer, travel: TravelDriver) {
		val trip = trips[index]
		val leg = trip.leg
		val counters = SimPlayers.counters(player.uuid)
		baseTeleports = counters.teleports.get()
		baseFalls = counters.falls.get()
		baseWalk = AutoTestWalk.snapshot()
		tripTicks = 0
		stoppedTicks = 0
		LOGGER.info(
			"[AutoTest] trip {}/{} start {} -> {}, teleports {}: {}, radius {}",
			index + 1, trips.size, leg.from, leg.to, trip.mode, leg.what, leg.radius,
		)
		val refused = try {
			travel.start(client, player, leg.to.feet, leg.radius, trip.teleports, "${leg.name} teleports ${trip.mode}")
		} catch (exception: RuntimeException) {
			LOGGER.warn("[AutoTest] travel: starting the trip threw", exception)
			"start threw ${exception.javaClass.simpleName}"
		}
		if (refused != null) {
			finish(client, player, false, "refused: $refused")
			return
		}
		enter(Phase.TRAVELLING)
	}

	private fun finish(client: Minecraft, player: LocalPlayer, arrived: Boolean, reason: String) {
		val travel = driver
		if (travel != null && travel.active) travel.cancel(if (arrived) "arrived" else reason)
		val counters = SimPlayers.counters(player.uuid)
		record(
			index,
			Result(
				trips[index], arrived, reason, tripTicks, counters.teleports.get() - baseTeleports, counters.falls.get() - baseFalls,
				AutoTestWalk.snapshot() - baseWalk,
			),
		)
		if (!arrived) AutoTest.screenshot(client)
		begin(client, index + 1)
	}

	private fun record(i: Int, result: Result) {
		results += result
		val leg = result.trip.leg
		LOGGER.info(
			"[AutoTest] LEG {}/{} {} -> {}: {} in {} ticks, {} teleports, {} falls, teleports {}, walk {} moving {} released {} brakes",
			i + 1, trips.size, leg.from.name, leg.to.name, if (result.arrived) "ARRIVED" else "FAILED ${result.reason}",
			result.ticks, result.teleports, result.falls, result.trip.mode, result.walk.moving, result.walk.released, result.walk.brakes,
		)
	}

	private fun enter(next: Phase) {
		phase = next
		phaseTicks = 0
	}

	private fun blocks(distance: Double): String = "%.1f".format(Locale.ROOT, distance)

	/** `1,3,5-7` (1-based, [HubMap.NUMBERED_LEGS]) picks legs in that order, repeats included; blank or `all` runs [HubMap.LEGS]. */
	private fun selectLegs(spec: String?): List<HubMap.Leg> {
		val text = spec?.trim().orEmpty()
		if (text.isEmpty() || text.equals("all", ignoreCase = true)) return HubMap.LEGS
		val picked = mutableListOf<HubMap.Leg>()
		for (token in text.split(',').map(String::trim).filter(String::isNotEmpty)) {
			val range = token.split('-', limit = 2).map { it.trim().toIntOrNull() }
			val first = range.getOrNull(0)
			val last = if (range.size == 2) range[1] else first
			if (first == null || last == null || first < 1 || last > HubMap.NUMBERED_LEGS.size || first > last) {
				LOGGER.warn("[AutoTest] travel: ignoring leg selection '{}' (legs are 1..{})", token, HubMap.NUMBERED_LEGS.size)
				continue
			}
			for (number in first..last) picked += HubMap.NUMBERED_LEGS[number - 1]
		}
		return picked.ifEmpty { HubMap.LEGS }
	}
}
