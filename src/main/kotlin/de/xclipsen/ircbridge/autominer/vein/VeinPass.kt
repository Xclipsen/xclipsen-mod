package de.xclipsen.ircbridge.autominer.vein

/**
 * One pass along a [VeinLine], in one direction until [shouldTurn] says to work back (pure). The owner turns it ([turn]);
 * the ore counts come from the map's live blocks, so ore that grew back on the way counts again. A place the feet do not get
 * past shortens the line on that side ([endBefore]) until [open].
 */
internal class VeinPass(private val map: VeinMap, private val line: VeinLine) {
	/** 1 while `s` grows, -1 on the way back. */
	var direction = 1
		private set

	/** The part of the line the pass uses. */
	var from = 0.0
		private set
	var to = line.length
		private set
	val isShortened: Boolean get() = from > 0.0 || to < line.length

	fun turn() {
		direction = -direction
	}

	/** Blocks of line left from [s] on to the end of the pass. */
	fun room(s: Double): Double = if (direction > 0) to - s else s - from

	/** The feet do not get on at [s]: the pass ends a little before it and turns. */
	fun endBefore(s: Double) {
		if (direction > 0) to = (s - CUT_MARGIN).coerceAtLeast(from) else from = (s + CUT_MARGIN).coerceAtMost(to)
		turn()
	}

	/** The whole line again. */
	fun open() {
		from = 0.0
		to = line.length
	}

	/** Live ore in reach of the line from [s] on, the blocks beside the player included. */
	fun ahead(s: Double): Int = count { along -> direction * (along - s) > -BESIDE }

	/** Live ore in reach of the line that lies behind [s]. */
	fun behind(s: Double): Int = count { along -> direction * (along - s) <= -BESIDE }

	/**
	 * At the end, with next to nothing ahead and far more behind, or with nothing left but behind. Feet that stand turn a
	 * little earlier: what is left of the way is in reach from here. Never on a line too short to walk.
	 */
	fun shouldTurn(s: Double, standing: Boolean = false): Boolean {
		if (to - from < MIN_LENGTH) return false
		if (room(s) <= if (standing) minOf(STANDING_MARGIN, (to - from) / 3) else END_MARGIN) return true
		val ahead = ahead(s)
		if (ahead >= FEW_AHEAD) return false
		return behind(s) >= if (ahead == 0) 1 else maxOf(ENOUGH_BEHIND, MUCH_MORE_BEHIND * ahead)
	}

	private inline fun count(place: (Double) -> Boolean): Int {
		var count = 0
		// A block out of the line's reach has no place on it (NaN) and is on neither side.
		for (block in 0 until line.blocks) {
			if (!map.isAlive(block)) continue
			val along = line.along(block)
			if (along >= from - BESIDE && along <= to + BESIDE && place(along)) count++
		}
		return count
	}

	private companion object {
		/** Blocks this far back along the line are still beside the player. */
		const val BESIDE = 2.0
		const val END_MARGIN = 0.3
		const val STANDING_MARGIN = 1.2
		const val CUT_MARGIN = 0.5
		const val MIN_LENGTH = 1.0
		const val FEW_AHEAD = 6
		const val ENOUGH_BEHIND = 12
		const val MUCH_MORE_BEHIND = 3
	}
}
