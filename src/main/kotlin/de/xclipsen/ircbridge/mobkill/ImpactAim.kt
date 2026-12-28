package de.xclipsen.ircbridge.mobkill

import de.xclipsen.ircbridge.automation.EtherwarpRays
import de.xclipsen.ircbridge.automation.WarpCells
import de.xclipsen.ircbridge.automation.travel.Transmission
import de.xclipsen.ircbridge.automation.travel.WalkCells
import net.minecraft.util.Mth
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.sqrt

/**
 * Where to look for a Wither Impact (the right click of a Hyperion): it moves the player up to [RANGE] blocks ahead, as an instant
 * transmission does ([Transmission]), and then hits all mobs around them, also through walls (la, 2026-12-28). A look at the floor
 * beside a mob ends there; one at the floor under the own feet stays. Pure.
 */
internal object ImpactAim {
	/** A mob by its feet and height. One that is not [wanted] must not be hit. */
	class Body(val id: Int, val x: Double, val y: Double, val z: Double, val height: Double, val wanted: Boolean)

	/** What a click with this look comes to: the feet at ([x], [y], [z]), the mobs it hits there, and how many more it may ([MOST_RADIUS]). */
	class Cast(val yaw: Float, val pitch: Float, val x: Double, val y: Double, val z: Double, val ids: List<Int>, val maybe: Int = 0)

	/** The look from the feet ([x], [y], [z]) that hits the most mobs, one of [first] among them, and turns little from [yaw]; null when none does. */
	fun choose(cells: WarpCells, x: Double, y: Double, z: Double, yaw: Float, bodies: List<Body>, first: Set<Int>): Cast? {
		val near = bodies.filter { it.wanted && distance(it, x, y, z) <= RANGE + RADIUS }
		if (near.none { it.id in first }) return null
		var best: Cast? = null
		var bestScore = Double.NEGATIVE_INFINITY
		fun consider(aimYaw: Float, aimPitch: Float) {
			val cast = cast(cells, x, y, z, aimYaw, aimPitch, bodies)?.takeIf { it.ids.any(first::contains) } ?: return
			val score = cast.ids.size + cast.maybe * MAYBE_WORTH - abs(Mth.wrapDegrees(aimYaw - yaw)) * TURN_COST
			if (score <= bestScore) return
			bestScore = score
			best = cast
		}
		consider(yaw, DOWN)
		for (point in aims(x, y, z, near, bodies.filterNot { it.wanted }, first)) {
			val look = EtherwarpRays.rotationTo(x, y + EtherwarpRays.STAND_EYE_HEIGHT, z, point[0], point[1] + ABOVE_FLOOR, point[2])
			consider(look[0], look[1])
		}
		return best
	}

	/**
	 * The spots worth a look: the feet of the mobs and the middles between any two of them, those first around which the most stand and none
	 * of the [others], who must not be hit; and the feet of the nearest in any case, for where there is no ground around the rest.
	 */
	private fun aims(x: Double, y: Double, z: Double, near: List<Body>, others: List<Body>, first: Set<Int>): List<DoubleArray> {
		val some = near.sortedWith(compareBy({ it.id !in first }, { distance(it, x, y, z) })).take(MAX_BODIES)
		val points = ArrayList<DoubleArray>()
		some.forEachIndexed { index, body ->
			points += doubleArrayOf(body.x, body.y, body.z)
			for (other in some.subList(0, index)) {
				if (distance(body, other.x, other.y, other.z) <= 2 * RADIUS) points += doubleArrayOf((body.x + other.x) / 2, minOf(body.y, other.y), (body.z + other.z) / 2)
			}
		}
		if (points.size <= MAX_AIMS) return points
		val best = points.map { point ->
			// It goes no farther than its range.
			val away = sqrt((point[0] - x) * (point[0] - x) + (point[1] - y) * (point[1] - y) + (point[2] - z) * (point[2] - z))
			val share = if (away > RANGE) RANGE / away else 1.0
			val end = doubleArrayOf(x + (point[0] - x) * share, y + (point[1] - y) * share, z + (point[2] - z) * share)
			val hit = near.filter { distance(it, end[0], end[1], end[2]) <= RADIUS }
			point to if (hit.any { it.id in first } && !spoils(others, end)) hit.size else 0
		}.filter { it.second > 0 }.sortedByDescending { it.second }.take(MAX_AIMS).mapTo(ArrayList()) { it.first }
		for (body in some.take(NEAREST_AIMS)) best += doubleArrayOf(body.x, body.y, body.z)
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
		var maybe = 0
		for (body in bodies) {
			if (!body.wanted) continue
			val away = distance(body, feet[0], feet[1], feet[2])
			if (away <= RADIUS) ids += body.id else if (away <= MOST_RADIUS) maybe++
		}
		return if (ids.isEmpty()) null else Cast(yaw, pitch, feet[0], feet[1], feet[2], ids, maybe)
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
	private const val MOST_RADIUS = 6.0
	private const val MAYBE_WORTH = 0.4
	const val SPARE_RADIUS = 6.5

	/** From this pitch on a look without a landing is one at the floor under the feet. */
	private const val STAY_PITCH = 60.0f
	private const val DOWN = 82.0f
	private const val ABOVE_FLOOR = 0.05
	private const val MAX_BODIES = 12
	private const val MAX_AIMS = 10
	private const val NEAREST_AIMS = 3
	private const val MAX_DROP = 2

	/** Turning around is worth half a mob. */
	private const val TURN_COST = 0.5 / 180.0
}
