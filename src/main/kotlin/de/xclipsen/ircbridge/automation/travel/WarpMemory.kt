package de.xclipsen.ircbridge.automation.travel

import de.xclipsen.ircbridge.IslandType

/** What was measured of a destination in the game, the same for every account (Gson, `BridgeConfig.travelWarpsLearned`). */
class LearnedWarp {
	/** Where it landed last, and where the player looked. */
	@JvmField var x: Double = 0.0
	@JvmField var y: Double = 0.0
	@JvmField var z: Double = 0.0
	@JvmField var yaw: Float = 0.0f
	@JvmField var pitch: Float = 0.0f

	/** How many arrivals in a row were at this place. */
	@JvmField var arrivals: Int = 0

	/** The last times from the command to standing there, in ticks, on the same island only. */
	@JvmField var ticks: MutableList<Int> = mutableListOf()

	/** Whether a warp on the same island kept the server ([SAME_LOBBY], [NEW_LOBBY]); empty before one was seen. */
	@JvmField var lobby: String = ""

	fun copy(): LearnedWarp = LearnedWarp().also {
		it.x = x
		it.y = y
		it.z = z
		it.yaw = yaw
		it.pitch = pitch
		it.arrivals = arrivals
		it.ticks = ticks.toMutableList()
		it.lobby = lobby
	}

	companion object {
		const val SAME_LOBBY = "same"
		const val NEW_LOBBY = "new"
	}
}

/**
 * What is known about the destinations of [Warps] beyond the list: which ones the account has not unlocked ([locked],
 * account progress), what was measured ([learned], shared) and which ones are off until the next connection. Reads and
 * writes the live config's maps, [save] writes them to the disk.
 */
internal class WarpMemory(
	private val locked: () -> MutableMap<String, Long>,
	private val learned: () -> MutableMap<String, LearnedWarp>,
	private val save: () -> Unit = {},
) {
	private val off = HashSet<String>()

	/** Not unlocked, as of less than [LOCKED_MS] ago. */
	fun isLocked(warp: Warp, now: Long): Boolean = locked()[warp.id]?.let { now - it < LOCKED_MS } ?: false

	fun lock(warp: Warp, now: Long) {
		if (isLocked(warp, now)) return
		locked()[warp.id] = now
		save()
	}

	/** Destinations a menu showed, with whether they are unlocked. */
	fun onMenu(shown: List<Pair<Warp, Boolean>>, now: Long) {
		var changed = false
		for ((warp, unlocked) in shown) {
			if (unlocked) {
				if (locked().remove(warp.id) != null) changed = true
			} else if (!isLocked(warp, now)) {
				locked()[warp.id] = now
				changed = true
			}
		}
		if (changed) save()
	}

	/** Not again before the next connection: a wrong name, or a destination that does not answer. */
	fun switchOff(warp: Warp) {
		off += warp.id
	}

	fun isOff(warp: Warp): Boolean = warp.id in off

	fun onDisconnect() = off.clear()

	/** The place to expect: measured [TRUSTED_ARRIVALS] times in a row at the same one, else the list's. */
	fun landing(warp: Warp): WarpPlace? =
		learned()[warp.id]?.takeIf { it.arrivals >= TRUSTED_ARRIVALS }?.let { WarpPlace(it.x, it.y, it.z) } ?: warp.landing

	fun learnedOf(warp: Warp): LearnedWarp? = learned()[warp.id]

	/** The time a warp takes until the player walks again: the median of what was measured, once there is enough. */
	fun warpTicks(warp: Warp): Double {
		val times = learned()[warp.id]?.ticks?.takeIf { it.size >= MIN_TIMES } ?: return WarpChoice.WARP_TICKS
		return times.sorted()[times.size / 2] + TripWarp.MEAN_LOOK_TICKS
	}

	/** Seen arriving at [at] after [ticks]; [lobbyChanged] null when it came from another island (then the time says nothing). */
	fun arrived(warp: Warp, at: WarpView, ticks: Int, lobbyChanged: Boolean?) {
		locked().remove(warp.id)
		val entry = learned().getOrPut(warp.id) { LearnedWarp() }
		entry.arrivals = if (entry.arrivals > 0 && WarpPlace(entry.x, entry.y, entry.z).distance(at.x, at.y, at.z) <= SAME_PLACE) entry.arrivals + 1 else 1
		entry.x = at.x
		entry.y = at.y
		entry.z = at.z
		entry.yaw = at.yaw
		entry.pitch = at.pitch
		if (lobbyChanged != null) {
			entry.lobby = if (lobbyChanged) LearnedWarp.NEW_LOBBY else LearnedWarp.SAME_LOBBY
			entry.ticks += ticks
			if (entry.ticks.size > MAX_TIMES) entry.ticks.removeFirst()
		}
		save()
	}

	/** Whether a bot may take [warp] and nothing is known against it. */
	fun isOpen(warp: Warp, now: Long): Boolean = warp.usable && !isLocked(warp, now) && !isOff(warp)

	/**
	 * The destinations a bot that is on [island] may take there. In the Crystal Hollows only ones seen to stay on the server:
	 * what was found there belongs to it.
	 */
	fun usable(island: IslandType, now: Long): List<Warp> = Warps.on(island).filter { warp ->
		isOpen(warp, now) && (island != IslandType.CRYSTAL_HOLLOWS || learnedOf(warp)?.lobby == LearnedWarp.SAME_LOBBY)
	}

	companion object {
		/** After a week a locked destination is worth a new try. */
		const val LOCKED_MS = 7L * 24 * 60 * 60 * 1000
		const val TRUSTED_ARRIVALS = 2
		private const val SAME_PLACE = 1.0
		private const val MIN_TIMES = 5
		private const val MAX_TIMES = 9
		private val TICKS_RANGE = 1..1_200

		/** The locked list from the disk: known destinations with a time. */
		fun normalizeLocked(value: Map<String, Long>?): MutableMap<String, Long> =
			// Gson writes explicit JSON nulls into non-null fields, so read them as nullable, untyped values.
			(value as Map<*, *>?).orEmpty().entries.mapNotNull { (id, at) -> if (id is String && known(id) && at is Long && at > 0L) id to at else null }
				.toMap(LinkedHashMap())

		/** The measured values from the disk: known destinations with sane numbers. */
		fun normalizeLearned(value: Map<String, LearnedWarp>?): MutableMap<String, LearnedWarp> {
			val result = LinkedHashMap<String, LearnedWarp>()
			for ((id, entry) in (value as Map<*, *>?).orEmpty()) {
				if (id !is String || !known(id) || entry !is LearnedWarp) continue
				if (!entry.x.isFinite() || !entry.y.isFinite() || !entry.z.isFinite() || !entry.yaw.isFinite() || !entry.pitch.isFinite()) continue
				val times: List<*>? = entry.ticks
				val lobby: String? = entry.lobby
				entry.arrivals = entry.arrivals.coerceAtLeast(0)
				entry.ticks = times.orEmpty().filterIsInstance<Int>().filter { it in TICKS_RANGE }.takeLast(MAX_TIMES).toMutableList()
				entry.lobby = lobby.takeIf { it == LearnedWarp.SAME_LOBBY || it == LearnedWarp.NEW_LOBBY }.orEmpty()
				result[id] = entry
			}
			return result
		}

		private fun known(id: String): Boolean = Warps.all.any { it.id == id }
	}
}
