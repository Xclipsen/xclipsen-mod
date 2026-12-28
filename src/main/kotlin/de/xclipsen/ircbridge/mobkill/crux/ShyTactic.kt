package de.xclipsen.ircbridge.mobkill.crux

/**
 * The Shy cannot be hurt for about 3 s once it is down to [HEALTH] and hit once more: that hit does nothing, a moment later one of four lines
 * shows above its tag, and with the end of that line it takes 60 s from everyone who looks its way. The view turns to the other side as soon as the line is there,
 * level, and follows the Shy, which moves meanwhile; the feet go a few blocks off. It turns back when the line is gone.
 *
 * No other Shy in its phase within [RANGE] may be looked at either, whoever fights it: [CruxFights] sees to that at any time.
 */
internal class ShyTactic : PhaseTactic(HEALTH, LINE_LIMIT_TICKS) {
	/** When one of the lines was last seen, or -1. */
	private var lineTick = -1L

	/** Where it turned to. */
	private var turned: Float? = null

	override fun shows(view: MobView): Boolean = view.names.any { isLine(it.text) && Bearings.distance(it.x, it.z, view.mobX, view.mobZ) <= OWN_LINE }

	/** The line tells, and leaves two seconds. Only when it is not there long after it should be: turn anyway, the names may have changed. */
	override fun starts(view: MobView, ago: Long): Boolean = ago >= NO_LINE_TICKS && view.lastHit - ripeTick >= COUNTS_TICKS

	override fun begin(view: MobView) {
		lineTick = -1L
		turned = null
	}

	override fun isOver(view: MobView, elapsed: Long): Boolean {
		if (lines(view).isNotEmpty()) lineTick = view.tick
		return if (lineTick >= 0) view.tick - lineTick >= QUIET_TICKS else elapsed >= UNSEEN_TICKS
	}

	override fun dodge(view: MobView, elapsed: Long): MobOrder {
		val away = Bearings.away(view.x, view.z, lines(view).map { it.x to it.z } + (view.mobX to view.mobZ), turned ?: view.yaw)
		turned = away[0]
		return MobOrder.Avert(away[0], away[1], view.mobX, view.mobZ, STEP_AWAY)
	}

	private fun lines(view: MobView): List<NameAt> = view.names.filter { isLine(it.text) && Bearings.distance(view.x, view.z, it.x, it.z) <= RANGE }

	companion object {
		/** One forum post; on the videos it was over at 60 and less, and not yet at 83 and more. */
		const val HEALTH = 82.0

		/** So near a line counts. SkyHanni warns from 8 blocks on, the distance the server checks is not known: 8 and a reserve. */
		const val RANGE = 12.0

		/** Look at least so many degrees past a Shy in its phase. On the videos 58 to 65 were safe twice and 3 cost 60 s; nothing is known in between. */
		const val SAFE_DEGREES = 80.0

		/** The line hangs over its own Shy. */
		private const val OWN_LINE = 2.5

		/** The feet go so far from it; whether the distance matters is not known. */
		const val STEP_AWAY = 4.0

		/** The line came 12 to 17 ticks after the hit that took it below the mark (videos), and a reserve. */
		const val NO_LINE_TICKS = 24L

		/** A click so long after a hit that counted counts itself (videos: 9 to 13 ticks). */
		private const val COUNTS_TICKS = 10L

		/** The look is checked in the moment the line vanishes (videos). Names are read every 5 ticks. */
		const val QUIET_TICKS = 6L

		/** Over by then when no line was seen: from the hit on it takes 3 s (videos), and a reserve. */
		const val UNSEEN_TICKS = 80L

		/** The line shows for 40 to 46 ticks (videos). One that shows so long is stuck. */
		const val LINE_LIMIT_TICKS = 200L

		/** Its four lines, exact names of an entity of its own (wiki, SkyHanni, videos). For a frame or two before that it is called "Armor Stand": too short to be of use. */
		private val LINES = setOf("Don't look at me!", "Look away!", "Eek!", "I'm ugly! :(")

		fun isLine(text: String): Boolean = LINES.any { it.equals(text.trim(), ignoreCase = true) }
	}
}
