package de.xclipsen.ircbridge.mobkill

import de.xclipsen.ircbridge.automation.EtherwarpRays
import de.xclipsen.ircbridge.automation.WarpCells
import de.xclipsen.ircbridge.automation.travel.Transmission
import de.xclipsen.ircbridge.automation.travel.TravelRays
import de.xclipsen.ircbridge.automation.travel.WalkCells
import net.minecraft.util.Mth
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.sqrt

/**
 * Where to look for a Wither Impact (the right click of a Hyperion): it moves the player up to [RANGE] blocks ahead, as an instant
 * transmission does ([Transmission]), and then hits all mobs around them. A look at the floor beside a mob ends there; one at the floor
 * under the own feet stays. Pure.
 */
internal object ImpactAim {
	/** A mob by its feet and height. One that is not [wanted] must not be hit. */
	class Body(val id: Int, val x: Double, val y: Double, val z: Double, val height: Double, val wanted: Boolean)

	/** What a click with this look comes to: the feet at ([x], [y], [z]) and the mobs it hits there. */
	class Cast(val yaw: Float, val pitch: Float, val x: Double, val y: Double, val z: Double, val ids: List<Int>)

	/** The look from the feet ([x], [y], [z]) that hits the most mobs, one of [first] among them, and turns little from [yaw]; null when none does. */
	fun choose(cells: WarpCells, x: Double, y: Double, z: Double, yaw: Float, bodies: List<Body>, first: Set<Int>): Cast? {
		val near = bodies.filter { it.wanted && distance(it, x, y, z) <= RANGE + RADIUS }.sortedWith(compareBy({ it.id !in first }, { distance(it, x, y, z) })).take(MAX_AIMS)
		if (near.none { it.id in first }) return null
		var best: Cast? = null
		var bestScore = Double.NEGATIVE_INFINITY
		fun consider(aimYaw: Float, aimPitch: Float) {
			val cast = cast(cells, x, y, z, aimYaw, aimPitch, bodies)?.takeIf { it.ids.any(first::contains) } ?: return
			val score = cast.ids.size - abs(Mth.wrapDegrees(aimYaw - yaw)) * TURN_COST
			if (score <= bestScore) return
			bestScore = score
			best = cast
		}
		consider(yaw, DOWN)
		for (body in near) {
			val look = EtherwarpRays.rotationTo(x, y + EtherwarpRays.STAND_EYE_HEIGHT, z, body.x, body.y + ABOVE_FLOOR, body.z)
			consider(look[0], look[1])
		}
		return best
	}

	/** What a click from the feet ([x], [y], [z]) with this look comes to; null when it must not or cannot be made. */
	fun cast(cells: WarpCells, x: Double, y: Double, z: Double, yaw: Float, pitch: Float, bodies: List<Body>): Cast? {
		val look = EtherwarpRays.look(yaw, pitch)
		val eye = EtherwarpRays.STAND_EYE_HEIGHT
		// A button, gate or chest takes the click.
		if (EtherwarpRays.interactableInUseReach(cells, x, y + eye, z, look[0], look[1], look[2])) return null
		val feet = doubleArrayOf(x, y, z)
		if (Transmission.predictInto(cells, x, y, z, eye, look[0], look[1], look[2], RANGE, feet)) {
			if (!holds(cells, feet)) return null
			// Hypixel lands either way ([Transmission]).
			val other = DoubleArray(3)
			if (Transmission.predictInto(cells, x, y, z, eye, look[0], look[1], look[2], RANGE, other, closeFloor = false) && (!holds(cells, other) || spoils(bodies, other))) return null
		} else if (pitch < STAY_PITCH || WalkCells.standingCell(cells, x, y, z) == null) {
			return null
		}
		if (spoils(bodies, feet)) return null
		val ids = ArrayList<Int>()
		for (body in bodies) {
			if (body.wanted && distance(body, feet[0], feet[1], feet[2]) <= RADIUS &&
				TravelRays.lineOfSight(cells, feet[0], feet[1] + eye, feet[2], body.x, body.y + body.height * CHEST, body.z)
			) ids += body.id
		}
		return if (ids.isEmpty()) null else Cast(yaw, pitch, feet[0], feet[1], feet[2], ids)
	}

	/** A mob that must not be hit is around the feet. */
	private fun spoils(bodies: List<Body>, feet: DoubleArray): Boolean = bodies.any { !it.wanted && distance(it, feet[0], feet[1], feet[2]) <= SPARE_RADIUS }

	/** Solid, harmless ground at most [MAX_DROP] blocks below the feet. */
	private fun holds(cells: WarpCells, feet: DoubleArray): Boolean {
		val x = floor(feet[0]).toInt()
		val y = floor(feet[1]).toInt()
		val z = floor(feet[2]).toInt()
		return (0..MAX_DROP).any { WalkCells.standable(cells, x, y - it, z) }
	}

	private fun distance(body: Body, x: Double, y: Double, z: Double): Double {
		val dx = body.x - x
		val dy = y - y.coerceIn(body.y, body.y + body.height)
		val dz = body.z - z
		return sqrt(dx * dx + dy * dy + dz * dz)
	}

	/** Blocks it moves the player at most, as its text says. */
	const val RANGE = 10.0

	/** It hits 6 blocks around by the wiki; a mob moves on until the click is there. */
	const val RADIUS = 5.0
	const val SPARE_RADIUS = 6.5

	/** From this pitch on a look without a landing is one at the floor under the feet. */
	private const val STAY_PITCH = 60.0f
	private const val DOWN = 82.0f
	private const val ABOVE_FLOOR = 0.05
	private const val CHEST = 0.7
	private const val MAX_AIMS = 8
	private const val MAX_DROP = 2

	/** Turning around is worth half a mob. */
	private const val TURN_COST = 0.5 / 180.0
}
