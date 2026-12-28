package de.xclipsen.ircbridge.mobkill.crux

/**
 * The Shadow burrows after three hits, follows the player and comes up three times where it gets close or the player slows down: 60 s
 * each. "If you constantly run away they won't get you", so the feet run on in a loop until it came up three times and shows its tag, or
 * shows that for a while.
 */
internal class ShadowTactic : PhaseTactic(HEALTH, RUN_LIMIT_TICKS) {
	private var bumpsBefore = 0
	private var bumps = 0
	private var signTick = 0L
	private var wasGone = false
	private var backSince = -1L

	/** Its tag vanished before it could show the last hit. Once it was up again that means it is dead. */
	override fun shows(view: MobView): Boolean = isArmed && view.health == null

	override fun begin(view: MobView) {
		bumpsBefore = view.bumps
		bumps = view.bumps
		signTick = view.tick
		wasGone = false
		backSince = -1L
	}

	override fun isOver(view: MobView, elapsed: Long): Boolean {
		if (view.bumps > bumps) {
			bumps = view.bumps
			signTick = view.tick
		}
		if (view.health == null) {
			wasGone = true
			backSince = -1L
			// Not a sign of it any more: somebody else killed it, or it lost the track.
			return view.tick - signTick >= NO_SIGN_TICKS
		}
		if (backSince < 0) backSince = view.tick
		return view.bumps - bumpsBefore >= BUMPS || (wasGone && elapsed >= SHORTEST_TICKS && view.tick - backSince >= BACK_TICKS)
	}

	override fun dodge(view: MobView, elapsed: Long): MobOrder = MobOrder.Run

	companion object {
		/** "After three hits" (wiki, forum); no guide names the health. 125 less three hits of 22 is 59, less two of 23 is 79. */
		const val HEALTH = 59.0

		/** Wiki and forum. */
		const val BUMPS = 3

		/** Whether its tag shows for a moment at every bump is not known: back for so long it is up for good. A guess. */
		const val BACK_TICKS = 20L
		const val SHORTEST_TICKS = 60L

		/** Nothing seen or heard of it for so long: it is gone. A guess. */
		const val NO_SIGN_TICKS = 300L

		/** Running costs nothing but the time, and nobody tells how long it goes on: a guess. */
		const val RUN_LIMIT_TICKS = 700L
	}
}
