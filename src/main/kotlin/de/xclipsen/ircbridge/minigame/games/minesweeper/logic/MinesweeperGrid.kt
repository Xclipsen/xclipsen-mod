package de.xclipsen.ircbridge.minigame.games.minesweeper.logic

/** The classic difficulties. [id] is permanent: it keys the best times in the account progress. */
enum class MinesweeperVariant(val id: String, val label: String, val grid: MinesweeperGrid) {
	BEGINNER("beginner", "Beginner", MinesweeperGrid(9, 9, 10)),
	INTERMEDIATE("intermediate", "Intermediate", MinesweeperGrid(16, 16, 40)),
	EXPERT("expert", "Expert", MinesweeperGrid(30, 16, 99));

	companion object {
		val DEFAULT: MinesweeperVariant = BEGINNER

		fun fromId(id: String): MinesweeperVariant? = entries.firstOrNull { it.id == id }
	}
}

/** Size and mine count of a minefield. Cells are indexed `row * width + col`, row 0 at the top. */
data class MinesweeperGrid(val width: Int, val height: Int, val mines: Int) {
	init {
		require(width in 1..MAX_SIDE && height in 1..MAX_SIDE) { "Grid size out of range: ${width}x$height" }
		require(mines in 0 until width * height) { "A grid needs at least one safe cell: $mines mines on ${width * height} cells" }
	}

	val cells: Int get() = width * height

	val safeCells: Int get() = cells - mines

	private val neighbourTable: Array<IntArray> = Array(width * height) { index ->
		val col = index % width
		val row = index / width
		buildList {
			for (dRow in -1..1) for (dCol in -1..1) {
				if ((dRow != 0 || dCol != 0) && contains(col + dCol, row + dRow)) add(index(col + dCol, row + dRow))
			}
		}.toIntArray()
	}

	fun index(col: Int, row: Int): Int = row * width + col

	fun col(index: Int): Int = index % width

	fun row(index: Int): Int = index / width

	fun contains(col: Int, row: Int): Boolean = col in 0 until width && row in 0 until height

	fun contains(index: Int): Boolean = index in 0 until cells

	/** The 3, 5 or 8 surrounding cells of [index] in row-major order. */
	fun neighbours(index: Int): List<Int> = neighbourTable[index].asList()

	internal fun neighbourArray(index: Int): IntArray = neighbourTable[index]

	companion object {
		const val MAX_SIDE: Int = 64
	}
}
