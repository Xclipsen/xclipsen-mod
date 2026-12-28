package de.xclipsen.ircbridge.mobkill.crux

/**
 * The Volt stands still and cannot be hurt once it is down to [HEALTH]: three times lightning strikes around it, 60 s each. The head it wears tells.
 * The feet leave its circle at once, other mobs outside are next, and it is finished when it wears another head again.
 */
internal class VoltTactic : PhaseTactic(HEALTH, LIMIT_TICKS) {
	private var radius = RADIUS + RESERVE
	private var struck = 0
	private var sawLightning = false

	override fun shows(view: MobView): Boolean = isStriking(view.texture)

	override fun begin(view: MobView) {
		sawLightning = false
		struck = view.losses
	}

	override fun isOver(view: MobView, elapsed: Long): Boolean {
		if (isStriking(view.texture)) sawLightning = true
		if (sawLightning) return elapsed >= PHASE_TICKS && view.texture != null && !isStriking(view.texture)
		return elapsed >= PHASE_TICKS + UNSEEN_TICKS
	}

	override fun dodge(view: MobView, elapsed: Long): MobOrder {
		if (view.losses > struck) {
			struck = view.losses
			// Struck at the rim or outside it: the circle is wider than SkyHanni has it.
			val distance = Bearings.distance(view.x, view.z, view.mobX, view.mobZ)
			if (distance >= RADIUS) radius = (maxOf(radius, distance) + RESERVE).coerceAtMost(MOST_RADIUS)
		}
		return MobOrder.KeepAway(view.mobX, view.mobZ, radius)
	}

	companion object {
		/** One forum post; the fourth hit of 23. */
		const val HEALTH = 69.0

		/** SkyHanni's danger circle. One player thinks the lightning strikes everywhere, four others walk away and are fine. */
		const val RADIUS = 7.0

		/** On top of it, a guess. */
		const val RESERVE = 3.0
		private const val MOST_RADIUS = 16.0

		/** SkyHanni's length of the phase, 12 s. */
		const val PHASE_TICKS = 240L

		/** Longer when the head never told: then only the health began it. */
		private const val UNSEEN_TICKS = 40L

		private const val LIGHTNING = "e1b1bfb536b6416b26a283d2d8ad4b1771bbe5b76896e2727d5e833bc894982d"

		/** Its friendly head is 7aea6251…, the hostile one 8f9ede97… (SkyHanni). */
		fun isStriking(texture: String?): Boolean = texture == LIGHTNING
	}
}
