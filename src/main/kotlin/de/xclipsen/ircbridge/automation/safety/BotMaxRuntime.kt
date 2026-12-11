package de.xclipsen.ircbridge.automation.safety

/**
 * Max Runtime of a bot: the limit in minutes comes from the bot's own option (0 = off; the Hideonleaf macro's
 * `HideonleafMacroOptions.maxRuntimeMinutes`). The run time is wall-clock time since the start, so screens and waits
 * count too. Once it reaches the limit the bot winds down (no new target or route) and stops at the next safe moment,
 * never mid-air, mid-teleport, mid-fight or with the sneak held; at the latest [GRACE_MS] after the limit it stops
 * anyway (a [BotStopCause.END]). Pure, so the decision is testable.
 */
internal object BotMaxRuntime {
	enum class Decision {
		/** Below the limit, or no limit. */
		RUN,
		/** Limit reached, no safe moment yet: finish or drop what is running, start nothing new. */
		WIND_DOWN,
		/** Limit reached and safe to stop now. */
		STOP,
		/** No safe moment within [GRACE_MS] after the limit: stop anyway. */
		FORCE_STOP,
	}

	/** How long after the limit the bot still waits for a safe moment. */
	const val GRACE_MS = 60_000L

	private const val MINUTE_MS = 60_000L

	/** What to do [elapsedMs] after the start with a limit of [limitMinutes] (0 or less is off); see [safeToStop]. */
	fun decide(elapsedMs: Long, limitMinutes: Int, safeToStop: Boolean): Decision {
		if (limitMinutes <= 0) return Decision.RUN
		val limitMs = limitMinutes * MINUTE_MS
		return when {
			elapsedMs < limitMs -> Decision.RUN
			safeToStop -> Decision.STOP
			elapsedMs >= limitMs + GRACE_MS -> Decision.FORCE_STOP
			else -> Decision.WIND_DOWN
		}
	}

	/**
	 * A safe moment to stop: no risky state of the bot is running ([busy]: a fight, a teleport or warp in flight, the
	 * Hideonleaf bot's escape, entry, fall guard or levitation), the player stands still on the ground, and the sneak is
	 * not held (an edge may need it).
	 */
	fun safeToStop(busy: Boolean, standingStill: Boolean, sneakHeld: Boolean): Boolean = !busy && standingStill && !sneakHeld

	/** Milliseconds left until the limit (0 once reached), or null when there is no limit. */
	fun remainingMs(elapsedMs: Long, limitMinutes: Int): Long? =
		if (limitMinutes <= 0) null else (limitMinutes * MINUTE_MS - elapsedMs).coerceAtLeast(0L)

	/** [remainingMs] for the status line: `1h 05m`, `12m 30s`, `45s`. */
	fun remainingText(remainingMs: Long): String {
		val seconds = remainingMs.coerceAtLeast(0L) / 1000L
		return when {
			seconds >= 3600L -> "${seconds / 3600L}h ${twoDigits((seconds / 60L) % 60L)}m"
			seconds >= 60L -> "${seconds / 60L}m ${twoDigits(seconds % 60L)}s"
			else -> "${seconds}s"
		}
	}

	private fun twoDigits(value: Long): String = value.toString().padStart(2, '0')

	/** Stop reason once [limitMinutes] are reached. */
	fun reason(limitMinutes: Int): String = "max runtime reached ($limitMinutes min)"
}
