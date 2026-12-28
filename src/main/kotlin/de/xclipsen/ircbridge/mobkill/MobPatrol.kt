package de.xclipsen.ircbridge.mobkill

import java.util.Random
import kotlin.math.abs

/**
 * Where mobs turned up and died since the game was started, by island (an island is the same on every server), and which of these places to walk to while none is in sight: busy and
 * recent ones more often. Pure.
 */
internal class MobPatrol {
	class Place(val x: Double, val y: Double, val z: Double, var tick: Long) {
		var count = 1
	}

	private val islands = HashMap<String, ArrayList<Place>>()

	fun places(island: String): List<Place> = islands[island].orEmpty()

	fun record(island: String, x: Double, y: Double, z: Double, tick: Long) {
		val places = islands.getOrPut(island, ::ArrayList)
		val near = places.firstOrNull { it.squareTo(x, z) <= MERGE * MERGE && abs(it.y - y) <= MERGE }
		if (near != null) {
			near.count++
			near.tick = tick
			return
		}
		places += Place(x, y, z, tick)
		if (places.size > MAX_PLACES) places.remove(places.minBy { it.tick })
	}

	/** A place to go to from ([x], [z]), not the [last] one nor one right here; null when there is none. */
	fun next(island: String, x: Double, z: Double, tick: Long, random: Random, last: Place?): Place? {
		val open = places(island).filter { it !== last && it.squareTo(x, z) >= LEAST * LEAST }
		val weights = open.map { it.count.coerceAtMost(MAX_COUNT) / (1.0 + (tick - it.tick) / TICKS_PER_MINUTE) }
		var pick = random.nextDouble() * weights.sum()
		for ((index, weight) in weights.withIndex()) {
			pick -= weight
			if (pick <= 0.0) return open[index]
		}
		return open.lastOrNull()
	}

	/** No way led to [place]. */
	fun forget(island: String, place: Place) {
		islands[island]?.remove(place)
	}

	fun clear() = islands.clear()

	private fun Place.squareTo(x: Double, z: Double): Double = (this.x - x) * (this.x - x) + (this.z - z) * (this.z - z)

	companion object {
		const val MAX_PLACES = 40
		const val MERGE = 4.0
		const val LEAST = 6.0
		private const val MAX_COUNT = 8
		private const val TICKS_PER_MINUTE = 1200.0
	}
}
