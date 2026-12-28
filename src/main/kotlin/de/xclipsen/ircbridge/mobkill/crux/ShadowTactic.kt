package de.xclipsen.ircbridge.mobkill.crux

/**
 * The Shadow digs in when it is down to [HEALTH] and hit once more, which does nothing: it follows the player underground about as fast as one
 * sprints, its tag at the height of the ground, comes up three times where the player just was, 60 s each, and is back 5 to 6 s later. Both who were caught on
 * the videos ran past within a block of it at the first time. So the feet leave with that very hit, away from it, and run on in a loop
 * until it is up again.
 */
internal class ShadowTactic : PhaseTactic(HEALTH, LIMIT_TICKS) {
	/** How high its tag hovers over the ground when it is up. */
	private var usual = Double.NaN
	private var bumpsBefore = 0
	private var hasDug = false
	private var upSince = -1L

	/** The tag follows it into the ground. */
	private fun isDown(view: MobView): Boolean = view.mobHeight != null && !usual.isNaN() && view.mobHeight <= usual - DUG_BLOCKS

	override fun shows(view: MobView): Boolean {
		if (ripeTick >= 0 && isDown(view)) return true
		if (view.mobHeight != null) usual = if (usual.isNaN()) view.mobHeight else usual + (view.mobHeight - usual) * SMOOTH
		return false
	}

	/** The next hit that counts makes it dig. If that one missed, or was not it, the next one again. */
	override fun starts(view: MobView, ago: Long): Boolean = view.lastHit >= ripeTick + COUNTS_TICKS

	/** The hit it began with hurt it after all. */
	private fun isHurt(view: MobView): Boolean = ripeTick >= 0 && view.health != null && view.health < ripeHealth

	override fun begin(view: MobView) {
		bumpsBefore = view.bumps
		hasDug = isDown(view)
		upSince = -1L
	}

	override fun isOver(view: MobView, elapsed: Long): Boolean {
		if (isDown(view)) {
			hasDug = true
			upSince = -1L
		} else if (upSince < 0) {
			upSince = view.tick
		}
		if (elapsed >= BLIND_TICKS || isHurt(view)) {
			wasNone = !hasDug
			return true
		}
		// Whether it dug cannot be told: the time has to do.
		if (view.mobHeight == null || usual.isNaN()) return false
		if (!hasDug) {
			wasNone = elapsed >= DIG_TICKS
			return wasNone
		}
		val up = view.tick - upSince
		return upSince >= 0 && if (view.bumps - bumpsBefore >= BUMPS) up >= UP_TICKS / 2 else elapsed >= SHORTEST_TICKS && up >= UP_TICKS
	}

	override fun dodge(view: MobView, elapsed: Long): MobOrder = MobOrder.Run

	companion object {
		/** It dug in with 71 to 75 left and not with 98 and more (videos); with 23 a hit it has 79 then. A guess in between. */
		const val HEALTH = 85.0

		/** A click so long after the tag fell counts: one hit in 9 to 13 ticks does (videos). */
		private const val COUNTS_TICKS = 10L

		/** Its tag sinks from a block above its head to the ground (videos): at least so far. A guess. */
		const val DUG_BLOCKS = 0.9
		private const val SMOOTH = 0.1

		/** It sinks 3 to 10 ticks after the hit (videos), and a reserve for the way there and back. */
		const val DIG_TICKS = 24L
		const val BUMPS = 3

		/** Up for so long it is up for good; whether it shows itself at a bump is not known. */
		const val UP_TICKS = 10L

		/** Digging, the first bump after 13 ticks at the earliest, two more in 31 to 35 each, back 10 later (videos): never sooner. */
		const val SHORTEST_TICKS = 85L

		/** Back 5 to 6 s after it dug in (videos), and a reserve. */
		const val BLIND_TICKS = 160L
		const val LIMIT_TICKS = 240L
	}
}
