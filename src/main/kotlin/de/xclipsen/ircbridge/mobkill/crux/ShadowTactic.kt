package de.xclipsen.ircbridge.mobkill.crux

/**
 * The Shadow digs in when it is down to [HEALTH] and hit once more, which does nothing: it follows the player underground about as fast as one
 * sprints, comes up three times where the player just was, 60 s each, and is back 7 to 8 s later. The ground breaks open over it all that time,
 * with particles and sounds, and nothing else around it does that: that tells when it is down, whoever hit it. So the feet leave with that very
 * hit, away from it, and run on in a loop until it is up again; if the ground stays whole it was not that hit, and the next one is.
 */
internal class ShadowTactic : PhaseTactic(HEALTH, LIMIT_TICKS) {
	private var bumpsBefore = 0
	private var hasDug = false

	/** When it dug in, or -1. It does so once. */
	private var firstDig = -1L

	/** When it last came up for good. */
	private var upTick = Long.MIN_VALUE / 2

	private fun isDown(view: MobView): Boolean = view.digTick >= 0 && view.tick - view.digTick < QUIET_TICKS

	override fun shows(view: MobView): Boolean = isDown(view) && view.digTick - upTick > SETTLE_TICKS && (view.health == null || view.health <= HEALTH) &&
		(firstDig < 0 || view.tick - firstDig <= LIMIT_TICKS)

	/** The next hit that counts makes it dig. If that one missed, or was not it, the next one again. */
	override fun starts(view: MobView, ago: Long): Boolean = view.lastHit >= ripeTick + COUNTS_TICKS

	/** The hit it began with hurt it after all. */
	private fun isHurt(view: MobView): Boolean = ripeTick >= 0 && view.health != null && view.health < ripeHealth

	override fun begin(view: MobView) {
		bumpsBefore = view.bumps
		hasDug = false
	}

	override fun isOver(view: MobView, elapsed: Long): Boolean {
		if (isDown(view) && view.digTick - upTick > SETTLE_TICKS) {
			hasDug = true
			if (firstDig < 0) firstDig = view.tick
		}
		if (!hasDug) {
			wasNone = elapsed >= DIG_TICKS || isHurt(view)
			return wasNone
		}
		val isUp = isHurt(view) || if (view.bumps - bumpsBefore >= BUMPS) view.tick - view.bumpTick >= UP_TICKS else !isDown(view)
		if (isUp) upTick = view.tick
		return isUp
	}

	override fun dodge(view: MobView, elapsed: Long): MobOrder = MobOrder.Run

	companion object {
		/** It dug in with 71 to 75 left and not with 98 and more (videos), and at 79 (la, 23 a hit). A guess in between. */
		const val HEALTH = 85.0

		/** A click so long after the tag fell counts: one hit in 9 to 13 ticks does (videos). */
		private const val COUNTS_TICKS = 10L

		/** The ground breaks open 10 ticks after the hit (la); without that by now it does not dig. */
		const val DIG_TICKS = 18L

		/** Down it breaks the ground every tick or two; a bump may be a pause of 10. */
		const val QUIET_TICKS = 20L

		/** What still flies about after it is up is no digging. */
		const val SETTLE_TICKS = 30L

		/** 52, 95 and 139 ticks after the hit (la). */
		const val BUMPS = 3

		/** It clicks, comes up 5 ticks later and is out of the ground 10 after that (la). */
		const val UP_TICKS = 15L
		const val LIMIT_TICKS = 240L
	}
}
