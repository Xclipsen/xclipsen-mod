package de.xclipsen.ircbridge.minigame.ui

import de.xclipsen.ircbridge.XclipsenMotion
import de.xclipsen.ircbridge.minigame.games.minesweeper.MinesweeperLayout
import de.xclipsen.ircbridge.minigame.games.minesweeper.MinesweeperMotion
import de.xclipsen.ircbridge.minigame.games.minesweeper.MinesweeperTexts
import de.xclipsen.ircbridge.minigame.games.minesweeper.logic.MinesweeperGrid
import de.xclipsen.ircbridge.minigame.games.minesweeper.logic.MinesweeperState
import de.xclipsen.ircbridge.minigame.games.minesweeper.logic.MinesweeperVariant
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The Minesweeper screen's pure parts: field layout and panning, the animation timeline and the texts (UI test, not core harness). */
class MinesweeperScreenLogicTest {
	@Test
	fun `a field that fits is centred at the largest allowed cell size`() {
		val layout = MinesweeperLayout(gap = 1)
		layout.fit(9, 9, 0, 0, 420, 217, padding = 3, minCell = 9, maxCell = 24)
		assertEquals(22, layout.cellSize) // (217 - 6 - 8) / 9
		assertEquals(206, layout.contentWidth)
		assertEquals((420 - 206) / 2, layout.viewLeft)
		assertEquals((217 - 206) / 2, layout.viewTop)
		assertFalse(layout.scrollable)
		assertEquals(0, layout.cellAt(layout.viewLeft.toDouble(), layout.viewTop.toDouble()))
		assertEquals(0, layout.cellAt(layout.viewLeft + 22.0, layout.viewTop.toDouble())) // the gap belongs to the cell before it
		assertEquals(1, layout.cellAt(layout.viewLeft + 23.0, layout.viewTop.toDouble()))
		assertEquals(80, layout.cellAt(layout.viewRight - 0.5, layout.viewBottom - 0.5))
		assertEquals(-1, layout.cellAt(layout.viewLeft - 1.0, layout.viewTop.toDouble()))
		assertEquals(-1, layout.cellAt(layout.viewRight.toDouble(), layout.viewTop.toDouble()))
	}

	@Test
	fun `a field too large for the smallest cells pans inside a viewport`() {
		val layout = MinesweeperLayout(gap = 1)
		layout.fit(30, 16, 10, 20, 280, 117, padding = 3, minCell = 9, maxCell = 24)
		assertEquals(9, layout.cellSize)
		assertTrue(layout.scrollable)
		assertEquals(13, layout.viewLeft)
		assertEquals(287, layout.viewRight)
		assertEquals(299 - 274, layout.maxScrollX)
		assertEquals(159 - 111, layout.maxScrollY)

		layout.scrollTo(1_000, -5)
		assertEquals(layout.maxScrollX, layout.scrollX)
		assertEquals(0, layout.scrollY)
		assertEquals(2, layout.cellAt(layout.viewLeft.toDouble(), layout.viewTop.toDouble())) // 25 px scrolled = 2 columns
		assertEquals(2, layout.firstVisibleCol())
		assertEquals(29, layout.lastVisibleCol())

		val bottomLeft = 15 * 30
		layout.ensureVisible(bottomLeft)
		assertEquals(0, layout.scrollX)
		assertEquals(layout.maxScrollY, layout.scrollY)
		assertEquals(15, layout.lastVisibleRow())

		layout.fit(30, 16, 10, 20, 400, 300, padding = 3, minCell = 9, maxCell = 24)
		assertFalse(layout.scrollable)
		assertEquals(0, layout.scrollX)
		assertEquals(0, layout.scrollY)
	}

	@Test
	fun `an opening ripples outwards and the win flags the mines afterwards`() {
		val grid = MinesweeperGrid(9, 9, 1)
		val before = MinesweeperState.withMines(grid, listOf(80))
		val after = before.reveal(0)
		assertTrue(after.isWon)
		val motion = MinesweeperMotion().apply { reset(grid.cells) }
		motion.onMove(before, after, NOW)

		val revealed = after.lastMove!!.revealed
		val last = revealed.last()
		assertTrue(last.wave > 0)
		assertEquals(0f, motion.revealProgress(0, NOW))
		assertEquals(1f, motion.revealProgress(0, NOW + MinesweeperMotion.REVEAL_MILLIS))
		assertEquals(0f, motion.revealProgress(last.index, NOW + 1))
		val settled = NOW + MinesweeperMotion.REVEAL_RIPPLE_MILLIS + MinesweeperMotion.REVEAL_MILLIS
		assertEquals(1f, motion.revealProgress(last.index, settled))

		val flagStart = (NOW until NOW + 2_000).first { motion.flagProgress(80, it + 1) > 0f }
		assertTrue(flagStart >= NOW + MinesweeperMotion.REVEAL_MILLIS)
		assertTrue(motion.overlayAt >= flagStart + XclipsenMotion.STANDARD_MILLIS)
		assertEquals(0L, motion.explodedAt)
	}

	@Test
	fun `a loss explodes first and shows the other mines in a chain`() {
		val grid = MinesweeperGrid(3, 3, 2)
		val before = MinesweeperState.withMines(grid, listOf(4, 8)).reveal(0)
		val after = before.reveal(4)
		assertTrue(after.isLost)
		val motion = MinesweeperMotion().apply { reset(grid.cells) }
		motion.onMove(before, after, NOW)

		assertEquals(NOW, motion.explodedAt)
		val mineStart = NOW + MinesweeperMotion.EXPLOSION_PAUSE_MILLIS + MinesweeperMotion.MINE_STEP_MILLIS
		assertEquals(0f, motion.mineProgress(8, mineStart))
		assertEquals(1f, motion.mineProgress(8, mineStart + XclipsenMotion.STANDARD_MILLIS))
		assertEquals(mineStart + XclipsenMotion.STANDARD_MILLIS + MinesweeperMotion.OVERLAY_PAUSE_MILLIS, motion.overlayAt)
	}

	@Test
	fun `flags pop in and vanish at once`() {
		val grid = MinesweeperGrid(3, 3, 1)
		val start = MinesweeperState.withMines(grid, listOf(8))
		val flagged = start.toggleFlag(2)
		val motion = MinesweeperMotion().apply { reset(grid.cells) }
		motion.onMove(start, flagged, NOW)
		assertEquals(0f, motion.flagProgress(2, NOW))
		assertEquals(1f, motion.flagProgress(2, NOW + XclipsenMotion.STANDARD_MILLIS))
		motion.onMove(flagged, flagged.toggleFlag(2), NOW + 10)
		assertEquals(1f, motion.flagProgress(2, NOW + 10))
	}

	@Test
	fun `ripples are compressed to their time budget`() {
		assertEquals(0L, MinesweeperMotion.rippleStep(0, 16, 320))
		assertEquals(16L, MinesweeperMotion.rippleStep(10, 16, 320))
		assertEquals(8L, MinesweeperMotion.rippleStep(40, 16, 320))
	}

	@Test
	fun `times read like a stopwatch`() {
		assertEquals("0:00", MinesweeperTexts.time(0))
		assertEquals("0:07", MinesweeperTexts.time(7_999))
		assertEquals("12:34.3", MinesweeperTexts.time(754_380, precise = true))
		assertEquals("1:02:03", MinesweeperTexts.time(3_723_000))
		assertEquals("0:00.0", MinesweeperTexts.time(-5, precise = true))
	}

	@Test
	fun `the mine counter never shows a negative number`() {
		assertEquals("10 mines left", MinesweeperTexts.minesLeft(10))
		assertEquals("1 mine left", MinesweeperTexts.minesLeft(1))
		assertEquals("0 mines left", MinesweeperTexts.minesLeft(0))
		assertEquals("1 flag too many", MinesweeperTexts.minesLeft(-1))
		assertEquals("3 flags too many", MinesweeperTexts.minesLeft(-3))
	}

	@Test
	fun `status and overlay texts follow the game`() {
		val ready = MinesweeperState.create(MinesweeperVariant.BEGINNER, Random(1))
		assertEquals("Click any cell to start · the first one is always safe", MinesweeperTexts.status(ready, keyboard = false, paused = false, newBest = false, previousBest = null))
		val playing = ready.reveal(40)
		assertTrue(MinesweeperTexts.status(playing, keyboard = true, paused = false, newBest = false, previousBest = null).startsWith("10 mines left · Space opens"))
		assertEquals("Paused · click the board to continue", MinesweeperTexts.status(playing, keyboard = false, paused = true, newBest = false, previousBest = null))

		val grid = MinesweeperGrid(3, 3, 2)
		val lost = MinesweeperState.withMines(grid, listOf(4, 8)).reveal(0).reveal(4)
		assertEquals("Boom! 14% cleared · N for a new game", MinesweeperTexts.status(lost, keyboard = false, paused = false, newBest = false, previousBest = null))
		assertEquals("Boom!", MinesweeperTexts.overlayTitle(lost))

		val won = MinesweeperState.withMines(MinesweeperGrid(3, 3, 1), listOf(8)).reveal(0)
		assertTrue(won.isWon)
		assertEquals("Cleared in 0:00.0 · New best! · N for a new game", MinesweeperTexts.status(won, keyboard = false, paused = false, newBest = true, previousBest = null))
		assertEquals("0:00.0 · Best 0:41.5", MinesweeperTexts.overlaySubtitle(won, newBest = false, previousBest = 41_500))
		assertEquals("Cleared!", MinesweeperTexts.overlayTitle(won))
	}

	@Test
	fun `the hub summary lists only recorded difficulties`() {
		assertNull(MinesweeperTexts.bestSummary(emptyList()))
		assertEquals("Best: Beginner 0:42.3 · Expert 3:10.0", MinesweeperTexts.bestSummary(listOf("Beginner" to 42_300L, "Expert" to 190_000L)))
	}

	private companion object {
		const val NOW = 1_000_000L
	}
}
