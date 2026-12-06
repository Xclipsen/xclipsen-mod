package de.xclipsen.ircbridge.minigame.games.connectfour.logic

import de.xclipsen.ircbridge.minigame.core.AiBudget
import de.xclipsen.ircbridge.minigame.games.connectfour.logic.ConnectFourRules.CELLS
import de.xclipsen.ircbridge.minigame.games.connectfour.logic.ConnectFourRules.HEIGHT
import de.xclipsen.ircbridge.minigame.games.connectfour.logic.ConnectFourRules.WIDTH
import java.lang.Long.bitCount
import kotlin.math.abs
import kotlin.random.Random

/*
 * Bitboard layout: column c uses bits c*7 .. c*7+5 (bit c*7 is the bottom row); bit c*7+6 always stays
 * empty so shifted lines never wrap into the next column. `current` holds the discs of the side to move,
 * `mask` all discs, so a whole position is two longs and needs no allocation while searching.
 */
private const val COLUMN_BITS = HEIGHT + 1
private val BOTTOM: Long = (0 until WIDTH).fold(0L) { bits, column -> bits or (1L shl column * COLUMN_BITS) }
private val BOARD: Long = BOTTOM * ((1L shl HEIGHT) - 1)
private val COLUMNS: LongArray = LongArray(WIDTH) { ((1L shl HEIGHT) - 1) shl it * COLUMN_BITS }
private val CENTRE_COLUMN: Long = COLUMNS[WIDTH / 2]

// Rows counted from the bottom starting at 1: odd rows favour the player who moved first, even rows the other.
private val ODD_ROWS: Long = BOTTOM * 0b010101
private val EVEN_ROWS: Long = BOTTOM * 0b101010

private val CENTRE_FIRST = intArrayOf(3, 2, 4, 1, 5, 0, 6)

/** Bit shifts of the four line directions: vertical, falling diagonal, horizontal, rising diagonal. */
private val DIRECTIONS = intArrayOf(1, COLUMN_BITS - 1, COLUMN_BITS, COLUMN_BITS + 1)

private fun bit(cell: Int): Long = 1L shl (cell % WIDTH) * COLUMN_BITS + (HEIGHT - 1 - cell / WIDTH)

private val WINDOWS: LongArray = ConnectFourRules.LINES.map { line -> line.fold(0L) { bits, cell -> bits or bit(cell) } }.toLongArray()

/** Empty cells where [position] would complete four in a row. */
private fun winningCells(position: Long, mask: Long): Long {
	var cells = (position shl 1) and (position shl 2) and (position shl 3)
	for (index in 1 until DIRECTIONS.size) cells = cells or lineEnds(position, DIRECTIONS[index])
	return cells and (BOARD xor mask)
}

/** Cells completing a line of four along the direction [step] (in bits), including the gaps of x_xx and xx_x. */
private fun lineEnds(position: Long, step: Int): Long {
	var pair = (position shl step) and (position shl 2 * step)
	var cells = pair and ((position shl 3 * step) or (position ushr step))
	pair = (position ushr step) and (position ushr 2 * step)
	cells = cells or (pair and ((position shl step) or (position ushr 3 * step)))
	return cells
}

private fun hasFour(position: Long): Boolean = DIRECTIONS.any { step ->
	val pairs = position and (position ushr step)
	pairs and (pairs ushr 2 * step) != 0L
}

private fun playable(mask: Long): Long = (mask + BOTTOM) and BOARD

/**
 * Negamax with alpha-beta pruning, a transposition table and iterative deepening for [ConnectFourAi].
 * Immediate wins, forced blocks and moves that let the opponent win at once are resolved exactly at every
 * node, so mate scores are proven. One instance per decision; not thread-safe.
 */
internal class ConnectFourSearch(private val budget: AiBudget, tableBits: Int) {
	private val keys = LongArray(1 shl tableBits)
	private val entries = LongArray(1 shl tableBits)
	private val tableShift = 64 - tableBits
	private val orderColumns = Array(CELLS + 1) { IntArray(WIDTH) }
	private val orderScores = Array(CELLS + 1) { IntArray(WIDTH) }
	private val outOfTime = OutOfTime()
	private var timed = false
	private var nodes = 0L

	/** Deepest fully searched depth of the last [bestColumn] call (for tests and diagnostics). */
	var completedDepth: Int = 0
		private set

	/** Best column for [seat] (who must be the side to move) after searching at most [maxDepth] plies. */
	fun bestColumn(state: ConnectFourState, seat: Int, maxDepth: Int, random: Random): Int {
		var current = 0L
		var mask = 0L
		state.board.forEachIndexed { cell, owner ->
			if (owner == -1) return@forEachIndexed
			mask = mask or bit(cell)
			if (owner == seat) current = current or bit(cell)
		}
		return bestColumn(current, mask, maxDepth, random)
	}

	private fun bestColumn(current: Long, mask: Long, maxDepth: Int, random: Random): Int {
		completedDepth = 0
		val moves = bitCount(mask)
		val playable = playable(mask)
		var order = CENTRE_FIRST.filter { playable and COLUMNS[it] != 0L }
		require(order.isNotEmpty()) { "No legal Connect Four move" }
		val winning = winningCells(current, mask) and playable
		order.firstOrNull { winning and COLUMNS[it] != 0L }?.let { return it }
		var best = listOf(order.first())
		for (depth in 1..maxDepth.coerceAtMost(CELLS - moves)) {
			// Depth 1 costs a handful of nodes and always completes, so there is a searched answer even on a tiny budget.
			timed = depth > 1
			val scores = try {
				searchRoot(current, mask, moves, order, depth)
			} catch (_: OutOfTime) {
				break
			}
			completedDepth = depth
			val top = scores.max()
			best = order.filterIndexed { index, _ -> scores[index] == top }
			order = order.indices.sortedByDescending { scores[it] }.map { order[it] }
			// A proven result, or a single move that does not lose by force (e.g. a forced block), cannot change any more.
			if (abs(top) >= MATE_BOUND || scores.count { it > -MATE_BOUND } <= 1 || budget.expired()) break
		}
		return best.random(random)
	}

	/** Scores every root move; moves tied with the best get exact scores so the caller can pick among them. */
	private fun searchRoot(current: Long, mask: Long, moves: Int, order: List<Int>, depth: Int): IntArray {
		val scores = IntArray(order.size)
		var bestScore = -INFINITY
		order.forEachIndexed { index, column ->
			val move = playable(mask) and COLUMNS[column]
			val alpha = if (bestScore == -INFINITY) -INFINITY else bestScore - 1
			val score = -negamax(current xor mask, mask or move, moves + 1, depth - 1, -INFINITY, -alpha, 1)
			scores[index] = score
			if (score > bestScore) bestScore = score
		}
		return scores
	}

	/** Value of the position for the side to move; mate scores are WIN minus the ply of the winning disc. */
	private fun negamax(current: Long, mask: Long, moves: Int, depth: Int, alphaIn: Int, betaIn: Int, ply: Int): Int {
		if (moves == CELLS) return 0
		val playable = playable(mask)
		if (winningCells(current, mask) and playable != 0L) return WIN - ply - 1
		val opponentWins = winningCells(current xor mask, mask)
		var candidates = playable
		val forced = playable and opponentWins
		if (forced != 0L) {
			if (forced and (forced - 1) != 0L) return -(WIN - ply - 2)
			candidates = forced
		}
		// Never play directly below a cell where the opponent would complete four.
		candidates = candidates and (opponentWins ushr 1).inv()
		if (candidates == 0L) return -(WIN - ply - 2)
		// Two cells left and neither side can win with them: the board fills up.
		if (moves >= CELLS - 2) return 0
		if (depth <= 0) return evaluate(current, mask, moves)
		if (timed && (++nodes and 1023L) == 0L && budget.expired()) throw outOfTime

		var alpha = alphaIn
		var beta = betaIn
		val key = current + mask
		val slot = (key * HASH_MULTIPLIER ushr tableShift).toInt()
		var tableColumn = -1
		if (keys[slot] == key) {
			val entry = entries[slot]
			tableColumn = (entry ushr 40 and 7L).toInt() - 1
			if ((entry ushr 32 and 63L).toInt() >= depth) {
				val stored = fromTable(entry.toInt(), ply)
				when ((entry ushr 38 and 3L).toInt()) {
					EXACT -> return stored
					LOWER -> alpha = maxOf(alpha, stored)
					UPPER -> beta = minOf(beta, stored)
				}
				if (alpha >= beta) return stored
			}
		}

		// Order: table move first, then moves creating the most threats; ties keep centre-first order.
		val columns = orderColumns[ply]
		val order = orderScores[ply]
		var count = 0
		for (column in CENTRE_FIRST) {
			val move = candidates and COLUMNS[column]
			if (move == 0L) continue
			val score = if (column == tableColumn) Int.MAX_VALUE else bitCount(winningCells(current or move, mask or move))
			var index = count++
			while (index > 0 && order[index - 1] < score) {
				order[index] = order[index - 1]
				columns[index] = columns[index - 1]
				index--
			}
			order[index] = score
			columns[index] = column
		}

		val alphaBefore = alpha
		var best = -INFINITY
		var bestColumn = columns[0]
		for (index in 0 until count) {
			val column = columns[index]
			val move = candidates and COLUMNS[column]
			val score = -negamax(current xor mask, mask or move, moves + 1, depth - 1, -beta, -alpha, ply + 1)
			if (score > best) {
				best = score
				bestColumn = column
			}
			if (score > alpha) {
				alpha = score
				if (alpha >= beta) break
			}
		}
		val flag = when {
			best <= alphaBefore -> UPPER
			best >= beta -> LOWER
			else -> EXACT
		}
		keys[slot] = key
		entries[slot] = (toTable(best, ply).toLong() and 0xFFFFFFFFL) or
			(depth.toLong() shl 32) or (flag.toLong() shl 38) or ((bestColumn + 1).toLong() shl 40)
		return best
	}

	/**
	 * Heuristic value for the side to move: open windows (centre cells lie on more windows, so this is
	 * centre-weighted), centre-column discs, threats weighted by row parity, and the claimeven fill-up.
	 */
	private fun evaluate(current: Long, mask: Long, moves: Int): Int {
		val opponent = current xor mask
		var score = 0
		for (window in WINDOWS) {
			val mine = window and current
			val theirs = window and opponent
			if (theirs == 0L) score += WINDOW_WEIGHTS[bitCount(mine)]
			else if (mine == 0L) score -= WINDOW_WEIGHTS[bitCount(theirs)]
		}
		score += CENTRE_WEIGHT * (bitCount(current and CENTRE_COLUMN) - bitCount(opponent and CENTRE_COLUMN))

		val movedFirst = moves % 2 == 0
		val myThreats = winningCells(current, mask)
		val theirThreats = winningCells(opponent, mask)
		// A threat directly above an opponent threat is dead: whoever fills the cell below either wins or gets blocked at once.
		score += threatScore(myThreats and (theirThreats shl 1).inv(), if (movedFirst) ODD_ROWS else EVEN_ROWS)
		score -= threatScore(theirThreats and (myThreats shl 1).inv(), if (movedFirst) EVEN_ROWS else ODD_ROWS)

		// Claimeven (Allis): if the second player answered every move in the same column, the rest of the board
		// would fill with odd rows for the first player and even rows for the second. Whoever completes four in
		// that fill-up tends to win the zugzwang endgame.
		val empty = BOARD xor mask
		val first = if (movedFirst) current else opponent
		val firstFills = hasFour(first or (empty and ODD_ROWS))
		val secondFills = hasFour((first xor mask) or (empty and EVEN_ROWS))
		if (firstFills != secondFills) score += if (firstFills == movedFirst) CLAIMEVEN_WEIGHT else -CLAIMEVEN_WEIGHT
		return score
	}

	private fun threatScore(threats: Long, favourableRows: Long): Int =
		THREAT_WEIGHT * bitCount(threats) + PARITY_WEIGHT * bitCount(threats and favourableRows)

	// Mate scores are stored relative to the node so they stay correct when reached at another ply.
	private fun toTable(score: Int, ply: Int): Int = when {
		score >= MATE_BOUND -> score + ply
		score <= -MATE_BOUND -> score - ply
		else -> score
	}

	private fun fromTable(score: Int, ply: Int): Int = when {
		score >= MATE_BOUND -> score - ply
		score <= -MATE_BOUND -> score + ply
		else -> score
	}

	private class OutOfTime : RuntimeException(null, null, false, false)

	private companion object {
		const val WIN = 1_000_000
		const val MATE_BOUND = WIN - 100
		const val INFINITY = WIN + 1
		const val EXACT = 0
		const val LOWER = 1
		const val UPPER = 2
		const val HASH_MULTIPLIER = -0x61c8864680b583ebL

		// Tuned by seeded self-play at fixed depths against simpler variants of this evaluation.
		const val CENTRE_WEIGHT = 4
		const val THREAT_WEIGHT = 12
		const val PARITY_WEIGHT = 30
		const val CLAIMEVEN_WEIGHT = 60
		val WINDOW_WEIGHTS = intArrayOf(0, 1, 3, 8, 0)
	}
}
