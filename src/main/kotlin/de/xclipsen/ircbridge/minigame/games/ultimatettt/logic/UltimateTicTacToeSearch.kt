package de.xclipsen.ircbridge.minigame.games.ultimatettt.logic

import de.xclipsen.ircbridge.minigame.core.AiBudget
import java.lang.Integer.bitCount
import kotlin.math.abs
import kotlin.random.Random

/**
 * Negamax with alpha-beta pruning and iterative deepening for Easy and Normal. Immediate game wins are
 * resolved exactly at every node; leaves are scored by [evaluate]. One instance per decision; not thread-safe.
 */
internal class UltimateTicTacToeSearch(private val budget: AiBudget) {
	private val stack = Array(MAX_PLY + 2) { UltimateTicTacToePosition() }
	private val moveLists = Array(MAX_PLY + 1) { IntArray(81) }
	private val orderScores = Array(MAX_PLY + 1) { IntArray(81) }
	private val outOfTime = OutOfTime()
	private var timed = false
	private var nodes = 0L

	/** Deepest fully searched depth of the last [bestMove] call. */
	var completedDepth: Int = 0
		private set

	/** Best move for the side to move of [start] after searching at most [maxDepth] plies; ties are broken randomly. */
	fun bestMove(start: UltimateTicTacToePosition, maxDepth: Int, random: Random): Int {
		completedDepth = 0
		stack[0].copyFrom(start)
		start.winningMove().takeIf { it >= 0 }?.let { return it }
		var order = moveLists[0].copyOf(orderedMoves(0)).toList()
		require(order.isNotEmpty()) { "No legal Ultimate Tic-Tac-Toe move" }
		var best = listOf(order.first())
		for (depth in 1..maxDepth.coerceIn(1, MAX_PLY)) {
			// Depth 1 costs at most 81 evaluations and always completes, so there is a searched answer even on a tiny budget.
			timed = depth > 1
			val scores = try {
				searchRoot(order, depth)
			} catch (_: OutOfTime) {
				break
			}
			completedDepth = depth
			val top = scores.max()
			best = order.filterIndexed { index, _ -> scores[index] == top }
			order = order.indices.sortedByDescending { scores[it] }.map { order[it] }
			if (abs(top) >= MATE_BOUND || budget.expired()) break
		}
		return best.random(random)
	}

	/** Scores every root move; moves tied with the best get exact scores so the caller can pick among them. */
	private fun searchRoot(order: List<Int>, depth: Int): IntArray {
		val scores = IntArray(order.size)
		var bestScore = -INFINITY
		order.forEachIndexed { index, move ->
			stack[1].copyFrom(stack[0])
			stack[1].play(move)
			val alpha = if (bestScore == -INFINITY) -INFINITY else bestScore - 1
			val score = -negamax(1, depth - 1, -INFINITY, -alpha)
			scores[index] = score
			if (score > bestScore) bestScore = score
		}
		return scores
	}

	/** Value for the side to move at [ply]; mate scores are WIN minus the ply of the deciding mark. */
	private fun negamax(ply: Int, depth: Int, alphaIn: Int, beta: Int): Int {
		val position = stack[ply]
		when (position.winner) {
			RUNNING -> Unit
			DRAW -> return 0
			else -> return -(WIN - ply)
		}
		if (position.winningMove() >= 0) return WIN - ply - 1
		if (depth <= 0) return evaluate(position)
		if (timed && (++nodes and 1023L) == 0L && budget.expired()) throw outOfTime

		var alpha = alphaIn
		var best = -INFINITY
		val moves = moveLists[ply]
		val child = stack[ply + 1]
		for (index in 0 until orderedMoves(ply)) {
			child.copyFrom(position)
			child.play(moves[index])
			val score = -negamax(ply + 1, depth - 1, -beta, -alpha)
			if (score > best) best = score
			if (score > alpha) {
				alpha = score
				if (alpha >= beta) break
			}
		}
		return best
	}

	/** Fills `moveLists[ply]` with the legal moves, promising ones first, and returns their number. */
	private fun orderedMoves(ply: Int): Int {
		val position = stack[ply]
		val moves = moveLists[ply]
		val scores = orderScores[ply]
		val count = position.moves(moves)
		val seat = position.toMove
		val decided = position.decided
		for (index in 0 until count) {
			val move = moves[index]
			val target = move % 9
			var score = 0
			if (position.winsBoard(move, seat)) score += 4
			if (position.winsBoard(move, 1 - seat)) score += 2
			// Sending the opponent to a decided board hands them a free choice.
			if (decided and (1 shl target) != 0) score -= 3
			var slot = index
			while (slot > 0 && scores[slot - 1] < score) {
				scores[slot] = scores[slot - 1]
				moves[slot] = moves[slot - 1]
				slot--
			}
			scores[slot] = score
			moves[slot] = move
		}
		return count
	}

	private class OutOfTime : RuntimeException(null, null, false, false)

	companion object {
		const val WIN = 1_000_000
		private const val MATE_BOUND = WIN - 200
		private const val INFINITY = WIN + 1
		private const val MAX_PLY = 8

		// Board weights: the centre lies on four big lines, corners on three, edges on two.
		private val BOARD_WEIGHTS = intArrayOf(3, 2, 3, 2, 4, 2, 3, 2, 3)
		private const val WON_BOARD = 40
		private val BIG_LINE_SCORES = intArrayOf(0, 20, 90, 0)
		private val SMALL_LINE_SCORES = intArrayOf(0, 1, 6, 0)
		private const val FREE_CHOICE = 25

		/** Heuristic value of a running position for its side to move. */
		fun evaluate(position: UltimateTicTacToePosition): Int {
			val me = position.toMove
			val score = sideScore(position, me) - sideScore(position, 1 - me)
			return if (position.active < 0) score + FREE_CHOICE else score
		}

		private fun sideScore(position: UltimateTicTacToePosition, seat: Int): Int {
			val mine = position.won[seat]
			val blocked = position.won[1 - seat] or position.drawn
			var score = 0
			for (line in LINE_MASKS) {
				if (line and blocked == 0) score += BIG_LINE_SCORES[bitCount(line and mine)]
			}
			for (board in 0 until 9) {
				val bit = 1 shl board
				if (mine and bit != 0) {
					score += WON_BOARD * BOARD_WEIGHTS[board]
					continue
				}
				if (blocked and bit != 0) continue
				// A small board only matters through the big lines it can still help to complete.
				val usefulLines = LINES_THROUGH[board].count { it and blocked == 0 }
				if (usefulLines == 0) continue
				val own = position.marks[seat * 9 + board]
				val theirs = position.marks[(1 - seat) * 9 + board]
				var local = 0
				for (line in LINE_MASKS) {
					if (line and theirs == 0) local += SMALL_LINE_SCORES[bitCount(line and own)]
				}
				score += local * (1 + usefulLines)
			}
			return score
		}
	}
}
