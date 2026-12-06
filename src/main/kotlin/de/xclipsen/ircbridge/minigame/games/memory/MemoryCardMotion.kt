package de.xclipsen.ircbridge.minigame.games.memory

import de.xclipsen.ircbridge.XclipsenMotion
import kotlin.math.sqrt

/**
 * Animation state of the Memory table, updated once per snapshot change and read every frame. All times are
 * [XclipsenMotion.now] milliseconds; 0 means idle, so a screen opened mid-game shows everything settled.
 *
 * A card that turns face-down keeps showing its face until the mismatch it belonged to has been visible for
 * [MISMATCH_HOLD_MILLIS]: against the computer the next flip arrives after only ~350 ms, too soon to memorise the
 * second card. The view stays authoritative; only the picture lags behind.
 */
internal class MemoryCardMotion {
	private val upAt = LongArray(CAPACITY)
	private val downAt = LongArray(CAPACITY)
	private val ghostValue = IntArray(CAPACITY) { NONE }
	private val matchedAt = LongArray(CAPACITY)
	private var dealAt = 0L
	private var mismatchAt = 0L

	/** The latest scored pair's "+1": the card it rises from, the scoring seat and when it starts. */
	var scoreCard: Int = NONE
		private set
	var scoreSeat: Int = NONE
		private set
	private var scoreAt = 0L

	fun clear() {
		upAt.fill(0L)
		downAt.fill(0L)
		ghostValue.fill(NONE)
		matchedAt.fill(0L)
		dealAt = 0L
		mismatchAt = 0L
		scoreCard = NONE
		scoreSeat = NONE
		scoreAt = 0L
	}

	/** A fresh table: the cards are dealt in a diagonal wave from the top-left corner. */
	fun deal(nowMillis: Long) {
		clear()
		dealAt = nowMillis
	}

	/** Starts the animations for everything that changed from [before] to [after]. */
	fun update(before: MemoryView, after: MemoryView, nowMillis: Long) {
		if (before.count != after.count || after.count > CAPACITY) {
			clear()
			return
		}
		// Colour changes wait until the card that caused them has turned face-up.
		val flipEnd = nowMillis + FLIP_MILLIS
		if (after.showsMismatch && !before.revealed.contentEquals(after.revealed)) mismatchAt = flipEnd
		for (card in 0 until after.count) {
			val wasUp = before.cards[card] >= 0
			val isUp = after.cards[card] >= 0
			if (!wasUp && isUp) {
				// A card still showing its face from a held mismatch needs no second turn; a confirmed online flip
				// continues from where its pending ghost was frozen.
				upAt[card] = when {
					showsGhost(card, nowMillis) -> 0L
					card == before.pendingCard -> nowMillis - PENDING_HEAD_START_MILLIS
					else -> nowMillis
				}
				downAt[card] = 0L
				ghostValue[card] = NONE
			} else if (wasUp && !isUp) {
				ghostValue[card] = before.cards[card]
				downAt[card] = maxOf(nowMillis, mismatchAt + MISMATCH_HOLD_MILLIS)
				upAt[card] = 0L
			}
			if (before.matchedBy[card] < 0 && after.matchedBy[card] >= 0) matchedAt[card] = flipEnd
		}
		val pair = after.lastPair
		if (pair != null && pair.matched && !pair.sameAs(before.lastPair) && after.matchedBy[pair.second] == pair.seat) {
			scoreCard = pair.second
			scoreSeat = pair.seat
			scoreAt = flipEnd
		}
	}

	/** Eased progress 0..1 of [card] turning face-up; 1 when idle. */
	fun flipUp(card: Int, nowMillis: Long): Float =
		XclipsenMotion.easeInOutQuad(XclipsenMotion.progress(upAt[card], FLIP_MILLIS, nowMillis))

	/** The value a face-down card still shows (held after a mismatch, or turning over), or -1. */
	fun ghost(card: Int, nowMillis: Long): Int = if (showsGhost(card, nowMillis)) ghostValue[card] else NONE

	/** Eased progress 0..1 of a [ghost] card turning face-down; 0 while it is still held. */
	fun flipDown(card: Int, nowMillis: Long): Float =
		XclipsenMotion.easeInOutQuad(XclipsenMotion.progress(downAt[card], FLIP_MILLIS, nowMillis))

	/** 0..1: how far a newly matched card has taken on its owner's colour; 1 when idle. */
	fun matched(card: Int, nowMillis: Long): Float =
		XclipsenMotion.easeOutCubic(XclipsenMotion.progress(matchedAt[card], XclipsenMotion.SLOW_MILLIS, nowMillis))

	/** 0..1: the red edge of the newest mismatch fading in once its second card has turned. */
	fun mismatch(nowMillis: Long): Float =
		XclipsenMotion.easeOutCubic(XclipsenMotion.progress(mismatchAt, XclipsenMotion.FAST_MILLIS, nowMillis))

	/** Scale of the card at [col], [row] while the table is dealt: 0 before its turn, then popping in. */
	fun dealScale(col: Int, row: Int, nowMillis: Long): Float {
		if (dealAt == 0L) return 1f
		val progress = XclipsenMotion.progress(dealAt + (col + row) * DEAL_STAGGER_MILLIS, XclipsenMotion.STANDARD_MILLIS, nowMillis)
		return if (progress >= 1f) 1f else XclipsenMotion.easeOutBack(progress)
	}

	/** Linear progress 0..1 of the "+1" above [scoreCard], or -1 while none is showing. */
	fun scoreProgress(nowMillis: Long): Float {
		if (scoreCard == NONE || nowMillis < scoreAt) return -1f
		val progress = XclipsenMotion.progress(scoreAt, SCORE_MILLIS, nowMillis)
		return if (progress >= 1f) -1f else progress
	}

	private fun showsGhost(card: Int, nowMillis: Long): Boolean = ghostValue[card] != NONE && nowMillis < downAt[card] + FLIP_MILLIS

	companion object {
		const val NONE = -1
		const val CAPACITY = MemoryView.MAX_SIDE * MemoryView.MAX_SIDE

		/** One card turning over. */
		const val FLIP_MILLIS = XclipsenMotion.STANDARD_MILLIS

		/** How far (eased, 0..1) a flip awaiting the server is drawn turned while it waits. */
		const val PENDING_TURN = 0.225f

		/** Linear flip time at which [XclipsenMotion.easeInOutQuad] reaches [PENDING_TURN] (its first half is 2t²). */
		val PENDING_HEAD_START_MILLIS = (FLIP_MILLIS * sqrt(PENDING_TURN / 2f)).toLong()

		/** How long a mismatch stays readable before it may turn face-down. */
		const val MISMATCH_HOLD_MILLIS = 1_000L

		/** Delay between neighbouring diagonals while dealing; a 6×6 table is dealt in under half a second. */
		const val DEAL_STAGGER_MILLIS = 22L

		const val SCORE_MILLIS = XclipsenMotion.SLOW_MILLIS * 2
	}
}
