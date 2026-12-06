package de.xclipsen.ircbridge.minigame.games.minesweeper

import kotlin.math.floor

/**
 * Where the minefield sits inside the solo screen's board area. [fit] picks the largest cell size in
 * `minCell..maxCell` and centres the field. When even the smallest readable cells do not fit (Expert in a small
 * window), that axis becomes a viewport filling the area that the player pans with the wheel, by dragging or by
 * moving the keyboard cursor. Pure geometry in GUI pixels; cells are indexed `row * cols + col`.
 */
internal class MinesweeperLayout(private val gap: Int = 1) {
	var cols: Int = 1
		private set
	var rows: Int = 1
		private set
	var cellSize: Int = 1
		private set

	/** The visible part of the field; equals the field's bounds on axes that need no panning. */
	var viewLeft: Int = 0
		private set
	var viewTop: Int = 0
		private set
	var viewRight: Int = 0
		private set
	var viewBottom: Int = 0
		private set

	var scrollX: Int = 0
		private set
	var scrollY: Int = 0
		private set
	var maxScrollX: Int = 0
		private set
	var maxScrollY: Int = 0
		private set

	val stride: Int get() = cellSize + gap
	val contentWidth: Int get() = cols * cellSize + (cols - 1) * gap
	val contentHeight: Int get() = rows * cellSize + (rows - 1) * gap
	val viewWidth: Int get() = viewRight - viewLeft
	val viewHeight: Int get() = viewBottom - viewTop
	val scrollable: Boolean get() = maxScrollX > 0 || maxScrollY > 0

	/** Fits a [cols] × [rows] field into the area, keeping [padding] free around it for the frame. */
	fun fit(cols: Int, rows: Int, left: Int, top: Int, width: Int, height: Int, padding: Int, minCell: Int, maxCell: Int) {
		this.cols = cols.coerceAtLeast(1)
		this.rows = rows.coerceAtLeast(1)
		val innerWidth = (width - padding * 2).coerceAtLeast(1)
		val innerHeight = (height - padding * 2).coerceAtLeast(1)
		val byWidth = (innerWidth - (this.cols - 1) * gap) / this.cols
		val byHeight = (innerHeight - (this.rows - 1) * gap) / this.rows
		cellSize = minOf(byWidth, byHeight, maxCell).coerceAtLeast(minCell.coerceAtLeast(1))
		if (contentWidth <= innerWidth) {
			viewLeft = left + (width - contentWidth) / 2
			viewRight = viewLeft + contentWidth
		} else {
			viewLeft = left + padding
			viewRight = viewLeft + innerWidth
		}
		if (contentHeight <= innerHeight) {
			viewTop = top + (height - contentHeight) / 2
			viewBottom = viewTop + contentHeight
		} else {
			viewTop = top + padding
			viewBottom = viewTop + innerHeight
		}
		maxScrollX = (contentWidth - viewWidth).coerceAtLeast(0)
		maxScrollY = (contentHeight - viewHeight).coerceAtLeast(0)
		scrollTo(scrollX, scrollY)
	}

	fun scrollTo(x: Int, y: Int) {
		scrollX = x.coerceIn(0, maxScrollX)
		scrollY = y.coerceIn(0, maxScrollY)
	}

	fun scrollBy(dx: Int, dy: Int) = scrollTo(scrollX + dx, scrollY + dy)

	fun cellLeft(col: Int): Int = viewLeft - scrollX + col * stride

	fun cellTop(row: Int): Int = viewTop - scrollY + row * stride

	fun cellLeftOf(index: Int): Int = cellLeft(index % cols)

	fun cellTopOf(index: Int): Int = cellTop(index / cols)

	fun viewContains(x: Double, y: Double): Boolean = x >= viewLeft && x < viewRight && y >= viewTop && y < viewBottom

	/**
	 * The cell under a point of the visible field, or -1. The gap after a cell counts towards that cell, so a click
	 * on a grid line is never lost.
	 */
	fun cellAt(x: Double, y: Double): Int {
		if (!viewContains(x, y)) return -1
		val col = ((floor(x).toInt() - viewLeft + scrollX) / stride).coerceAtMost(cols - 1)
		val row = ((floor(y).toInt() - viewTop + scrollY) / stride).coerceAtMost(rows - 1)
		return row * cols + col
	}

	/** First and last column (row) that are at least partly visible; used to skip cells outside the viewport. */
	fun firstVisibleCol(): Int = (scrollX / stride).coerceIn(0, cols - 1)

	fun lastVisibleCol(): Int = ((scrollX + viewWidth - 1) / stride).coerceIn(0, cols - 1)

	fun firstVisibleRow(): Int = (scrollY / stride).coerceIn(0, rows - 1)

	fun lastVisibleRow(): Int = ((scrollY + viewHeight - 1) / stride).coerceIn(0, rows - 1)

	/** Pans just enough that [index] is fully visible with [margin] pixels to the viewport edge where possible. */
	fun ensureVisible(index: Int, margin: Int = cellSize / 2) {
		val left = (index % cols) * stride
		val top = (index / cols) * stride
		var x = scrollX
		var y = scrollY
		if (left - x < margin) x = left - margin
		if (left + cellSize - x > viewWidth - margin) x = left + cellSize - viewWidth + margin
		if (top - y < margin) y = top - margin
		if (top + cellSize - y > viewHeight - margin) y = top + cellSize - viewHeight + margin
		scrollTo(x, y)
	}
}
