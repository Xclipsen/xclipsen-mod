package de.xclipsen.testmod

import de.xclipsen.ircbridge.HypixelOres
import de.xclipsen.ircbridge.IslandType
import de.xclipsen.ircbridge.automation.AotvItems
import de.xclipsen.ircbridge.automation.AotvMana
import de.xclipsen.ircbridge.automation.AutomationInput
import de.xclipsen.ircbridge.automation.HumanRotation
import de.xclipsen.ircbridge.automation.travel.WalkKeys
import de.xclipsen.ircbridge.automation.travel.WarpGear
import de.xclipsen.ircbridge.autominer.walk.CommissionWalker
import net.minecraft.client.Minecraft
import net.minecraft.client.player.LocalPlayer
import net.minecraft.core.BlockPos
import net.minecraft.world.phys.Vec3
import kotlin.math.hypot

/**
 * The mod's walker as [TravelTrips] uses it, and the only class of the trips that knows which one that is: give it a goal,
 * tick it, ask how it went. Another walker needs only this class changed. Client thread only.
 */
internal class TripWalker(private val log: (String) -> Unit) {
	/** No warps on this trip. */
	var foot = false
	private var walker = newWalker()

	/** A new one for every trip: it remembers stalls, warp times and more from the trips before. */
	private fun newWalker() = CommissionWalker({ HypixelOres.family(it.block, IslandType.DWARVEN_MINES, true) }) { log("WALKER $it") }.also {
		it.listener = { event -> log("EVENT ${event.kind} ${event.detail}") }
		it.warpGear = ::warpGear
	}

	/** The way the feet left the ground on, for [plannedFall]. */
	private var takeOffPath: List<Vec3> = emptyList()

	fun prepare(player: LocalPlayer) {
		AutomationInput.activate()
		AutomationInput.playerMovement = true
		walker.stop()
		walker = newWalker()
		walker.start(CommissionWalker.Settings(emptySet(), 1.0))
		walker.pause("settling")
		AutomationInput.selectHotbar(player, 0)
	}

	fun begin(client: Minecraft, goal: BlockPos): Boolean = walker.walkTo(client, goal.asLong())

	fun tick(client: Minecraft) = walker.tick(client)

	fun onFrame(player: LocalPlayer) = walker.onFrame(player)

	fun onMessage(text: String) = walker.onMessage(text)

	fun stop() {
		walker.stop()
		HumanRotation.clear()
		AutomationInput.deactivate()
	}

	/** How the trip ended, null while it goes on. */
	val outcome: String?
		get() {
			walker.failure?.let { return "failsafe: $it" }
			val trip = walker.trip?.outcome
			return when {
				walker.phase == CommissionWalker.Phase.ARRIVED -> "arrived"
				trip == "gave up" || trip == "stuck" -> trip
				else -> null
			}
		}

	val phase: String get() = walker.phase.name

	/** Tick of the last warp click that was not taken back, -1 before. */
	val warpClickTick: Long get() = walker.lastWarpClickTick

	/** Whether the crosshair guard dropped the warp click of tick [click]: it was never sent. */
	fun dropped(click: Long): Boolean = AutomationInput.lastDroppedUseClickTick == click

	/** The walker's own counts, for the end of the trip. */
	val counts: String
		get() = walker.trip.let { trip ->
			"planned=%.1f stalls=%d replans=%d falls=%d offpaths=%d warps=%d transmissions=%d warpFails=%d".format(
				java.util.Locale.ROOT, trip?.path?.length ?: 0.0, trip?.stalls ?: 0, trip?.replans ?: 0, trip?.falls ?: 0, trip?.offPaths ?: 0,
				trip?.warps ?: 0, trip?.transmissions ?: 0, trip?.warpFails ?: 0,
			)
		}

	/** W A S D, J(ump), C(rouch) as held for the next tick. */
	val keys: String
		get() = buildString {
			if (WalkKeys.forward) append('W')
			if (WalkKeys.left) append('A')
			if (WalkKeys.back) append('S')
			if (WalkKeys.right) append('D')
			if (WalkKeys.jump) append('J')
			if (AutomationInput.sneak) append('C')
		}

	/** The feet are about to leave the ground or just did. */
	fun noteTakeOff() {
		val path = walker.trip?.path
		takeOffPath = if (path == null) emptyList() else path.waypoints.indices.map { Vec3(path.pointX(it), path.pointFeet(it), path.pointZ(it)) }
	}

	/** Whether a fall that ended at [landing] followed the way of the last [noteTakeOff]: it leads past there at that height. */
	fun plannedFall(landing: Vec3): Boolean = takeOffPath.zipWithNext().any { (a, b) ->
		val dx = b.x - a.x
		val dz = b.z - a.z
		val length = dx * dx + dz * dz
		val t = if (length < 1.0E-9) 1.0 else (((landing.x - a.x) * dx + (landing.z - a.z) * dz) / length).coerceIn(0.0, 1.0)
		val low = minOf(a.y, b.y) - FALL_HEIGHT
		val high = if (length <= DROP_LENGTH) maxOf(a.y, b.y) else a.y + (b.y - a.y) * t
		hypot(a.x + dx * t - landing.x, a.z + dz * t - landing.z) <= FALL_NEAR && landing.y in low..high + FALL_HEIGHT
	}

	/** As the Commission Macro offers it: only what the mana on the action bar pays for. */
	private fun warpGear(): WarpGear? {
		if (foot) return null
		val aotv = Minecraft.getInstance().player?.let(AotvItems::findAotv) ?: return null
		val mana = AotvMana.currentMana()
		val etherwarp = aotv.etherwarp && mana !in 0 until aotv.etherwarpManaCost
		val transmission = mana !in 0 until aotv.transmissionManaCost
		if (!etherwarp && !transmission) return null
		return WarpGear(
			if (etherwarp) aotv.slot else -1, aotv.etherwarpRange, if (transmission) aotv.slot else -1, aotv.transmissionRange,
		)
	}

	private companion object {
		const val FALL_NEAR = 2.5
		const val FALL_HEIGHT = 1.25
		/** Squared length of the one-cell segment a drop is. */
		const val DROP_LENGTH = 2.5
	}
}
