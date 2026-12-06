package de.xclipsen.ircbridge.minigame.games.checkers

import de.xclipsen.ircbridge.XclipsenMotion
import de.xclipsen.ircbridge.minigame.client.LocalMatch

/**
 * Timing of the last move played out on the board: the piece slides one square (a step) or hops from landing to
 * landing (a jump), each jumped piece fades once the mover has passed over it, and a freshly crowned king's crown
 * pops in on arrival. Holds board indices and clock times only; the board maps them to screen positions.
 */
internal class CheckersMoveAnimation {
	private var startMillis = 0L
	private var segmentMillis = SEGMENT_MILLIS

	var path: IntArray = EMPTY
		private set

	/** The moving piece as it was before the move, so a man that gets crowned travels as a man. */
	var piece: Int = -1
		private set

	/** Jumped squares in path order and the pieces that stood there. */
	var captured: IntArray = EMPTY
		private set
	var capturedPieces: IntArray = EMPTY
		private set

	private var crowned = false

	val destination: Int get() = if (path.isEmpty()) -1 else path[path.size - 1]

	private val segments: Int get() = (path.size - 1).coerceAtLeast(0)

	private val travelMillis: Long get() = segments * segmentMillis

	/** [ownMove] plays the player's own move faster: they know it already, and the computer's reply must not cut it short. */
	fun start(path: IntArray, piece: Int, captured: IntArray, capturedPieces: IntArray, crowned: Boolean, nowMillis: Long, ownMove: Boolean = false) {
		this.path = path
		segmentMillis = if (ownMove && segments > 0) minOf(SEGMENT_MILLIS, OWN_TRAVEL_MILLIS / segments) else SEGMENT_MILLIS
		this.piece = piece
		this.captured = captured
		this.capturedPieces = capturedPieces
		this.crowned = crowned
		startMillis = nowMillis
	}

	fun stop() {
		startMillis = 0L
		path = EMPTY
		captured = EMPTY
		capturedPieces = EMPTY
		piece = -1
		crowned = false
	}

	/** True until the piece has arrived, the captures have faded and the crown has settled. */
	fun running(nowMillis: Long): Boolean {
		if (startMillis <= 0L) return false
		if (nowMillis - startMillis < travelMillis + XclipsenMotion.STANDARD_MILLIS) return true
		stop()
		return false
	}

	/** True while the piece is on its way; the board then hides it on its destination square. */
	fun travelling(nowMillis: Long): Boolean = startMillis > 0L && segments > 0 && nowMillis - startMillis < travelMillis

	/** Index of the path segment the piece is on (`path[i]` to `path[i + 1]`). */
	fun segment(nowMillis: Long): Int {
		val elapsed = (nowMillis - startMillis).coerceAtLeast(0L)
		return (elapsed / segmentMillis).toInt().coerceIn(0, (segments - 1).coerceAtLeast(0))
	}

	/** Linear progress within [segment], 0..1. */
	fun segmentProgress(nowMillis: Long): Float =
		XclipsenMotion.progress(startMillis + segment(nowMillis) * segmentMillis, segmentMillis, nowMillis)

	/** 1 while the jumped piece number [index] still stands, fading to 0 after the mover has passed over it. */
	fun captureVisibility(index: Int, nowMillis: Long): Float {
		val passedAt = startMillis + index * segmentMillis + segmentMillis / 2
		return 1f - XclipsenMotion.progress(passedAt, XclipsenMotion.FAST_MILLIS, nowMillis)
	}

	/** Size of a new king's crown: 0 until arrival, then popping to 1. Always 1 for a piece that was not crowned. */
	fun crownScale(nowMillis: Long): Float {
		if (!crowned) return 1f
		return XclipsenMotion.easeOutBack(XclipsenMotion.progress(startMillis + travelMillis, XclipsenMotion.STANDARD_MILLIS, nowMillis))
	}

	/** When the move has visibly happened (the last capture is gone, the piece has arrived). */
	fun arrivalMillis(): Long = if (startMillis <= 0L) 0L else startMillis + travelMillis

	private companion object {
		val EMPTY = IntArray(0)

		/** One square per standard duration: quick, but every hop of a multi-jump stays readable. */
		const val SEGMENT_MILLIS = XclipsenMotion.STANDARD_MILLIS

		/** An own multi-jump arrives before the computer's earliest reply, which would restart the animation. */
		const val OWN_TRAVEL_MILLIS = LocalMatch.MIN_THINKING_MILLIS - XclipsenMotion.FAST_MILLIS / 2
	}
}
