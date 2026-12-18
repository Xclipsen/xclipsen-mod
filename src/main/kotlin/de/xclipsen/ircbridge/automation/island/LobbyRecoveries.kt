package de.xclipsen.ircbridge.automation.island

/**
 * In-lobby recoveries of a bot with Lobby Hopping off (the Hideonleaf bot recovers in place instead of hopping): only
 * the ones of the last [WINDOW_MS] count (a rolling window), so a quiet lobby that needs a recovery now and then never
 * adds up to a stop; more than [MAX_RECOVERIES] within the window stop the run as a failsafe (the lobby keeps failing).
 * Progress (a fight) or a new lobby clears them. Pure timing; the caller passes the clock.
 */
internal class LobbyRecoveries {
	private val times = ArrayDeque<Long>()

	/** Records a recovery at [nowMs]; returns how many lie within the window, this one included. */
	fun record(nowMs: Long): Int {
		prune(nowMs)
		times.addLast(nowMs)
		return times.size
	}

	/** Recoveries within the window at [nowMs]. */
	fun count(nowMs: Long): Int {
		prune(nowMs)
		return times.size
	}

	fun clear() {
		times.clear()
	}

	private fun prune(nowMs: Long) {
		while (times.isNotEmpty() && nowMs - times.first() > WINDOW_MS) times.removeFirst()
	}

	companion object {
		/** More recoveries than this within [WINDOW_MS] stop the run. */
		const val MAX_RECOVERIES = 3
		const val WINDOW_MS = 5 * 60_000L
	}
}
