package de.xclipsen.ircbridge.minigame.ui

import kotlin.math.floor

/**
 * Layout and hit testing for a rectangular board of [cols] × [rows] square cells, centred in the area a
 * [de.xclipsen.ircbridge.minigame.client.BoardView] receives. Cell indices follow the engines:
 * `index = row * cols + col`, row 0 at the top. All coordinates are GUI pixels of the screen.
 *
 * Call [fit] from `layout()`; read [left], [top], [cellSize] and the cell helpers while rendering.
 */
class BoardGrid(cols: Int, rows: Int, private val gap: Int = 2) {
	var cols: Int = cols
		private set
	var rows: Int = rows
		private set
	var left: Int = 0
		private set
	var top: Int = 0
		private set
	var cellSize: Int = 0
		private set

	val width: Int get() = cols * cellSize + (cols - 1) * gap
	val height: Int get() = rows * cellSize + (rows - 1) * gap
	val right: Int get() = left + width
	val bottom: Int get() = top + height
	val cellCount: Int get() = cols * rows

	/** Changes the dimensions (e.g. a board size option); call [fit] again afterwards. */
	fun resize(cols: Int, rows: Int) {
		this.cols = cols.coerceAtLeast(1)
		this.rows = rows.coerceAtLeast(1)
	}

	/**
	 * Picks the largest cell size in [minCell]..[maxCell] that fits the area and centres the grid in it. When even
	 * [minCell] does not fit, the grid still uses [minCell] and overflows symmetrically (the screen clips it).
	 */
	fun fit(areaLeft: Int, areaTop: Int, areaWidth: Int, areaHeight: Int, maxCell: Int = 48, minCell: Int = 6) {
		val byWidth = (areaWidth - (cols - 1) * gap) / cols
		val byHeight = (areaHeight - (rows - 1) * gap) / rows
		cellSize = minOf(byWidth, byHeight, maxCell).coerceAtLeast(minCell)
		left = areaLeft + (areaWidth - width) / 2
		top = areaTop + (areaHeight - height) / 2
	}

	fun cellLeft(col: Int): Int = left + col * (cellSize + gap)

	fun cellTop(row: Int): Int = top + row * (cellSize + gap)

	fun cellLeftOf(index: Int): Int = cellLeft(index % cols)

	fun cellTopOf(index: Int): Int = cellTop(index / cols)

	fun centerXOf(index: Int): Int = cellLeftOf(index) + cellSize / 2

	fun centerYOf(index: Int): Int = cellTopOf(index) + cellSize / 2

	/** The cell under the cursor, or -1 (also for the gaps between cells). */
	fun cellAt(mouseX: Double, mouseY: Double): Int = cellAt(floor(mouseX).toInt(), floor(mouseY).toInt())

	fun cellAt(mouseX: Int, mouseY: Int): Int {
		if (cellSize <= 0 || mouseX < left || mouseY < top) return -1
		val stride = cellSize + gap
		val col = (mouseX - left) / stride
		val row = (mouseY - top) / stride
		if (col >= cols || row >= rows) return -1
		if ((mouseX - left) % stride >= cellSize || (mouseY - top) % stride >= cellSize) return -1
		return row * cols + col
	}

	/** The column under the cursor ignoring rows, e.g. for Connect Four; -1 outside. */
	fun columnAt(mouseX: Int, mouseY: Int): Int {
		if (cellSize <= 0 || mouseX < left || mouseX >= right || mouseY < top || mouseY >= bottom) return -1
		return ((mouseX - left) / (cellSize + gap)).coerceAtMost(cols - 1)
	}

	fun contains(mouseX: Int, mouseY: Int): Boolean = mouseX in left until right && mouseY in top until bottom
}
