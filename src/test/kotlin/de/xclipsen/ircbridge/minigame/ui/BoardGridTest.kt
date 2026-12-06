package de.xclipsen.ircbridge.minigame.ui

import kotlin.test.Test
import kotlin.test.assertEquals

class BoardGridTest {
	@Test
	fun `fit picks the largest cell that fits and centres the grid`() {
		val grid = BoardGrid(3, 3, gap = 2)
		grid.fit(10, 20, 200, 100, maxCell = 48)
		assertEquals(32, grid.cellSize) // (100 - 2 * 2) / 3
		assertEquals(100, grid.height)
		assertEquals(20, grid.top)
		assertEquals(10 + (200 - 100) / 2, grid.left)
	}

	@Test
	fun `fit respects the maximum and minimum cell size`() {
		val grid = BoardGrid(2, 2, gap = 0)
		grid.fit(0, 0, 1_000, 1_000, maxCell = 40)
		assertEquals(40, grid.cellSize)
		grid.fit(0, 0, 4, 4, maxCell = 40, minCell = 6)
		assertEquals(6, grid.cellSize)
	}

	@Test
	fun `cellAt maps points to row-major indices and misses gaps`() {
		val grid = BoardGrid(3, 2, gap = 2)
		grid.fit(0, 0, 34, 22, maxCell = 10)
		assertEquals(10, grid.cellSize)
		assertEquals(0, grid.cellAt(0, 0))
		assertEquals(2, grid.cellAt(33, 9))
		assertEquals(4, grid.cellAt(15, 15))
		assertEquals(-1, grid.cellAt(10, 5)) // gap between columns 0 and 1
		assertEquals(-1, grid.cellAt(34, 5))
		assertEquals(-1, grid.cellAt(-0.5, 0.0))
		assertEquals(0, grid.columnAt(10, 5)) // a gap counts towards the column on its left
		assertEquals(1, grid.columnAt(12, 5))
		assertEquals(grid.cellLeft(1), grid.cellLeftOf(4))
		assertEquals(grid.cellTop(1), grid.cellTopOf(4))
	}
}
