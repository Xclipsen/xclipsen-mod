package de.xclipsen.ircbridge.mobkill.crux

/**
 * The Shy cannot be hurt for some seconds once it is down to [HEALTH], shows one of four lines instead of, or beside, its tag, and at the
 * end takes 60 s from everyone who looks its way. The server only knows where the player looks, so the view turns to the other side at
 * once, level, and the feet go a few blocks that way. It turns back when the line is gone for a moment and the tag shows again.
 *
 * No other Shy in its phase within [RANGE] may be looked at either, whoever fights it: [CruxFights] sees to that at any time.
 */
internal class ShyTactic : PhaseTactic(HEALTH, LIMIT_TICKS) {
	/** When one of the lines was last seen, or -1. */
	private var lineTick = -1L

	/** Where it turned to. */
	private var turned: Float? = null

	override fun shows(view: MobView): Boolean = view.names.any { isLine(it.text) && Bearings.distance(it.x, it.z, view.mobX, view.mobZ) <= OWN_LINE }

	override fun begin(view: MobView) {
		lineTick = -1L
		turned = null
	}

	override fun isOver(view: MobView, elapsed: Long): Boolean {
		if (lines(view).isNotEmpty()) lineTick = view.tick
		if (elapsed < SHORTEST_TICKS) return false
		if (lineTick >= 0 && view.tick - lineTick < QUIET_TICKS) return false
		return (lineTick >= 0 && view.health != null) || elapsed >= UNSEEN_TICKS
	}

	override fun dodge(view: MobView, elapsed: Long): MobOrder {
		val away = Bearings.away(view.x, view.z, lines(view).map { it.x to it.z } + (view.mobX to view.mobZ), turned ?: view.yaw)
		turned = away[0]
		return MobOrder.Avert(away[0], away[1], view.mobX, view.mobZ, STEP_AWAY)
	}

	private fun lines(view: MobView): List<NameAt> = view.names.filter { isLine(it.text) && Bearings.distance(view.x, view.z, it.x, it.z) <= RANGE }

	companion object {
		/** One forum post; at 23 damage it is the second hit, and a third one still lands. */
		const val HEALTH = 82.0

		/** So near a line counts. SkyHanni warns from 8 blocks on, the distance the server checks is not known: 8 and a reserve. */
		const val RANGE = 12.0

		/** Look at least so many degrees past a Shy in its phase. Not known: "even slightly in their general direction" costs. To be measured. */
		const val SAFE_DEGREES = 90.0

		/** The line hangs over its own Shy. */
		private const val OWN_LINE = 2.5

		/** The feet go so far from it; whether the distance matters is not known. */
		const val STEP_AWAY = 4.0

		/** "Several seconds" (wiki), 5 s (a guide of 2023): no phase is over sooner than this. */
		const val SHORTEST_TICKS = 40L

		/** The look is checked a little before the ding that ends it: turn back only when the line is gone for so long. */
		const val QUIET_TICKS = 10L

		/** Over by then when no line was seen, or no tag came back: 5 s and a reserve of 3. */
		const val UNSEEN_TICKS = 160L

		/** Its four lines, exact names of an entity (wiki, SkyHanni). */
		private val LINES = setOf("Don't look at me!", "Look away!", "Eek!", "I'm ugly! :(")

		fun isLine(text: String): Boolean = LINES.any { it.equals(text.trim(), ignoreCase = true) }
	}
}
