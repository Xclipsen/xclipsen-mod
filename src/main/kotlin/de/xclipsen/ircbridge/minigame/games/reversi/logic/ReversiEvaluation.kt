package de.xclipsen.ircbridge.minigame.games.reversi.logic

import de.xclipsen.ircbridge.minigame.games.reversi.logic.ReversiBitboards.EAST
import de.xclipsen.ircbridge.minigame.games.reversi.logic.ReversiBitboards.NORTH
import de.xclipsen.ircbridge.minigame.games.reversi.logic.ReversiBitboards.SOUTH
import de.xclipsen.ircbridge.minigame.games.reversi.logic.ReversiBitboards.WEST
import de.xclipsen.ircbridge.minigame.games.reversi.logic.ReversiBitboards.bit
import de.xclipsen.ircbridge.minigame.games.reversi.logic.ReversiBitboards.shift
import java.lang.Long.bitCount

/** Heuristic value of an unfinished position for the side to move ([own]), whose legal moves are [ownMoves]. */
internal fun interface ReversiEvaluator {
	fun score(own: Long, opponent: Long, ownMoves: Long): Int
}

internal object ReversiEvaluation {
	/** Classic square weights: corners are permanent, the squares next to an empty corner give it away. */
	private val WEIGHTS = intArrayOf(
		100, -20, 10, 5, 5, 10, -20, 100,
		-20, -50, -2, -2, -2, -2, -50, -20,
		10, -2, -1, -1, -1, -1, -2, 10,
		5, -2, -1, -1, -1, -1, -2, 5,
		5, -2, -1, -1, -1, -1, -2, 5,
		10, -2, -1, -1, -1, -1, -2, 10,
		-20, -50, -2, -2, -2, -2, -50, -20,
		100, -20, 10, 5, 5, 10, -20, 100,
	)

	// Cells of equal weight grouped into masks, so a weighted sum costs a few popcounts.
	private val WEIGHT_VALUES: IntArray = WEIGHTS.distinct().toIntArray()
	private val WEIGHT_MASKS: LongArray = LongArray(WEIGHT_VALUES.size) { group ->
		WEIGHTS.indices.filter { WEIGHTS[it] == WEIGHT_VALUES[group] }.fold(0L) { bits, cell -> bits or bit(cell) }
	}

	/** Move ordering hint per cell, higher first. */
	fun squareWeight(cell: Int): Int = WEIGHTS[cell]

	private val CORNER_CELLS = intArrayOf(0, 7, 56, 63)
	private val CORNERS = CORNER_CELLS.fold(0L) { bits, cell -> bits or bit(cell) }
	private val X_SQUARES = longArrayOf(bit(9), bit(14), bit(49), bit(54))
	private val C_SQUARES = longArrayOf(bit(1) or bit(8), bit(6) or bit(15), bit(48) or bit(57), bit(55) or bit(62))
	private const val TOP_AND_BOTTOM_ROWS = 0xFFL or (0xFFL shl 56)
	private const val LEFT_AND_RIGHT_COLUMNS = 0x0101010101010101L or (0x0101010101010101L shl 7)

	private const val MOBILITY = 10
	private const val CORNER = 100
	private const val X_SQUARE = 50
	private const val C_SQUARE = 15
	private const val FRONTIER = 4
	private const val ANCHORED_EDGE = 20
	private const val LATE_DISC = 3
	private const val LATE_EMPTIES = 14

	/** Normal: weighted squares only. */
	val POSITIONAL = ReversiEvaluator { own, opponent, _ -> weightedSquares(own) - weightedSquares(opponent) }

	/** Hard: mobility, corners and their dangerous neighbours, frontier discs, corner-anchored edges and, late, disc count. */
	val STRATEGIC = ReversiEvaluator { own, opponent, ownMoves ->
		val empty = (own or opponent).inv()
		var score = MOBILITY * (bitCount(ownMoves) - bitCount(ReversiBitboards.moves(opponent, own)))
		score += CORNER * (bitCount(own and CORNERS) - bitCount(opponent and CORNERS))
		for (corner in CORNER_CELLS.indices) {
			if (empty and bit(CORNER_CELLS[corner]) == 0L) continue
			score -= X_SQUARE * (bitCount(own and X_SQUARES[corner]) - bitCount(opponent and X_SQUARES[corner]))
			score -= C_SQUARE * (bitCount(own and C_SQUARES[corner]) - bitCount(opponent and C_SQUARES[corner]))
		}
		// Frontier discs touch an empty cell and hand the opponent moves; fewer is better.
		val frontier = ReversiBitboards.neighbours(empty)
		score -= FRONTIER * (bitCount(own and frontier) - bitCount(opponent and frontier))
		score += ANCHORED_EDGE * (bitCount(anchoredEdges(own)) - bitCount(anchoredEdges(opponent)))
		if (bitCount(empty) <= LATE_EMPTIES) score += LATE_DISC * (bitCount(own) - bitCount(opponent))
		score
	}

	private fun weightedSquares(discs: Long): Int {
		var sum = 0
		for (group in WEIGHT_VALUES.indices) sum += WEIGHT_VALUES[group] * bitCount(discs and WEIGHT_MASKS[group])
		return sum
	}

	/** Edge discs joined to an own corner by an unbroken run of own discs: they can never be flipped. */
	private fun anchoredEdges(discs: Long): Long {
		var stable = discs and CORNERS
		if (stable == 0L) return 0L
		repeat(7) {
			stable = stable or (discs and TOP_AND_BOTTOM_ROWS and (shift(stable, EAST) or shift(stable, WEST)))
			stable = stable or (discs and LEFT_AND_RIGHT_COLUMNS and (shift(stable, SOUTH) or shift(stable, NORTH)))
		}
		return stable
	}
}
