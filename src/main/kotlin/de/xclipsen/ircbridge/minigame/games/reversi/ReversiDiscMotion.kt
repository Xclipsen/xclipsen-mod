package de.xclipsen.ircbridge.minigame.games.reversi

import de.xclipsen.ircbridge.XclipsenMotion
import kotlin.math.abs

/**
 * Start times of the disc animations, one slot per cell, so a reply that lands while the previous move is still
 * flipping does not cut that move short. A placed disc pops in; the discs it turns flip over in a wave running
 * outward from it, one ring of cells per [STAGGER_MILLIS]. Rendering only reads the slots, so nothing allocates.
 */
internal class ReversiDiscMotion {
	private val placedAt = LongArray(ReversiView.CELLS)
	private val flipAt = LongArray(ReversiView.CELLS)

	fun clear() {
		placedAt.fill(0L)
		flipAt.fill(0L)
	}

	/** Pops in every disc of a fresh board one after another. */
	fun popIn(board: IntArray, nowMillis: Long) {
		clear()
		var order = 0
		for (cell in board.indices) {
			if (board[cell] >= 0) placedAt[cell] = nowMillis + order++ * STAGGER_MILLIS
		}
	}

	/**
	 * Starts the animation of a disc placed on [cell] that turned the discs in [flipped]; returns when the last flip
	 * ends. Without [pop] the disc stands at once, e.g. when it was already on screen as the pending move's ghost.
	 */
	fun startMove(cell: Int, flipped: Long, nowMillis: Long, pop: Boolean = true): Long {
		placedAt[cell] = if (pop) nowMillis else 0L
		flipAt[cell] = 0L
		var settled = nowMillis + XclipsenMotion.STANDARD_MILLIS
		var remaining = flipped
		while (remaining != 0L) {
			val target = remaining.countTrailingZeroBits()
			remaining = remaining and (remaining - 1)
			val start = nowMillis + FLIP_DELAY_MILLIS + (ringDistance(cell, target) - 1) * STAGGER_MILLIS
			flipAt[target] = start
			placedAt[target] = 0L
			settled = maxOf(settled, start + XclipsenMotion.STANDARD_MILLIS)
		}
		return settled
	}

	/** Size factor of a disc popping in: 0 before it starts, a slight overshoot, then 1 for good. */
	fun placeScale(cell: Int, nowMillis: Long): Float {
		val start = placedAt[cell]
		if (start == 0L) return 1f
		if (nowMillis < start) return 0f
		val progress = XclipsenMotion.progress(start, XclipsenMotion.STANDARD_MILLIS, nowMillis)
		return XclipsenMotion.lerp(POP_START_SCALE, 1f, XclipsenMotion.easeOutBack(progress))
	}

	/** Eased flip progress of [cell]: 0 while it waits for the wave, 1 when it is not flipping (any more). */
	fun flipProgress(cell: Int, nowMillis: Long): Float =
		XclipsenMotion.easeInOutQuad(XclipsenMotion.progress(flipAt[cell], XclipsenMotion.STANDARD_MILLIS, nowMillis))

	private fun ringDistance(from: Int, to: Int): Int {
		val size = ReversiView.SIZE
		return maxOf(abs(from / size - to / size), abs(from % size - to % size)).coerceAtLeast(1)
	}

	private companion object {
		/** Flips start once the placed disc has nearly landed. */
		const val FLIP_DELAY_MILLIS = XclipsenMotion.FAST_MILLIS
		const val STAGGER_MILLIS = 45L
		const val POP_START_SCALE = 0.4f
	}
}
