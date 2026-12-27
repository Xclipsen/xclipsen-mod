package de.xclipsen.ircbridge.autominer

/**
 * What a run does about the Glacite Mineshaft portal it found (la 2026-12-25; pure, times in ms): it walks there, waits for the
 * player and, once the portal is gone or the player is back from the shaft, walks back to where it mined. The owner walks and
 * tells [tick] what it sees; places are feet cells.
 */
internal class PortalTrip {
	enum class Phase {
		NONE,
		/** The chat named a portal, its hologram is not there yet. */
		LOOKING,
		GOING,
		/** At the portal, hands off. */
		WAITING,
		/** The player went through it: the shaft is theirs. */
		AWAY,
	}

	enum class Step { NOT_FOUND, SET_OUT, ARRIVED, GONE }

	var phase = Phase.NONE
		private set
	private var sinceMs = 0L
	private var seenMs = 0L

	/** The run stands still for the portal or walks to it. */
	val isActive: Boolean get() = phase != Phase.NONE

	fun reset() {
		phase = Phase.NONE
	}

	fun found(nowMs: Long) {
		phase = Phase.LOOKING
		sinceMs = nowMs
	}

	/** One tick with the portal in sight or not ([visible]) and the feet [there] or not; what just happened, or null. */
	fun tick(nowMs: Long, visible: Boolean, there: Boolean): Step? {
		if (visible) seenMs = nowMs
		return when (phase) {
			Phase.NONE, Phase.AWAY -> null
			Phase.LOOKING -> when {
				visible -> turn(Phase.GOING, Step.SET_OUT)
				nowMs - sinceMs >= LOOK_MS -> turn(Phase.NONE, Step.NOT_FOUND)
				else -> null
			}
			Phase.GOING, Phase.WAITING -> when {
				nowMs - seenMs >= GONE_MS -> turn(Phase.NONE, Step.GONE)
				phase == Phase.GOING && there -> turn(Phase.WAITING, Step.ARRIVED)
				else -> null
			}
		}
	}

	/** Another world while the portal was there: the player went through it. */
	fun entered() {
		phase = Phase.AWAY
	}

	private fun turn(to: Phase, step: Step): Step {
		phase = to
		return step
	}

	private companion object {
		/** The portal's hologram follows the chat line at once; without one the run mines on. */
		const val LOOK_MS = 5_000L
		/** Out of sight this long it is gone, not just between two entity updates. */
		const val GONE_MS = 2_000L
	}
}
