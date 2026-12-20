package de.xclipsen.ircbridge.automation.safety

/**
 * How long other players have stayed near the player without a break, for [BotFailsafe]'s player-nearby guard. The
 * failsafe scans every few ticks and passes the players in range ([update]); one that is missing from a scan starts
 * over when it comes back. At most [MAX_TRACKED] players are kept (the first ones seen), so a crowded lobby costs no
 * more than that. Pure, so it is testable.
 */
internal class NearbyPlayerTimer {
	/** Key (the player's UUID) to [Entry]; insertion-ordered, at most [MAX_TRACKED]. */
	private val entries = LinkedHashMap<Any, Entry>()
	private var generation = 0L

	private class Entry(val name: String, val sinceMs: Long) {
		var seen = 0L
	}

	/**
	 * The players near the player in this scan: [keys] (stable per player, the UUID) and [names] side by side; only the
	 * first [count] are read.
	 */
	fun update(nowMs: Long, keys: Array<out Any?>, names: Array<out String?>, count: Int) {
		val scan = ++generation
		for (index in 0 until count) {
			val key = keys[index] ?: continue
			val entry = entries[key] ?: if (entries.size < MAX_TRACKED) Entry(names[index].orEmpty(), nowMs).also { entries[key] = it } else continue
			entry.seen = scan
		}
		entries.values.removeIf { it.seen != scan }
	}

	/** The player near for the longest time, with how long ([NearbyPlayer.ms]), or null when nobody is near. */
	fun longest(nowMs: Long): NearbyPlayer? {
		var best: Entry? = null
		for (entry in entries.values) {
			if (best == null || entry.sinceMs < best.sinceMs) best = entry
		}
		return best?.let { NearbyPlayer(it.name, (nowMs - it.sinceMs).coerceAtLeast(0L)) }
	}

	/** Players near the player in the last scan. */
	val count: Int
		get() = entries.size

	fun clear() {
		entries.clear()
	}

	class NearbyPlayer(val name: String, val ms: Long)

	companion object {
		const val MAX_TRACKED = 32
	}
}
