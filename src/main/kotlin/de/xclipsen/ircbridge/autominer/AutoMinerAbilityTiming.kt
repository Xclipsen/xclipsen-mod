package de.xclipsen.ircbridge.autominer

/**
 * When the Auto Miner may click its pickaxe ability, and what came of a click. Pure, unit-tested.
 *
 * The cooldown the tab list counts down shows whole seconds, so its predicted end runs up to a second early (la's
 * trace, December 2026: 0.45 to 0.95 s before Hypixel's "Pickobulus is now available!"), and Hypixel answers an early
 * click with "This ability is on cooldown for Ns.". So a ready only predicted by the countdown counts after
 * [PREDICTED_READY_MARGIN_MS]; the tab list's "Available" or the chat line count at once. After an early click the
 * bot clicks again once the named seconds have passed ([reclickDelayMs]), at most [MAX_RECLICKS] times per cooldown.
 * A use counts only with Hypixel's "You used your <Ability> Pickaxe Ability!" line.
 */
internal object AutoMinerAbilityTiming {
	enum class Outcome { USED, ON_COOLDOWN, WAIT, FAILED }

	/**
	 * Whether the ability may be clicked at [now]: [ready] and either [confirmed] by the server (tab list or chat), a
	 * prediction that came true [PREDICTED_READY_MARGIN_MS] ago ([readySinceMs]), or a re-click the cooldown line
	 * scheduled ([reclickDue]).
	 */
	fun mayUse(ready: Boolean, confirmed: Boolean, readySinceMs: Long, now: Long, reclickDue: Boolean = false): Boolean =
		ready && (confirmed || reclickDue || now - readySinceMs >= PREDICTED_READY_MARGIN_MS)

	/**
	 * What came of a click [ticksSinceClick] ago: the use line arrived ([usedSinceClick]), the cooldown line did
	 * ([cooldownSeconds], non-null), neither yet ([Outcome.WAIT]) or neither within [timeoutTicks] ([Outcome.FAILED]).
	 */
	fun outcome(usedSinceClick: Boolean, cooldownSeconds: Double?, ticksSinceClick: Long, timeoutTicks: Long): Outcome = when {
		usedSinceClick -> Outcome.USED
		cooldownSeconds != null -> Outcome.ON_COOLDOWN
		ticksSinceClick > timeoutTicks -> Outcome.FAILED
		else -> Outcome.WAIT
	}

	/** When to click again after "This ability is on cooldown for [seconds]s.": right after it ends. */
	fun reclickDelayMs(seconds: Double): Long = (seconds.coerceIn(0.0, MAX_COOLDOWN_SECONDS) * 1000.0).toLong() + RECLICK_EXTRA_MS

	const val PREDICTED_READY_MARGIN_MS = 1_500L
	const val RECLICK_EXTRA_MS = 300L
	const val MAX_RECLICKS = 2
	private const val MAX_COOLDOWN_SECONDS = 600.0
}
