package de.xclipsen.ircbridge.minigame.games.reversi

import de.xclipsen.ircbridge.minigame.games.reversi.ReversiPositions.initial
import de.xclipsen.ircbridge.minigame.games.reversi.logic.ReversiAction
import de.xclipsen.ircbridge.minigame.games.reversi.logic.ReversiRules
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Plays random games with the bitboard rules next to a plain coordinate-based Othello implementation. The backend
 * fixture's few random games all fill the board, so this is where shift masks at the edges, passes and games that
 * stall with empty cells are compared move by move.
 */
class ReversiReferenceTest {
	private val rules = ReversiRules

	@Test
	fun matchesAPlainOthelloImplementation() {
		val random = Random(2026)
		var passes = 0
		var earlyEnds = 0
		repeat(GAMES) { game ->
			var state = initial(random.nextInt(2))
			val board = IntArray(CELLS, state::cell)
			var turn = state.turn
			while (true) {
				var moves = legalCells(board, turn)
				val passed = moves.isEmpty()
				if (passed) {
					turn = 1 - turn
					moves = legalCells(board, turn)
					if (moves.isEmpty()) break
					passes++
				}
				val where = "game $game: ${rules.encode(state)}"
				assertNull(rules.outcome(state), where)
				assertEquals(turn, state.turn, where)
				assertEquals(if (passed) 1 - turn else null, rules.passedSeat(state), where)
				assertEquals(moves, rules.legalActions(state, turn).map(ReversiAction::cell), where)

				val cell = moves.random(random)
				val flipped = flipsFor(board, turn, cell)
				state = rules.apply(state, turn, ReversiAction(cell))
				board[cell] = turn
				flipped.forEach { board[it] = turn }
				assertEquals(flipped, (0 until CELLS).filter { state.flipped and (1L shl it) != 0L }, "$where, cell $cell")
				assertEquals(board.toList(), List(CELLS, state::cell), "$where, cell $cell")
				turn = 1 - turn
			}
			val outcome = assertNotNull(rules.outcome(state), "game $game should be over: ${rules.encode(state)}")
			val first = board.count { it == 0 }
			val second = board.count { it == 1 }
			assertEquals(if (first == second) null else if (first > second) 0 else 1, outcome.winnerSeat)
			assertEquals(first == second, outcome.draw)
			if (board.any { it < 0 }) earlyEnds++
		}
		assertTrue(passes > 0 && earlyEnds > 0, "only $passes passes and $earlyEnds early ends in $GAMES games")
	}

	/** Opponent discs [seat] turns by playing [cell], ascending; empty when the move is illegal. */
	private fun flipsFor(board: IntArray, seat: Int, cell: Int): List<Int> {
		if (board[cell] != -1) return emptyList()
		val row = cell / SIZE
		val col = cell % SIZE
		val flips = ArrayList<Int>()
		for (rowStep in -1..1) {
			for (colStep in -1..1) {
				if (rowStep == 0 && colStep == 0) continue
				val line = ArrayList<Int>()
				var r = row + rowStep
				var c = col + colStep
				while (r in 0 until SIZE && c in 0 until SIZE && board[r * SIZE + c] == 1 - seat) {
					line += r * SIZE + c
					r += rowStep
					c += colStep
				}
				if (line.isNotEmpty() && r in 0 until SIZE && c in 0 until SIZE && board[r * SIZE + c] == seat) flips += line
			}
		}
		return flips.sorted()
	}

	private fun legalCells(board: IntArray, seat: Int): List<Int> = (0 until CELLS).filter { flipsFor(board, seat, it).isNotEmpty() }

	private companion object {
		const val SIZE = 8
		const val CELLS = SIZE * SIZE

		/** About one random game in 60 stalls with empty cells, so this many hold several. */
		const val GAMES = 1_000
	}
}
