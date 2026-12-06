package de.xclipsen.ircbridge.minigame.games.minesweeper

import de.xclipsen.ircbridge.minigame.games.minesweeper.logic.MinesweeperState
import de.xclipsen.ircbridge.minigame.games.minesweeper.logic.MinesweeperStatus
import de.xclipsen.ircbridge.minigame.games.minesweeper.logic.MinesweeperTile
import de.xclipsen.ircbridge.minigame.games.minesweeper.logic.MinesweeperVariant
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotSame
import kotlin.test.assertTrue
import kotlin.test.fail

/** Seeded whole games: a half-random, half-cheating player checks the invariants; a player who knows the mines always wins. */
class MinesweeperPlayoutTest {
	@Test
	fun mixedPlayKeepsTheGameConsistentAndEnds() {
		var won = 0
		var lost = 0
		for (variant in MinesweeperVariant.entries) for (seed in 0 until 60) {
			val random = Random(seed * 31 + variant.ordinal)
			var game = MinesweeperState.create(variant, random)
			var steps = 0
			while (!game.isOver) {
				check(++steps < variant.grid.cells * 20) { "$variant seed $seed does not end" }
				val cell = random.nextInt(variant.grid.cells)
				val next = when (random.nextInt(10)) {
					0, 1 -> game.toggleFlag(cell)
					2 -> game.chord(cell)
					3, 4, 5 -> game.primaryClick(cell)
					else -> game.safeHiddenCells().randomOrNull(random)?.let(game::reveal) ?: game
				}.advanceTime(random.nextLong(0, 100))
				if (next.moveCount != game.moveCount) assertConsistent(game, next, "$variant seed $seed step $steps")
				game = next
			}
			if (game.isWon) won++ else lost++
		}
		assertTrue(won > 0 && lost > 0, "won $won, lost $lost")
	}

	@Test
	fun knowingTheMinesAlwaysWins() {
		for (variant in MinesweeperVariant.entries) for (seed in 0 until 25) {
			val random = Random(seed)
			var game = MinesweeperState.create(variant, random).reveal(random.nextInt(variant.grid.cells))
			while (!game.isOver) {
				val next = game.reveal(game.safeHiddenCells().random(random))
				assertConsistent(game, next, "$variant seed $seed")
				game = next.advanceTime(1_000)
			}
			assertEquals(MinesweeperStatus.WON, game.status, "$variant seed $seed")
			assertEquals(game.grid.mines, game.cells(MinesweeperTile.FLAGGED).size)
			assertEquals(game.trueMines(), game.mineCells())
			assertEquals(game.grid.safeCells, game.cells(MinesweeperTile.REVEALED).size)
			// Every reveal but the first and the winning one is followed by a second of play.
			assertEquals(maxOf(0, game.moveCount - 2) * 1_000L, game.elapsedMillis)
		}
	}

	private fun MinesweeperState.safeHiddenCells(): List<Int> = (0 until grid.cells).filter { tile(it) == MinesweeperTile.HIDDEN && !isMine(it) }

	private fun assertConsistent(before: MinesweeperState, after: MinesweeperState, context: String) {
		assertNotSame(before, after)
		val move = after.lastMove ?: fail("no move recorded: $context")
		assertEquals(before.moveCount + 1, after.moveCount, context)
		assertEquals(after.cells(MinesweeperTile.REVEALED).size, after.revealedCount, context)
		assertEquals(move.revealed.map { it.wave }.sorted(), move.revealed.map { it.wave }, context)
		assertEquals(move.revealed.map { it.index }.distinct(), move.revealed.map { it.index }, context)
		assertTrue(move.revealed.all { before.tile(it.index) == MinesweeperTile.HIDDEN }, context)
		assertEquals(move.exploded.toSet(), after.explodedCells, context)
		for (index in 0 until after.grid.cells) {
			when (after.tile(index)) {
				MinesweeperTile.REVEALED -> {
					assertTrue(!after.isMine(index), context)
					assertEquals(after.grid.neighbours(index).count(after::isMine), after.number(index), context)
				}
				MinesweeperTile.EXPLODED, MinesweeperTile.MINE -> assertTrue(after.isMine(index) && after.isLost, context)
				MinesweeperTile.WRONG_FLAG -> assertTrue(!after.isMine(index) && after.isLost, context)
				MinesweeperTile.HIDDEN, MinesweeperTile.FLAGGED -> assertEquals(0, after.number(index), context)
			}
		}
		if (!after.isOver) assertEquals(emptyList(), after.mineCells(), context)
		if (after.isWon) assertEquals(0, after.minesRemaining, context)
		if (!after.isOver) assertEquals(if (after.revealedCount > 0) MinesweeperStatus.PLAYING else MinesweeperStatus.READY, after.status, context)
	}
}
