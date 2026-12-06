package de.xclipsen.ircbridge.minigame.games.ultimatettt

/**
 * Geometry of the big board: nine 3×3 boards with one-pixel lines between their cells and wider gaps between the
 * boards, which also hold the active-board outline. The shared BoardGrid only knows uniform gaps, so this layout
 * places the 9×9 cells itself. Indices are engine indices (`board * 9 + cell`), coordinates GUI pixels.
 */
internal class UltimateTicTacToeLayout {
	var left = 0
		private set
	var top = 0
		private set
	var cellSize = 0
		private set
	var boardGap = 0
		private set

	/** The board outline's width and its distance from the board's cells; both fit inside half a [boardGap]. */
	var outlineWidth = 1
		private set
	var outlineOffset = 0
		private set

	/** Room between the outer boards and the frame edge. */
	var padding = 0
		private set

	val boardSize: Int get() = cellSize * 3 + CELL_GAP * 2
	val size: Int get() = boardSize * 3 + boardGap * 2
	val right: Int get() = left + size
	val bottom: Int get() = top + size

	/** How far a board or cell outline sits outside the outlined cells. */
	val ring: Int get() = outlineOffset + outlineWidth

	/** Picks the largest cell size whose framed board fits the area and centres the board in it. */
	fun fit(areaLeft: Int, areaTop: Int, areaWidth: Int, areaHeight: Int) {
		val available = minOf(areaWidth, areaHeight)
		var cell = MAX_CELL
		while (cell > MIN_CELL && framedSize(cell) > available) cell--
		cellSize = cell
		boardGap = gapFor(cell)
		outlineWidth = outlineWidthFor(boardGap)
		outlineOffset = outlineOffsetFor(boardGap)
		padding = outlineOffset + outlineWidth + FRAME_MARGIN
		left = areaLeft + (areaWidth - size) / 2
		top = areaTop + (areaHeight - size) / 2
	}

	fun cellLeft(index: Int): Int = lineStart(left, COLUMN[index])

	fun cellTop(index: Int): Int = lineStart(top, ROW[index])

	fun cellCenterX(index: Int): Float = cellLeft(index) + cellSize / 2f

	fun cellCenterY(index: Int): Float = cellTop(index) + cellSize / 2f

	fun boardLeft(board: Int): Int = lineStart(left, board % 3 * 3)

	fun boardTop(board: Int): Int = lineStart(top, board / 3 * 3)

	fun boardCenterX(board: Int): Float = boardLeft(board) + boardSize / 2f

	fun boardCenterY(board: Int): Float = boardTop(board) + boardSize / 2f

	/**
	 * The cell under the point, or -1 in the gaps between boards and outside. The line below and right of a cell
	 * counts as that cell, so the hover does not flicker while the mouse crosses a board.
	 */
	fun indexAt(x: Int, y: Int): Int {
		val column = lineAt(x - left)
		val row = lineAt(y - top)
		return if (column < 0 || row < 0) -1 else indexOf(column, row)
	}

	private fun lineAt(offset: Int): Int {
		if (offset < 0 || cellSize <= 0) return -1
		val major = offset / (boardSize + boardGap)
		val within = offset - major * (boardSize + boardGap)
		if (major > 2 || within >= boardSize) return -1
		return major * 3 + (within / (cellSize + CELL_GAP)).coerceAtMost(2)
	}

	/** Left (or top) edge of grid column (or row) [line] 0..8. */
	private fun lineStart(origin: Int, line: Int): Int {
		val major = line / 3
		return origin + line * cellSize + (line - major) * CELL_GAP + major * boardGap
	}

	companion object {
		const val CELL_GAP = 1
		const val MAX_CELL = 28
		const val MIN_CELL = 4
		private const val FRAME_MARGIN = 2
		private const val GAP_SHARE = 0.3f
		private const val MIN_GAP = 3
		private const val MAX_GAP = 8

		/** Grid column and row (0..8, row 0 at the top) of every engine index. */
		val COLUMN = IntArray(UltimateTicTacToeView.CELLS) { index -> index / 9 % 3 * 3 + index % 9 % 3 }
		val ROW = IntArray(UltimateTicTacToeView.CELLS) { index -> index / 9 / 3 * 3 + index % 9 / 3 }
		private val INDEX = IntArray(UltimateTicTacToeView.CELLS).also { table ->
			for (index in table.indices) table[ROW[index] * 9 + COLUMN[index]] = index
		}

		/** The engine index at grid [column] and [row] (both 0..8). */
		fun indexOf(column: Int, row: Int): Int = INDEX[row * 9 + column]

		private fun gapFor(cell: Int): Int = Math.round(cell * GAP_SHARE).coerceIn(MIN_GAP, MAX_GAP)

		// Two neighbouring outlines (free choice) must fit into one gap side by side.
		private fun outlineWidthFor(gap: Int): Int = if (gap >= 5) 2 else 1

		private fun outlineOffsetFor(gap: Int): Int = if (gap >= (outlineWidthFor(gap) + 1) * 2) 1 else 0

		private fun framedSize(cell: Int): Int {
			val gap = gapFor(cell)
			val margin = outlineOffsetFor(gap) + outlineWidthFor(gap) + FRAME_MARGIN
			return (cell * 3 + CELL_GAP * 2) * 3 + gap * 2 + margin * 2
		}
	}
}
