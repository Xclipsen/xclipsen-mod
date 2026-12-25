package de.xclipsen.ircbridge.autominer.vein

/**
 * One pass along a [VeinLine], in one direction until [shouldTurn] says to work back (pure). The owner turns it ([turn]);
 * the ore counts come from the map's live blocks, so ore that grew back on the way counts again.
 */
internal class VeinPass(private val map: VeinMap, private val line: VeinLine) {
	/** 1 while `s` grows, -1 on the way back. */
	var direction = 1
		private set

	fun turn() {
		direction = -direction
	}

	/** Live ore in reach of the line from [s] on, the blocks beside the player included. */
	fun ahead(s: Double): Int = count { along -> direction * (along - s) > -BESIDE }

	/** Live ore in reach of the line that lies behind [s]. */
	fun behind(s: Double): Int = count { along -> direction * (along - s) <= -BESIDE }

	/** At the end, or with next to nothing ahead and far more behind. Never on a line too short to walk. */
	fun shouldTurn(s: Double): Boolean {
		if (line.length < MIN_LENGTH) return false
		if (if (direction > 0) s >= line.length - END_MARGIN else s <= END_MARGIN) return true
		val ahead = ahead(s)
		return ahead < FEW_AHEAD && behind(s) >= maxOf(ENOUGH_BEHIND, MUCH_MORE_BEHIND * ahead)
	}

	private inline fun count(place: (Double) -> Boolean): Int {
		var count = 0
		// A block out of the line's reach has no place on it (NaN) and is on neither side.
		for (block in 0 until line.blocks) if (map.isAlive(block) && place(line.along(block))) count++
		return count
	}

	private companion object {
		/** Blocks this far back along the line are still beside the player. */
		const val BESIDE = 2.0
		const val END_MARGIN = 0.3
		const val MIN_LENGTH = 1.0
		const val FEW_AHEAD = 6
		const val ENOUGH_BEHIND = 12
		const val MUCH_MORE_BEHIND = 3
	}
}
