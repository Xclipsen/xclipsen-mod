package de.xclipsen.ircbridge.minigame.games.rps

import de.xclipsen.ircbridge.XclipsenMotion

/**
 * The timeline of the Rock Paper Scissors arena. A resolved round plays out as: both cards bob twice ("rock, paper,
 * scissors…"), the opponent's card flips face-up, the winner's card punches out and the loser's dims, the result
 * holds for a moment, then both cards turn over to the next round. Picking the next choice cuts the hold short, but
 * never below [RESULT_MIN_MILLIS] after the flip, so a quick player still sees every result.
 *
 * Timestamps are set once per snapshot change ([update]); [advance] derives the frame's phase and progress values
 * from them without allocating. 0 means idle, so a screen opened mid-game shows everything settled.
 */
internal class RockPaperScissorsMotion {
	enum class Phase {
		/** Both cards bob before the reveal; the opponent's card is still face-down. */
		BUILD_UP,

		/** The opponent's card turns face-up; [flip] runs from 0 (back) to 1 (face). */
		FLIP,

		/** Both choices visible with the outcome; also the resting state of a finished match. */
		RESULT,

		/** Both cards turn over from the result to the next round; [reset] runs from 0 to 1. */
		RESET,

		/** The running round: your pick (or the empty slot) and the opponent's face-down card. */
		CURRENT,
	}

	private var revealedRound = NONE
	private var revealAt = 0L
	private var buildUpMillis = 0L
	private var minePopsOnReveal = false
	private var theirsPopsOnReveal = false

	/** When your choice of the running round appeared (pending or confirmed). */
	private var minePopAt = 0L

	/** When the opponent locked in this round. */
	private var readyAt = 0L

	var phase: Phase = Phase.CURRENT
		private set

	/** 0..1..0 height of the build-up bob. */
	var bob: Float = 0f
		private set

	/** Eased 0..1 turn of the opponent's card during [Phase.FLIP]. */
	var flip: Float = 1f
		private set

	/** Eased 0..1 strength of the outcome styling (winner's halo, loser's dimming) after the flip. */
	var result: Float = 1f
		private set

	/** 0..1..0 extra size of the winner's card right after the flip. */
	var punch: Float = 0f
		private set

	/** Eased 0..1 turn of both cards during [Phase.RESET]. */
	var reset: Float = 1f
		private set

	/** True until the reveal's flip is done: the newest history chip and score pip wait for it. */
	val hidesNewest: Boolean get() = phase == Phase.BUILD_UP || phase == Phase.FLIP

	/** The resolved round is on display: settled, or in the first half of turning over. */
	val showsResult: Boolean get() = phase == Phase.RESULT || (phase == Phase.RESET && reset < 0.5f)

	fun clear() {
		revealedRound = NONE
		revealAt = 0L
		buildUpMillis = 0L
		minePopsOnReveal = false
		theirsPopsOnReveal = false
		minePopAt = 0L
		readyAt = 0L
		phase = Phase.CURRENT
	}

	/** Starts the animations for what changed from [before] to [after]; [decided] when the match is over now. */
	fun update(before: RockPaperScissorsView, after: RockPaperScissorsView, decided: Boolean, nowMillis: Long) {
		val last = after.last
		if (after.resolved > before.resolved && last != null) {
			revealedRound = last.number
			revealAt = nowMillis
			// The match screen announces the winner at once, so the deciding round flips without the build-up.
			buildUpMillis = if (decided) 0L else BUILD_UP_MILLIS
			minePopsOnReveal = before.myChoice == null
			theirsPopsOnReveal = !before.opponentReady
			readyAt = 0L
		}
		if (before.myChoice == null && after.myChoice != null) minePopAt = nowMillis
		if (!before.opponentReady && after.opponentReady) readyAt = nowMillis
	}

	/** Computes this frame's [phase] and progress values; [finished] when the match is no longer active. */
	fun advance(view: RockPaperScissorsView, finished: Boolean, nowMillis: Long) {
		val last = view.last
		bob = 0f
		flip = 1f
		reset = 1f
		if (revealAt == 0L || last == null || last.number != revealedRound) {
			phase = if (finished && last != null) Phase.RESULT else Phase.CURRENT
			result = 1f
			punch = 0f
			return
		}
		val flipStart = revealAt + buildUpMillis
		val flipEnd = flipStart + FLIP_MILLIS
		result = XclipsenMotion.easeOutCubic(XclipsenMotion.progress(flipEnd, XclipsenMotion.STANDARD_MILLIS, nowMillis))
		punch = if (nowMillis < flipEnd) 0f else XclipsenMotion.pulse((nowMillis - flipEnd).coerceAtMost(PUNCH_MILLIS), PUNCH_MILLIS)
		when {
			nowMillis < flipStart -> {
				phase = Phase.BUILD_UP
				bob = XclipsenMotion.pulse(nowMillis - revealAt, BOB_MILLIS)
				flip = 0f
			}
			nowMillis < flipEnd -> {
				phase = Phase.FLIP
				flip = XclipsenMotion.easeInOutQuad(XclipsenMotion.progress(flipStart, FLIP_MILLIS, nowMillis))
			}
			finished -> phase = Phase.RESULT
			else -> {
				val holdEnd = holdEnd(view, flipEnd)
				phase = when {
					nowMillis < holdEnd -> Phase.RESULT
					nowMillis < holdEnd + FLIP_MILLIS -> Phase.RESET
					else -> Phase.CURRENT
				}
				if (phase == Phase.RESET) reset = XclipsenMotion.easeInOutQuad(XclipsenMotion.progress(holdEnd, FLIP_MILLIS, nowMillis))
			}
		}
	}

	/** Scale of your card while it pops in: when your pick appears, or with a reveal of a pick that was never shown. */
	fun minePop(nowMillis: Long): Float {
		val start = when (phase) {
			Phase.CURRENT -> minePopAt
			Phase.BUILD_UP, Phase.FLIP, Phase.RESULT -> if (minePopsOnReveal) revealAt else 0L
			Phase.RESET -> 0L
		}
		return XclipsenMotion.lerp(POP_FROM, 1f, XclipsenMotion.easeOutBack(XclipsenMotion.progress(start, XclipsenMotion.STANDARD_MILLIS, nowMillis)))
	}

	/**
	 * 0..~1.1: the opponent's "ready" check popping in when they lock in, or with a reveal that resolved the round
	 * straight from "choosing"; 1 when settled.
	 */
	fun readyPop(nowMillis: Long): Float {
		val start = when (phase) {
			Phase.BUILD_UP, Phase.FLIP -> if (theirsPopsOnReveal) revealAt else 0L
			else -> readyAt
		}
		return XclipsenMotion.easeOutBack(XclipsenMotion.progress(start, XclipsenMotion.STANDARD_MILLIS, nowMillis))
	}

	/** 0..~1.1: the newest score pip popping in after the flip; 1 when settled. */
	fun pipPop(nowMillis: Long): Float {
		if (revealAt == 0L) return 1f
		return XclipsenMotion.easeOutBack(XclipsenMotion.progress(revealAt + buildUpMillis + FLIP_MILLIS, XclipsenMotion.STANDARD_MILLIS, nowMillis))
	}

	/** The result stays [RESULT_HOLD_MILLIS], or until you pick again but at least [RESULT_MIN_MILLIS]. */
	private fun holdEnd(view: RockPaperScissorsView, flipEnd: Long): Long {
		val full = flipEnd + RESULT_HOLD_MILLIS
		if (view.myChoice == null || minePopAt < revealAt) return full
		return minePopAt.coerceIn(flipEnd + RESULT_MIN_MILLIS, full)
	}

	companion object {
		private const val NONE = -1

		/** Two bobs of [BOB_MILLIS]. */
		const val BOB_MILLIS = 160L
		const val BUILD_UP_MILLIS = BOB_MILLIS * 2

		/** One card turning over. */
		const val FLIP_MILLIS = XclipsenMotion.STANDARD_MILLIS

		/** How long a result stays on the table when you do not pick again. */
		const val RESULT_HOLD_MILLIS = 1_400L

		/** The shortest time a result stays visible after the flip when you have already picked again. */
		const val RESULT_MIN_MILLIS = XclipsenMotion.SLOW_MILLIS

		const val PUNCH_MILLIS = 300L
		const val POP_FROM = 0.6f
	}
}
