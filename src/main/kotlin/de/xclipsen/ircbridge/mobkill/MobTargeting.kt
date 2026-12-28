package de.xclipsen.ircbridge.mobkill

/** A mob that could be the next one. */
internal class MobCandidate(
	val id: Int,
	val priority: Int,
	/** It hurt the player a moment ago. */
	val attacks: Boolean,
	/** Straight distance (blocks) to its body. */
	val distance: Double,
	/** Blocks of way until it is in reach, or null when none is known. */
	val way: Double?,
) {
	/** What it takes to get there: without a known way more than that would be. */
	val cost: Double get() = way ?: (UNKNOWN_WAY + distance * UNKNOWN_WAY_FACTOR)

	private companion object {
		const val UNKNOWN_WAY = 40.0
		const val UNKNOWN_WAY_FACTOR = 2.0
	}
}

/** Which mob is next: whoever attacks, then the highest priority, then the one that is reached first. Pure. */
internal object MobTargeting {
	/** Another mob of the same rank must be this many blocks of way nearer, and this share, to take over from the current one. */
	const val STAY_BLOCKS = 5.0
	const val STAY_SHARE = 0.4

	/** The best of [candidates]; the one with [currentId] stays unless another is clearly better. */
	fun choose(candidates: List<MobCandidate>, currentId: Int?): MobCandidate? {
		val best = candidates.minWithOrNull(compareBy({ !it.attacks }, { -it.priority }, { it.cost })) ?: return null
		val current = candidates.firstOrNull { it.id == currentId } ?: return best
		if (best.attacks != current.attacks || best.priority != current.priority) return best
		return if (best.cost < current.cost * (1.0 - STAY_SHARE) && best.cost < current.cost - STAY_BLOCKS) best else current
	}
}

/** Mobs left alone for a while: no way to them, or nothing hurt them. By entity id. Pure. */
internal class MobSkips {
	private class Skip(val until: Long, val why: String)

	private val skips = HashMap<Int, Skip>()

	fun add(id: Int, tick: Long, ticks: Long, why: String) {
		skips[id] = Skip(tick + ticks, why)
	}

	fun has(id: Int, tick: Long): Boolean = (skips[id]?.until ?: return false) > tick

	fun remove(id: Int) {
		skips.remove(id)
	}

	fun prune(tick: Long) {
		skips.values.removeIf { it.until <= tick }
	}

	fun clear() = skips.clear()

	/** For the status line. */
	fun describe(tick: Long): String = skips.entries.filter { it.value.until > tick }.joinToString { "${it.key} ${it.value.why} ${it.value.until - tick}t" }.ifEmpty { "-" }
}

/**
 * Whether another player is at a mob: they swing at it, it takes damage that is not ours while they are near, or they stand right
 * before it and look at it. It counts for [MEMORY_TICKS]. Pure.
 */
internal class MobContest {
	/** A player near the mob: [distance] in blocks, [facing] degrees between their look and the mob, [swinging] their arm. */
	class PlayerView(val distance: Double, val facing: Double, val swinging: Boolean)

	private val lastSeen = HashMap<Int, Long>()

	/** One look at the mob [id]: [hurt] just now, and whether that may well be [ours]. */
	fun observe(id: Int, tick: Long, hurt: Boolean, ours: Boolean, players: List<PlayerView>) {
		if (!ours && isFought(hurt, players)) lastSeen[id] = tick
	}

	fun has(id: Int, tick: Long): Boolean = tick - (lastSeen[id] ?: return false) <= MEMORY_TICKS

	fun prune(tick: Long) {
		lastSeen.values.removeIf { tick - it > MEMORY_TICKS }
	}

	fun clear() = lastSeen.clear()

	companion object {
		const val MEMORY_TICKS = 100L
		const val SWING_RANGE = 5.0
		const val SWING_FACING = 30.0
		const val DAMAGE_RANGE = 8.0
		const val CLOSE_RANGE = 3.0
		const val CLOSE_FACING = 20.0

		fun isFought(hurt: Boolean, players: List<PlayerView>): Boolean = players.any {
			(it.swinging && it.distance <= SWING_RANGE && it.facing <= SWING_FACING) || (hurt && it.distance <= DAMAGE_RANGE) ||
				(it.distance <= CLOSE_RANGE && it.facing <= CLOSE_FACING)
		}
	}
}
