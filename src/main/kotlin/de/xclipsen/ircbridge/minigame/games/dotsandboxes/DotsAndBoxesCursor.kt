package de.xclipsen.ircbridge.minigame.games.dotsandboxes

import de.xclipsen.ircbridge.minigame.games.dotsandboxes.logic.DotsAndBoxesGeometry

/**
 * The keyboard cursor, which always sits on one line. Arrows move it to the next parallel line in that direction
 * (stopping at the border), so the grid of horizontal and the grid of vertical lines each read like a plain grid;
 * [rotate] swaps between them by pivoting the line around its top or left dot.
 */
internal class DotsAndBoxesCursor {
	var line = -1
		private set

	// The last rotation, so rotating twice always returns to the starting line, also at the border.
	private var rotatedFrom = -1
	private var rotatedTo = -1

	/** Puts the cursor on [line], e.g. the line under the mouse when the keyboard takes over. */
	fun place(line: Int) {
		this.line = line
		rotatedTo = -1
	}

	/** Keeps the cursor on the board; a new or resized board starts in the middle. */
	fun ensureOn(geometry: DotsAndBoxesGeometry) {
		if (line !in 0 until geometry.lineCount) place(centerLine(geometry))
	}

	fun move(geometry: DotsAndBoxesGeometry, dx: Int, dy: Int) {
		ensureOn(geometry)
		val size = geometry.size
		val row = geometry.lineRow(line)
		val col = geometry.lineCol(line)
		place(
			if (geometry.isHorizontal(line)) {
				geometry.horizontal((row + dy).coerceIn(0, size), (col + dx).coerceIn(0, size - 1))
			} else {
				geometry.vertical((row + dy).coerceIn(0, size - 1), (col + dx).coerceIn(0, size))
			},
		)
	}

	/** Horizontal ↔ vertical around the line's first dot; at the bottom or right border the turn goes up or left. */
	fun rotate(geometry: DotsAndBoxesGeometry) {
		ensureOn(geometry)
		if (line == rotatedTo && rotatedFrom in 0 until geometry.lineCount) {
			swap(rotatedFrom)
			return
		}
		val size = geometry.size
		val row = geometry.lineRow(line)
		val col = geometry.lineCol(line)
		swap(
			if (geometry.isHorizontal(line)) {
				geometry.vertical(row.coerceAtMost(size - 1), col)
			} else {
				geometry.horizontal(row, col.coerceAtMost(size - 1))
			},
		)
	}

	private fun swap(target: Int) {
		rotatedFrom = line
		rotatedTo = target
		line = target
	}

	companion object {
		/** The top side of the middle box (left of the middle on even sizes). */
		fun centerLine(geometry: DotsAndBoxesGeometry): Int = geometry.horizontal(geometry.size / 2, (geometry.size - 1) / 2)
	}
}
