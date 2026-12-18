package de.xclipsen.ircbridge.spotfarm

import java.util.Random

/**
 * Patrol When Idle (decision 21): a bounded memory per spot of where its mobs recently appeared (spawn points: first
 * seen inside the area) and died (death points), and the choice of the next point to walk to while no target is in
 * sight. Points closer than [MERGE_DISTANCE] merge (the later time wins, the count grows); each spot keeps at most
 * [MAX_POINTS] (the stalest go first) and at most [MAX_SPOTS] spots are remembered. Kept for the client session, not
 * saved. Pure (time and randomness are passed in).
 */
class SpotFarmPatrol {
	enum class Kind { SPAWN, DEATH }

	class Point(val x: Double, val y: Double, val z: Double, var kind: Kind, var lastMs: Long) {
		var count = 1
	}

	private val spots = LinkedHashMap<String, ArrayList<Point>>()

	/** The remembered points of [spotId] (read-only view, for tests and the status). */
	fun points(spotId: String): List<Point> = spots[spotId].orEmpty()

	fun record(spotId: String, kind: Kind, x: Double, y: Double, z: Double, nowMs: Long) {
		val points = spots.remove(spotId) ?: ArrayList()
		// Most recently used last: the oldest spot goes first when there are too many.
		spots[spotId] = points
		while (spots.size > MAX_SPOTS) spots.remove(spots.keys.first())
		val near = points.firstOrNull { distanceSq(it, x, z) <= MERGE_DISTANCE * MERGE_DISTANCE && kotlin.math.abs(it.y - y) <= 2.0 }
		if (near != null) {
			near.lastMs = nowMs
			near.count++
			near.kind = kind
			return
		}
		points += Point(x, y, z, kind, nowMs)
		if (points.size > MAX_POINTS) points.remove(points.minBy { it.lastMs })
	}

	/**
	 * The next patrol point of [spotId] for a player at [x], [z]: one at least [MIN_TRAVEL] blocks away, not [avoid] (the
	 * last one), drawn with weights that favour recent and busy points. Null without such a point.
	 */
	fun next(spotId: String, x: Double, z: Double, nowMs: Long, random: Random, avoid: Point? = null): Point? {
		val points = spots[spotId] ?: return null
		var total = 0.0
		val weights = DoubleArray(points.size)
		for ((index, point) in points.withIndex()) {
			if (point === avoid || distanceSq(point, x, z) < MIN_TRAVEL * MIN_TRAVEL) continue
			val ageMinutes = (nowMs - point.lastMs).coerceAtLeast(0L) / 60_000.0
			val weight = (1.0 + point.count.coerceAtMost(MAX_COUNT_WEIGHT)) / (1.0 + ageMinutes)
			weights[index] = weight
			total += weight
		}
		if (total <= 0.0) return null
		var pick = random.nextDouble() * total
		for (index in points.indices) {
			if (weights[index] <= 0.0) continue
			pick -= weights[index]
			if (pick <= 0.0) return points[index]
		}
		return points.last { it !== avoid && distanceSq(it, x, z) >= MIN_TRAVEL * MIN_TRAVEL }
	}

	fun clear() = spots.clear()

	private fun distanceSq(point: Point, x: Double, z: Double): Double {
		val dx = point.x - x
		val dz = point.z - z
		return dx * dx + dz * dz
	}

	companion object {
		const val MAX_POINTS = 24
		const val MAX_SPOTS = 8
		const val MERGE_DISTANCE = 2.5
		/** A patrol point at least this far away (horizontal blocks): nearer ones are where the player already stands. */
		const val MIN_TRAVEL = 4.0
		private const val MAX_COUNT_WEIGHT = 8
	}
}
