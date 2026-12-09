package de.xclipsen.ircbridge.loot

/**
 * The run clock of a profit tracker: only time while a bot runs counts, and events still count for [lateGraceMs] after a
 * stop (the chat line of the last kill can arrive after it). Callers book the elapsed time it hands back into their
 * tallies. All times are passed in, in epoch ms. Used by the Hideonleaf macro tracker and [ProfitTally].
 */
internal class ActiveClock(private val lateGraceMs: Long = LATE_GRACE_MS) {
	var running = false
		private set
	/** Start of the not yet booked running time (the run start or the last [checkpoint]). */
	private var openSinceMs = 0L
	private var runStartMs = 0L
	private var lastStopMs = 0L

	/** False when already running. */
	fun start(nowMs: Long): Boolean {
		if (running) return false
		running = true
		runStartMs = nowMs
		openSinceMs = nowMs
		return true
	}

	/** The running time not yet booked; 0 when not running. */
	fun stop(nowMs: Long): Long {
		if (!running) return 0L
		val elapsed = checkpoint(nowMs)
		running = false
		lastStopMs = nowMs
		return elapsed
	}

	/** Ends the open stretch now and returns its length for the caller to book (0 when stopped). */
	fun checkpoint(nowMs: Long): Long {
		if (!running) return 0L
		val elapsed = (nowMs - openSinceMs).coerceAtLeast(0L)
		openSinceMs = maxOf(openSinceMs, nowMs)
		return elapsed
	}

	/** Running time not booked yet. */
	fun openMs(nowMs: Long): Long = if (running) (nowMs - openSinceMs).coerceAtLeast(0L) else 0L

	/** Time of the current run, or 0 while stopped. */
	fun currentRunMs(nowMs: Long): Long = if (running) (nowMs - runStartMs).coerceAtLeast(0L) else 0L

	/** Epoch ms of the last stop, 0 before the first (or after [forgetLastStop]). */
	fun lastStopMs(): Long = lastStopMs

	fun acceptsEvents(nowMs: Long): Boolean =
		running || (lastStopMs > 0L && nowMs - lastStopMs in 0L..lateGraceMs)

	/** A tally was cleared: a running run counts as starting now, and late events of an earlier run no longer count. */
	fun restartTally(nowMs: Long) {
		if (running) runStartMs = nowMs
		lastStopMs = 0L
	}

	companion object {
		const val LATE_GRACE_MS = 15_000L
	}
}

/** Rates of the profit HUDs; their number formats are [de.xclipsen.ircbridge.TrackerFormat]'s. */
internal object ProfitMath {
	/** Below this much bot time rates are not shown: one early kill would read as hundreds per hour. */
	const val MIN_RATE_MS = 60_000L

	fun perHour(amount: Double, activeMs: Long): Double? =
		if (activeMs < MIN_RATE_MS) null else amount * 3_600_000.0 / activeMs

	fun perKill(amount: Double, kills: Long): Double? = if (kills <= 0L) null else amount / kills
}
