package de.xclipsen.ircbridge.minigame.games.snake.logic

/**
 * Speed levels: the snake starts at level 1 and gets faster every [LENGTH_PER_LEVEL] cells it grows, up to
 * [MAX_LEVEL]. The step times start relaxed (about 6 cells per second) and flatten out near 12 cells per second,
 * which still leaves time to react on a 20-cell board.
 */
object SnakeSpeed {
	const val LENGTH_PER_LEVEL: Int = 5

	private val STEP_MILLIS = intArrayOf(170, 155, 142, 130, 120, 111, 103, 96, 90, 85)

	val MAX_LEVEL: Int = STEP_MILLIS.size

	fun level(length: Int): Int =
		(1 + (length - SnakeState.START_LENGTH).coerceAtLeast(0) / LENGTH_PER_LEVEL).coerceAtMost(MAX_LEVEL)

	/** Time per cell at [level]. */
	fun stepMillis(level: Int): Int = STEP_MILLIS[level.coerceIn(1, MAX_LEVEL) - 1]

	/** Cells the snake still has to grow (apples to eat) until the next level, or null at the top speed. */
	fun growthToNextLevel(length: Int): Int? {
		val level = level(length)
		if (level == MAX_LEVEL) return null
		return SnakeState.START_LENGTH + level * LENGTH_PER_LEVEL - length
	}
}
