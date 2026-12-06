package de.xclipsen.ircbridge.minigame.games.reversi.logic

import de.xclipsen.ircbridge.minigame.core.AiBudget
import de.xclipsen.ircbridge.minigame.games.reversi.logic.ReversiBitboards.bit
import java.lang.Long.bitCount
import java.lang.Long.numberOfTrailingZeros
import kotlin.random.Random

/**
 * Negamax with alpha-beta pruning, a transposition table and iterative deepening on bitboards for
 * [ReversiAi]. A position is (discs of the side to move, discs of the other side), so searching allocates
 * nothing. Finished games score [WIN] plus the disc margin; once the depth reaches the number of empty
 * cells the search is exact. A depth that does not finish in time is discarded. One instance per decision.
 */
internal class ReversiSearch(private val budget: AiBudget, private val evaluator: ReversiEvaluator, tableBits: Int) {
	private val tableOwn = LongArray(1 shl tableBits)
	private val tableOpponent = LongArray(1 shl tableBits)
	private val tableEntries = LongArray(1 shl tableBits)
	private val tableShift = 64 - tableBits
	private val moveCells = Array(MAX_PLY) { IntArray(MAX_MOVES) }
	private val moveFlips = Array(MAX_PLY) { LongArray(MAX_MOVES) }
	private val moveScores = Array(MAX_PLY) { IntArray(MAX_MOVES) }
	private val outOfTime = OutOfTime()
	private var timed = false
	private var nodes = 0L

	/** Deepest fully searched depth of the last [bestCell] call (for tests and diagnostics). */
	var completedDepth: Int = 0
		private set

	/** Score of the chosen move in the last [bestCell] call, from the mover's view (>= [WIN]: proven win). */
	var bestScore: Int = 0
		private set

	/** Best cell for the side to move owning [own], searching at most [maxDepth] plies. */
	fun bestCell(own: Long, opponent: Long, maxDepth: Int, random: Random): Int {
		completedDepth = 0
		bestScore = 0
		var order = ReversiBitboards.cells(ReversiBitboards.moves(own, opponent)).sortedByDescending(ReversiEvaluation::squareWeight)
		require(order.isNotEmpty()) { "No legal Reversi move" }
		if (order.size == 1) return order.first()
		val startedRemaining = budget.remainingMillis()
		val empties = bitCount((own or opponent).inv())
		var best = listOf(order.first())
		for (depth in 1..maxDepth.coerceAtMost(empties)) {
			// Depth 1 costs a few dozen nodes and always completes, so there is a searched answer even on a tiny budget.
			timed = depth > 1
			val scores = try {
				searchRoot(own, opponent, order, depth)
			} catch (_: OutOfTime) {
				break
			}
			completedDepth = depth
			val top = scores.max()
			bestScore = top
			best = order.filterIndexed { index, _ -> scores[index] == top }
			order = order.indices.sortedByDescending { scores[it] }.map { order[it] }
			// The next depth costs several times this one; once half the budget is gone it would rarely finish.
			// A proven result does not stop the loop: deeper searches still look for the widest margin.
			if (budget.remainingMillis() * 2 < startedRemaining) break
		}
		return best.random(random)
	}

	/** Scores every root move; moves tied with the best get exact scores so the caller can pick among them. */
	private fun searchRoot(own: Long, opponent: Long, order: List<Int>, depth: Int): IntArray {
		val scores = IntArray(order.size)
		var top = -INFINITY
		order.forEachIndexed { index, cell ->
			val flipped = ReversiBitboards.flips(own, opponent, cell)
			val alpha = if (top == -INFINITY) -INFINITY else top - 1
			val score = -negamax(opponent xor flipped, own or flipped or bit(cell), depth - 1, -INFINITY, -alpha, 1)
			scores[index] = score
			if (score > top) top = score
		}
		return scores
	}

	/** Value of the position for the side to move ([own]). */
	private fun negamax(own: Long, opponent: Long, depth: Int, alphaIn: Int, beta: Int, ply: Int): Int {
		if (timed && (++nodes and 1023L) == 0L && budget.expired()) throw outOfTime
		val moves = ReversiBitboards.moves(own, opponent)
		if (moves == 0L) {
			if (ReversiBitboards.moves(opponent, own) == 0L) return finalScore(own, opponent)
			// Forced pass: the same depth continues with the other side to move.
			return -negamax(opponent, own, depth, -beta, -alphaIn, ply + 1)
		}
		if (depth <= 0) return evaluator.score(own, opponent, moves)

		val slot = (((own * HASH_OWN) xor (opponent * HASH_OPPONENT)) ushr tableShift).toInt()
		var tableCell = -1
		if (tableOwn[slot] == own && tableOpponent[slot] == opponent) {
			val entry = tableEntries[slot]
			tableCell = (entry ushr 42 and 0x7FL).toInt() - 1
			if ((entry ushr 32 and 0xFFL).toInt() >= depth) {
				val stored = entry.toInt()
				when ((entry ushr 40 and 3L).toInt()) {
					EXACT -> return stored
					LOWER -> if (stored >= beta) return stored
					UPPER -> if (stored <= alphaIn) return stored
				}
			}
		}

		val count = orderMoves(own, opponent, moves, depth, tableCell, ply)
		val cells = moveCells[ply]
		val flips = moveFlips[ply]
		var alpha = alphaIn
		var best = -INFINITY
		var bestCell = cells[0]
		for (index in 0 until count) {
			val cell = cells[index]
			val flipped = flips[index]
			val score = -negamax(opponent xor flipped, own or flipped or bit(cell), depth - 1, -beta, -alpha, ply + 1)
			if (score > best) {
				best = score
				bestCell = cell
			}
			if (score > alpha) {
				alpha = score
				if (alpha >= beta) break
			}
		}
		val flag = when {
			best <= alphaIn -> UPPER
			best >= beta -> LOWER
			else -> EXACT
		}
		tableOwn[slot] = own
		tableOpponent[slot] = opponent
		tableEntries[slot] = (best.toLong() and 0xFFFFFFFFL) or (depth.toLong() shl 32) or (flag.toLong() shl 40) or ((bestCell + 1).toLong() shl 42)
		return best
	}

	/**
	 * Fills this ply's buffers with the moves sorted best first: the table move, then (deep in the tree) the
	 * moves leaving the opponent the fewest replies, which cuts the tree most in Reversi, then square weight.
	 */
	private fun orderMoves(own: Long, opponent: Long, moves: Long, depth: Int, tableCell: Int, ply: Int): Int {
		val cells = moveCells[ply]
		val flips = moveFlips[ply]
		val scores = moveScores[ply]
		var count = 0
		var remaining = moves
		while (remaining != 0L) {
			val cell = numberOfTrailingZeros(remaining)
			remaining = remaining and (remaining - 1)
			val flipped = ReversiBitboards.flips(own, opponent, cell)
			val score = when {
				cell == tableCell -> Int.MAX_VALUE
				depth >= MOBILITY_ORDER_DEPTH ->
					ReversiEvaluation.squareWeight(cell) - REPLY_WEIGHT * bitCount(ReversiBitboards.moves(opponent xor flipped, own or flipped or bit(cell)))
				else -> ReversiEvaluation.squareWeight(cell)
			}
			var index = count++
			while (index > 0 && scores[index - 1] < score) {
				scores[index] = scores[index - 1]
				cells[index] = cells[index - 1]
				flips[index] = flips[index - 1]
				index--
			}
			scores[index] = score
			cells[index] = cell
			flips[index] = flipped
		}
		return count
	}

	private fun finalScore(own: Long, opponent: Long): Int {
		val margin = bitCount(own) - bitCount(opponent)
		return when {
			margin > 0 -> WIN + margin
			margin < 0 -> -WIN + margin
			else -> 0
		}
	}

	private class OutOfTime : RuntimeException(null, null, false, false)

	companion object {
		/** Scores of finished games start here; heuristic values stay far below. */
		const val WIN = 1_000_000
		private const val INFINITY = WIN * 2

		// 60 moves plus at most one forced pass after each of them.
		private const val MAX_PLY = 128
		private const val MAX_MOVES = 64
		private const val MOBILITY_ORDER_DEPTH = 3
		private const val REPLY_WEIGHT = 12

		private const val EXACT = 0
		private const val LOWER = 1
		private const val UPPER = 2
		private const val HASH_OWN = -0x61c8864680b583ebL
		private const val HASH_OPPONENT = -0x3d4d51c2d82b14b1L
	}
}
