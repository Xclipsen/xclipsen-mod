package de.xclipsen.ircbridge.mobkill

import com.google.gson.JsonArray
import com.google.gson.JsonParser
import java.util.Random
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * Where which mobs turned up and died, by island (an island is the same on every server), and which of these places to walk to while none is in sight: near, busy and
 * recent ones more often. Kept from one start of the game to the next ([save], [load]). Pure.
 */
internal class MobPatrol {
	/** [mob]: the entry of the list it was there for ([MobKillingRule.label]). */
	class Place(val mob: String, val x: Double, val y: Double, val z: Double, var tick: Long, var count: Int = 1)

	private val islands = HashMap<String, ArrayList<Place>>()

	/** Something is known that the last [save] did not have. */
	var isChanged = false
		private set

	fun places(island: String): List<Place> = islands[island].orEmpty()

	fun record(island: String, mob: String, x: Double, y: Double, z: Double, tick: Long) {
		isChanged = true
		val places = islands.getOrPut(island, ::ArrayList)
		val near = places.firstOrNull { it.mob == mob && it.squareTo(x, z) <= MERGE * MERGE && abs(it.y - y) <= MERGE }
		if (near != null) {
			near.count++
			near.tick = tick
			return
		}
		places += Place(mob, x, y, z, tick)
		if (places.size > MAX_PLACES) places.remove(places.minBy { it.tick })
	}

	/** A place of one of the [mobs] to go to from ([x], [z]), not the [last] one nor one right here; null when there is none. */
	fun next(island: String, mobs: Set<String>, x: Double, z: Double, tick: Long, random: Random, last: Place?): Place? {
		val open = places(island).filter { it !== last && it.mob in mobs && it.squareTo(x, z) >= LEAST * LEAST }
		val weights = open.map { it.count.coerceAtMost(MAX_COUNT) / (1.0 + (tick - it.tick) / TICKS_PER_MINUTE) / (1.0 + sqrt(it.squareTo(x, z)) / NEAR) }
		var pick = random.nextDouble() * weights.sum()
		for ((index, weight) in weights.withIndex()) {
			pick -= weight
			if (pick <= 0.0) return open[index]
		}
		return open.lastOrNull()
	}

	/** No way led to [place]. */
	fun forget(island: String, place: Place) {
		if (islands[island]?.remove(place) == true) isChanged = true
	}

	/** All of it for a file; [load] reads it. */
	fun save(): Map<String, List<Map<String, Any>>> {
		isChanged = false
		return islands.mapValues { (_, places) -> places.map { mapOf("mob" to it.mob, "x" to it.x.roundToInt(), "y" to it.y.roundToInt(), "z" to it.z.roundToInt(), "count" to it.count) } }
	}

	/** What [save] made of it, as places seen a while before [tick]; whatever is not as it should be is left out. */
	fun load(text: String, tick: Long) {
		val root = runCatching { JsonParser.parseString(text).asJsonObject }.getOrNull() ?: return
		for ((island, list) in root.entrySet()) {
			val known = islands.getOrPut(island, ::ArrayList)
			for (entry in (list as? JsonArray ?: continue).take(MAX_PLACES - known.size)) runCatching {
				val place = entry.asJsonObject
				known += Place(place["mob"].asString, place["x"].asDouble, place["y"].asDouble, place["z"].asDouble, tick - LOADED_TICKS, place["count"].asInt.coerceAtLeast(1))
			}
		}
	}

	fun clear() = islands.clear()

	private fun Place.squareTo(x: Double, z: Double): Double = (this.x - x) * (this.x - x) + (this.z - z) * (this.z - z)

	companion object {
		const val MAX_PLACES = 80
		const val MERGE = 4.0
		const val LEAST = 6.0
		private const val MAX_COUNT = 8

		/** A place so many blocks farther off is worth half as much. */
		private const val NEAR = 32.0
		private const val LOADED_TICKS = 6_000L
		private const val TICKS_PER_MINUTE = 1200.0
	}
}
