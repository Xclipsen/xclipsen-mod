package de.xclipsen.ircbridge.hideonleaf

/**
 * Whether to wait in the lobby for a killed spot's respawn instead of hopping, once nothing is left to target. Pure:
 * the bot passes the killed spots' expected respawns and whether the scouting already covered the spawn area.
 *
 * The wait used to run as long as any killed spot was due within 6 s, an overdue one counting as due now. After a
 * streak of kills about 9 s apart the spots came due one after the other, so that held for the whole 10 s cap of every
 * idle spell (live 18:43:32: "should respawn in 0.0 s", 200 ticks idle, then the hop). Now one wait is planned when the
 * idle spell begins and ends at its deadline; after a scout only a spot close enough to be seen respawning, due within
 * [SCOUTED_MAX_WAIT_MS], is waited for (respawn delays vary from about 40 to 130 s, so an estimate is only a hint).
 */
internal object HideonleafRespawnWait {
	/** A killed spot's expected respawn: [etaMs] from now (negative: overdue), [distance] horizontally from the player. */
	class Due(val etaMs: Long, val distance: Double)

	/** Milliseconds to wait for a respawn from now, or 0 to hop right away. */
	fun waitMs(dues: List<Due>, scouted: Boolean): Long {
		var best = Long.MAX_VALUE
		for (due in dues) {
			val ok = if (scouted) {
				due.distance <= SEEN_RANGE && due.etaMs in 0..SCOUTED_MAX_WAIT_MS
			} else {
				due.etaMs in -OVERDUE_GRACE_MS..MAX_WAIT_MS
			}
			if (ok && due.etaMs < best) best = due.etaMs
		}
		if (best == Long.MAX_VALUE) return 0L
		return best.coerceAtLeast(0L) + SLACK_MS
	}

	/** Without a scout: a spot due within this long is waited for (as before). */
	const val MAX_WAIT_MS = 6_000L
	/** Without a scout: a spot overdue by up to this long still counts as due now. */
	const val OVERDUE_GRACE_MS = 3_000L
	/** After a scout: only a spot due within this long is waited for. */
	const val SCOUTED_MAX_WAIT_MS = 3_000L
	/** After a scout: only a spot this close (Hideonleafs are tracked to about 56 blocks) is seen when it respawns. */
	const val SEEN_RANGE = 40.0
	/** Time for the respawned Hideonleaf to show up after its expected respawn. */
	const val SLACK_MS = 1_500L
}
