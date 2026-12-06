package de.xclipsen.ircbridge.minigame.games.minesweeper

import de.xclipsen.ircbridge.minigame.games.minesweeper.logic.MinesweeperGrid
import de.xclipsen.ircbridge.minigame.games.minesweeper.logic.MinesweeperState
import de.xclipsen.ircbridge.minigame.games.minesweeper.logic.MinesweeperVariant
import kotlin.math.abs
import kotlin.math.max
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

class MinesweeperGridTest {
	@Test
	fun variantsMatchTheClassicDifficulties() {
		assertEquals(MinesweeperGrid(9, 9, 10), MinesweeperVariant.BEGINNER.grid)
		assertEquals(MinesweeperGrid(16, 16, 40), MinesweeperVariant.INTERMEDIATE.grid)
		assertEquals(MinesweeperGrid(30, 16, 99), MinesweeperVariant.EXPERT.grid)
		assertEquals(MinesweeperVariant.BEGINNER, MinesweeperVariant.DEFAULT)
		for (variant in MinesweeperVariant.entries) {
			// Ids key the account's best times (MinigameProgress.VARIANT).
			assertTrue(Regex("^[A-Za-z0-9_]{1,24}$").matches(variant.id), variant.id)
			assertEquals(variant, MinesweeperVariant.fromId(variant.id))
		}
		assertNull(MinesweeperVariant.fromId("Beginner"))
		assertNull(MinesweeperVariant.fromId("custom"))
	}

	@Test
	fun indexesRowMajorFromTheTopLeft() {
		val grid = MinesweeperVariant.EXPERT.grid
		assertEquals(480, grid.cells)
		assertEquals(381, grid.safeCells)
		assertEquals(31, grid.index(1, 1))
		for (index in 0 until grid.cells) assertEquals(index, grid.index(grid.col(index), grid.row(index)))
		assertTrue(grid.contains(29, 15))
		assertTrue(!grid.contains(30, 0) && !grid.contains(0, 16) && !grid.contains(-1, 0))
		assertTrue(grid.contains(479) && !grid.contains(480) && !grid.contains(-1))
	}

	@Test
	fun neighboursCoverTheSurroundingCellsOnly() {
		val grid = MinesweeperGrid(30, 16, 99)
		assertEquals(listOf(1, 30, 31), grid.neighbours(0))
		assertEquals(listOf(28, 58, 59), grid.neighbours(29))
		assertEquals(listOf(420, 421, 451), grid.neighbours(450))
		assertEquals(listOf(4, 6, 34, 35, 36), grid.neighbours(5))
		assertEquals(listOf(0, 1, 2, 30, 32, 60, 61, 62), grid.neighbours(31))
		for (index in 0 until grid.cells) {
			for (other in grid.neighbours(index)) {
				assertTrue(max(abs(grid.col(index) - grid.col(other)), abs(grid.row(index) - grid.row(other))) == 1)
				assertTrue(index in grid.neighbours(other), "not symmetric: $index / $other")
			}
		}
		assertEquals(emptyList(), MinesweeperGrid(1, 1, 0).neighbours(0))
	}

	@Test
	fun rejectsImpossibleBoards() {
		assertFailsWith<IllegalArgumentException> { MinesweeperGrid(0, 9, 1) }
		assertFailsWith<IllegalArgumentException> { MinesweeperGrid(9, 65, 1) }
		assertFailsWith<IllegalArgumentException> { MinesweeperGrid(3, 3, 9) }
		assertFailsWith<IllegalArgumentException> { MinesweeperGrid(3, 3, -1) }
		val grid = MinesweeperGrid(3, 3, 2)
		assertFailsWith<IllegalArgumentException> { MinesweeperState.withMines(grid, listOf(1)) }
		assertFailsWith<IllegalArgumentException> { MinesweeperState.withMines(grid, listOf(1, 1)) }
		assertFailsWith<IllegalArgumentException> { MinesweeperState.withMines(grid, listOf(1, 9)) }
	}
}
