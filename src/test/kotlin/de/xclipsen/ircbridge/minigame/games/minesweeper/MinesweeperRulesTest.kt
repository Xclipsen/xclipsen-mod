package de.xclipsen.ircbridge.minigame.games.minesweeper

import de.xclipsen.ircbridge.minigame.games.minesweeper.logic.MinesweeperGrid
import de.xclipsen.ircbridge.minigame.games.minesweeper.logic.MinesweeperState
import de.xclipsen.ircbridge.minigame.games.minesweeper.logic.MinesweeperMove
import de.xclipsen.ircbridge.minigame.games.minesweeper.logic.MinesweeperMoveKind
import de.xclipsen.ircbridge.minigame.games.minesweeper.logic.MinesweeperReveal
import de.xclipsen.ircbridge.minigame.games.minesweeper.logic.MinesweeperStatus
import de.xclipsen.ircbridge.minigame.games.minesweeper.logic.MinesweeperTile
import de.xclipsen.ircbridge.minigame.games.minesweeper.logic.MinesweeperVariant
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

class MinesweeperRulesTest {
	/** A wall of mines in the middle column: each side opens with one flood fill. */
	private fun wall(): MinesweeperState = minefield(
		"..*..",
		"..*..",
		"..*..",
	)

	/** One mine in the top-left corner of a 3×3 board; only the centre and two edges are numbers. */
	private fun corner(): MinesweeperState = minefield(
		"*..",
		"...",
		"...",
	)

	@Test
	fun startsReadyWithEverythingHidden() {
		val game = MinesweeperState.create(MinesweeperVariant.INTERMEDIATE, Random(1))
		assertEquals(MinesweeperStatus.READY, game.status)
		assertEquals(MinesweeperVariant.INTERMEDIATE.grid, game.grid)
		assertEquals(256, game.cells(MinesweeperTile.HIDDEN).size)
		assertEquals(40, game.minesRemaining)
		assertEquals(216, game.safeCellsLeft)
		assertEquals(emptyList(), game.trueMines(), "mines are only placed at the first reveal")
		assertEquals(emptyList(), game.mineCells())
		assertNull(game.lastMove)
		assertEquals(0, game.moveCount)
	}

	@Test
	fun firstRevealIsSafeAndOpensAnArea() {
		for (variant in MinesweeperVariant.entries) {
			val grid = variant.grid
			val clicks = listOf(0, grid.width - 1, grid.cells - 1, grid.index(grid.width / 2, grid.height / 2), grid.index(0, grid.height / 2))
			for (seed in 0 until 40) for (click in clicks) {
				val game = MinesweeperState.create(variant, Random(seed)).reveal(click)
				val context = "$variant seed $seed click $click"
				assertEquals(grid.mines, game.trueMines().size, context)
				assertTrue(game.trueMines().none { it == click || it in grid.neighbours(click) }, context)
				assertEquals(MinesweeperTile.REVEALED, game.tile(click), context)
				assertEquals(0, game.number(click), context)
				assertTrue(grid.neighbours(click).all { game.tile(it) == MinesweeperTile.REVEALED }, context)
				assertTrue(game.status == MinesweeperStatus.PLAYING || game.status == MinesweeperStatus.WON, context)
			}
		}
	}

	@Test
	fun layoutDependsOnlyOnTheSeedAndTheFirstClick() {
		val first = MinesweeperState.create(MinesweeperVariant.EXPERT, Random(7)).reveal(200)
		val again = MinesweeperState.create(MinesweeperVariant.EXPERT, Random(7)).reveal(200)
		val other = MinesweeperState.create(MinesweeperVariant.EXPERT, Random(8)).reveal(200)
		assertEquals(first.trueMines(), again.trueMines())
		assertEquals(first.picture(), again.picture())
		assertNotEquals(first.trueMines(), other.trueMines())
	}

	@Test
	fun minesAreSpreadEvenlyOverTheAllowedCells() {
		val grid = MinesweeperVariant.BEGINNER.grid
		val hits = IntArray(grid.cells)
		val games = 3_000
		val random = Random(42)
		repeat(games) { MinesweeperState.create(grid, random).reveal(0).trueMines().forEach { hits[it]++ } }
		val spared = setOf(0, 1, 9, 10)
		val expected = games * grid.mines / (grid.cells - spared.size).toDouble()
		for (index in 0 until grid.cells) {
			if (index in spared) assertEquals(0, hits[index]) else assertTrue(hits[index] in (expected * 0.75).toInt()..(expected * 1.25).toInt(), "cell $index: ${hits[index]} vs $expected")
		}
	}

	@Test
	fun crowdedBoardsOnlySpareTheClickedCell() {
		val corner = MinesweeperState.create(MinesweeperGrid(3, 3, 8), Random(3)).reveal(0)
		assertEquals(MinesweeperStatus.WON, corner.status)
		assertEquals(3, corner.number(0))
		val centre = MinesweeperState.create(MinesweeperGrid(3, 3, 8), Random(3)).reveal(4)
		assertEquals(listOf("FFF", "F8F", "FFF"), centre.picture())
	}

	@Test
	fun floodFillStopsAtNumbersAndReportsWaves() {
		val game = wall().reveal(0)
		assertEquals(listOf(".2###", ".3###", ".2###"), game.picture())
		assertEquals(MinesweeperStatus.PLAYING, game.status)
		assertEquals(6, game.revealedCount)
		assertEquals(
			MinesweeperMove(
				MinesweeperMoveKind.REVEAL,
				0,
				listOf(MinesweeperReveal(0, 0), MinesweeperReveal(1, 1), MinesweeperReveal(5, 1), MinesweeperReveal(6, 1), MinesweeperReveal(10, 2), MinesweeperReveal(11, 2)),
			),
			game.lastMove,
		)
		val number = wall().reveal(6)
		assertEquals(listOf("#####", "#3###", "#####"), number.picture())
		assertEquals(listOf(MinesweeperReveal(6, 0)), number.lastMove?.revealed)
	}

	@Test
	fun revealingEverySafeCellWinsAndFlagsTheMines() {
		val won = wall().reveal(0).advanceTime(1_250).reveal(4)
		assertEquals(MinesweeperStatus.WON, won.status)
		assertTrue(won.isWon && won.isOver && !won.isLost)
		assertEquals(listOf(".2F2.", ".3F3.", ".2F2."), won.picture())
		assertEquals(0, won.minesRemaining)
		assertEquals(0, won.safeCellsLeft)
		assertEquals(listOf(2, 7, 12), won.mineCells())
		assertEquals(1_250, won.elapsedMillis)
		assertSame(won, won.advanceTime(500), "the timer stops at the end")
	}

	@Test
	fun floodFillLeavesFlaggedCellsClosed() {
		val flagged = wall().toggleFlag(10)
		assertEquals(MinesweeperStatus.READY, flagged.status, "flagging does not start the game")
		val opened = flagged.reveal(0)
		assertEquals(listOf(".2###", ".3###", "F2###"), opened.picture())
		assertSame(opened, opened.reveal(10), "flagged cells cannot be revealed")
		val almost = opened.reveal(4)
		assertEquals(MinesweeperStatus.PLAYING, almost.status)
		assertEquals(1, almost.safeCellsLeft)
		val won = almost.toggleFlag(10).reveal(10)
		assertEquals(MinesweeperStatus.WON, won.status)
		assertEquals(listOf(MinesweeperReveal(10, 0)), won.lastMove?.revealed)
	}

	@Test
	fun revealingAMineLosesAndUncoversTheBoard() {
		val lost = wall().reveal(0).toggleFlag(7).toggleFlag(3).reveal(2)
		assertEquals(MinesweeperStatus.LOST, lost.status)
		assertTrue(lost.isLost && lost.isOver && !lost.isWon)
		assertEquals(listOf(".2X!#", ".3F##", ".2*##"), lost.picture())
		assertEquals(setOf(2), lost.explodedCells)
		assertEquals(MinesweeperMove(MinesweeperMoveKind.REVEAL, 2, listOf(MinesweeperReveal(2, 0)), listOf(2)), lost.lastMove)
		assertEquals(listOf(2, 7, 12), lost.mineCells())
		assertEquals(6, lost.revealedCount, "the mine is not counted as a revealed safe cell")
		for (input in listOf<(MinesweeperState) -> MinesweeperState>({ it.reveal(4) }, { it.toggleFlag(4) }, { it.toggleFlag(7) }, { it.chord(1) }, { it.primaryClick(9) }, { it.advanceTime(50) })) {
			assertSame(lost, input(lost))
		}
	}

	@Test
	fun firstClickOnAFixedMineLosesAtOnce() {
		val lost = corner().reveal(0)
		assertEquals(MinesweeperStatus.LOST, lost.status)
		assertEquals(listOf("X##", "###", "###"), lost.picture())
	}

	@Test
	fun chordOpensTheNeighboursOfASatisfiedNumber() {
		val opened = corner().reveal(4)
		assertEquals(listOf("###", "#1#", "###"), opened.picture())
		assertFalse(opened.canChord(4), "no flag yet")
		assertSame(opened, opened.chord(4))
		assertEquals(listOf(0, 1, 2, 3, 5, 6, 7, 8), opened.chordTargets(4))

		val flagged = opened.toggleFlag(0)
		assertTrue(flagged.canChord(4))
		assertEquals(listOf(1, 2, 3, 5, 6, 7, 8), flagged.chordTargets(4))
		val chorded = flagged.chord(4)
		assertEquals(listOf("F1.", "11.", "..."), chorded.picture())
		assertEquals(MinesweeperStatus.WON, chorded.status)
		val move = chorded.lastMove!!
		assertEquals(MinesweeperMoveKind.CHORD, move.kind)
		assertEquals(4, move.cell)
		assertEquals(listOf(1, 2, 3, 5, 6, 7, 8).map { MinesweeperReveal(it, 1) }, move.revealed)
		assertEquals(emptyList(), move.exploded)
	}

	@Test
	fun chordFloodFillsFromOpenedZeros() {
		val field = minefield(
			"*....",
			".....",
			".....",
			".....",
		)
		val opened = field.reveal(6).toggleFlag(0)
		val chorded = opened.chord(6)
		assertEquals(MinesweeperStatus.WON, chorded.status)
		val waves = chorded.lastMove!!.revealed
		assertEquals(waves.map { it.wave }.sorted(), waves.map { it.wave }, "waves never decrease")
		assertEquals(1, waves.first().wave)
		assertEquals(MinesweeperReveal(19, 3), waves.last())
		assertEquals(18, waves.size)
	}

	@Test
	fun chordAroundAWrongFlagLoses() {
		val lost = corner().reveal(4).toggleFlag(8).chord(4)
		assertEquals(MinesweeperStatus.LOST, lost.status)
		assertEquals(listOf("X1.", "11.", "..!"), lost.picture())
		assertEquals(setOf(0), lost.explodedCells)
		assertEquals(listOf(0), lost.lastMove?.exploded)
		assertTrue(MinesweeperReveal(0, 1) in lost.lastMove!!.revealed)
	}

	@Test
	fun chordIgnoresCellsItCannotUse() {
		val opened = wall().reveal(0)
		assertSame(opened, opened.chord(0), "zero")
		assertSame(opened, opened.chord(3), "hidden")
		assertSame(opened, opened.chord(-1), "off the board")
		val tooMany = opened.toggleFlag(2).toggleFlag(7).toggleFlag(12)
		assertFalse(tooMany.canChord(6), "three flags around a 3, but nothing left to open")
		val wrongCount = opened.toggleFlag(2)
		assertFalse(wrongCount.canChord(1), "one flag around a 2")
		assertSame(wrongCount, wrongCount.chord(1))
		assertFalse(wrongCount.toggleFlag(7).canChord(1), "satisfied, but every neighbour is open or flagged")
	}

	@Test
	fun primaryClickRevealsOrChords() {
		val game = corner()
		val revealed = game.primaryClick(4)
		assertEquals(MinesweeperMoveKind.REVEAL, revealed.lastMove?.kind)
		val flagged = revealed.toggleFlag(0)
		assertSame(flagged, flagged.primaryClick(0), "flags protect their cell")
		assertEquals(MinesweeperMoveKind.CHORD, flagged.primaryClick(4).lastMove?.kind)
		assertSame(flagged, flagged.primaryClick(99))
	}

	@Test
	fun flagsToggleOnHiddenCellsAndMayExceedTheMineCount() {
		val game = MinesweeperState.create(MinesweeperVariant.BEGINNER, Random(5))
		val one = game.toggleFlag(40)
		assertEquals(MinesweeperTile.FLAGGED, one.tile(40))
		assertEquals(1, one.flagCount)
		assertEquals(9, one.minesRemaining)
		assertEquals(MinesweeperMove(MinesweeperMoveKind.FLAG, 40), one.lastMove)
		val none = one.toggleFlag(40)
		assertEquals(MinesweeperTile.HIDDEN, none.tile(40))
		assertEquals(MinesweeperMove(MinesweeperMoveKind.UNFLAG, 40), none.lastMove)
		assertEquals(10, none.minesRemaining)

		val many = (0 until 12).fold(game) { state, index -> state.toggleFlag(index) }
		assertEquals(-2, many.minesRemaining)
		assertSame(many, many.toggleFlag(81))

		val playing = game.reveal(40)
		assertSame(playing, playing.toggleFlag(40), "open cells cannot be flagged")
	}

	@Test
	fun timerRunsOnlyWhilePlaying() {
		val ready = MinesweeperState.create(MinesweeperVariant.BEGINNER, Random(9))
		assertSame(ready, ready.advanceTime(1_000))
		val playing = ready.reveal(40)
		assertEquals(MinesweeperStatus.PLAYING, playing.status)
		assertEquals(0, playing.elapsedMillis)
		val later = playing.advanceTime(50).advanceTime(50).advanceTime(17)
		assertEquals(117, later.elapsedMillis)
		assertSame(later, later.advanceTime(0))
		assertSame(later, later.advanceTime(-5))
		val capped = later.advanceTime(Long.MAX_VALUE)
		assertEquals(MinesweeperState.MAX_ELAPSED_MILLIS, capped.elapsedMillis)
		assertSame(capped, capped.advanceTime(1))
		assertEquals(later.moveCount, capped.moveCount, "time is not a move")
		assertSame(later.lastMove, capped.lastMove)
	}

	@Test
	fun noOpInputsReturnTheSameGame() {
		val game = wall().reveal(0)
		assertSame(game, game.reveal(0), "already open")
		assertSame(game, game.reveal(15), "off the board")
		assertSame(game, game.reveal(-1))
		assertSame(game, game.toggleFlag(5), "open")
		assertSame(game, game.primaryClick(0), "an open zero has nothing to chord")
		assertEquals(1, game.moveCount)
		assertEquals(2, game.toggleFlag(3).moveCount)
	}

	@Test
	fun minesStayHiddenUntilTheGameEnds() {
		val playing = wall().reveal(0).toggleFlag(3)
		assertEquals(emptyList(), playing.mineCells())
		assertTrue((0 until playing.grid.cells).none { playing.tile(it) == MinesweeperTile.MINE || playing.tile(it) == MinesweeperTile.WRONG_FLAG })
		assertEquals(MinesweeperTile.FLAGGED, playing.tile(3), "a wrong flag looks like any flag while the game runs")
		assertEquals(0, playing.number(2), "hidden cells never show a count")
	}

	@Test
	fun inputsNeverChangeEarlierGames() {
		val start = wall()
		val opened = start.reveal(0)
		opened.toggleFlag(3).reveal(4).chord(1)
		assertEquals(listOf("#####", "#####", "#####"), start.picture())
		assertEquals(listOf(".2###", ".3###", ".2###"), opened.picture())
		assertEquals(MinesweeperStatus.PLAYING, opened.status)
	}
}
