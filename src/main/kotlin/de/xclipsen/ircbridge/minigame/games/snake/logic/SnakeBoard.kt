package de.xclipsen.ircbridge.minigame.games.snake.logic

/** Size of the playing field, surrounded by walls. Cells are indexed `row * width + col`, row 0 at the top. */
data class SnakeBoard(val width: Int, val height: Int) {
	init {
		require(width in 1..MAX_SIDE && height in 1..MAX_SIDE && width * height >= 2) { "Board size out of range: ${width}x$height" }
	}

	val cells: Int get() = width * height

	fun index(col: Int, row: Int): Int = row * width + col

	fun col(index: Int): Int = index % width

	fun row(index: Int): Int = index / width

	fun contains(col: Int, row: Int): Boolean = col in 0 until width && row in 0 until height

	fun contains(index: Int): Boolean = index in 0 until cells

	/** The cell next to [index] in [direction], or -1 when a wall is in the way. */
	fun neighbour(index: Int, direction: SnakeDirection): Int {
		val col = col(index) + direction.dCol
		val row = row(index) + direction.dRow
		return if (contains(col, row)) index(col, row) else -1
	}

	/** The direction from [from] to the orthogonally adjacent cell [to], or null when they do not touch (e.g. to join body segments). */
	fun direction(from: Int, to: Int): SnakeDirection? = SnakeDirection.entries.firstOrNull { neighbour(from, it) == to }

	companion object {
		const val MAX_SIDE: Int = 64
	}
}
