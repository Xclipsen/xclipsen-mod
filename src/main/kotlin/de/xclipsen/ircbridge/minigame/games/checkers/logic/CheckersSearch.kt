package de.xclipsen.ircbridge.minigame.games.checkers.logic

import de.xclipsen.ircbridge.minigame.core.AiBudget
import de.xclipsen.ircbridge.minigame.games.checkers.logic.CheckersBitboards.CROWN
import de.xclipsen.ircbridge.minigame.games.checkers.logic.CheckersBitboards.DARK
import de.xclipsen.ircbridge.minigame.games.checkers.logic.CheckersBitboards.JUMP
import de.xclipsen.ircbridge.minigame.games.checkers.logic.CheckersBitboards.STEP
import de.xclipsen.ircbridge.minigame.games.checkers.logic.CheckersBitboards.ZOBRIST_PIECE
import de.xclipsen.ircbridge.minigame.games.checkers.logic.CheckersBitboards.ZOBRIST_QUIET
import de.xclipsen.ircbridge.minigame.games.checkers.logic.CheckersBitboards.ZOBRIST_SIDE
import de.xclipsen.ircbridge.minigame.games.checkers.logic.CheckersBitboards.firstDirection
import de.xclipsen.ircbridge.minigame.games.checkers.logic.CheckersBitboards.lastDirection
import kotlin.math.abs

/** One move as the search sees it: [taken] is the bitboard of jumped pieces, [crown] marks a man being crowned. */
internal data class SearchMove(val from: Int, val to: Int, val taken: Long, val crown: Boolean) {
	companion object {
		/** The search's form of [path], a legal path of the side to move in [state]. */
		fun of(state: CheckersState, path: List<Int>): SearchMove {
			val taken = CheckersRules.jumpedSquares(path).fold(0L) { mask, square -> mask or (1L shl square) }
			val crown = !CheckersRules.isKing(state.board[path.first()]) && path.last() / CheckersRules.SIZE == CheckersRules.crownRow(state.turn)
			return SearchMove(path.first(), path.last(), taken, crown)
		}
	}
}

/**
 * Alpha-beta (PVS) search with iterative deepening, a transposition table, killer/history move ordering and
 * a capture extension at the horizon (captures are forced, so a horizon in the middle of an exchange would
 * misjudge material). Positions are bitboards kept in per-ply arrays (copy-make), so nodes allocate nothing.
 * Scores are from the side to move. One instance serves one decision on one thread.
 */
internal class CheckersSearch(private val budget: AiBudget, tableBits: Int) {
	private val pieces0 = LongArray(STACK)
	private val pieces1 = LongArray(STACK)
	private val kings = LongArray(STACK)
	private val hashes = LongArray(STACK)
	private val quiet = IntArray(STACK)
	private val side = IntArray(STACK)
	private val lists = Array(STACK) { MoveList() }
	private val killers = IntArray(STACK * 2) { NO_MOVE }
	private val history = IntArray(CheckersRules.CELLS * CheckersRules.CELLS)
	private val tableMask = (1L shl tableBits) - 1
	private val tableKeys = LongArray(1 shl tableBits)
	private val tableData = LongArray(1 shl tableBits)

	private var nodes = 0L

	// Depth 1 always completes, so the budget is only polled from depth 2 on.
	private var checkBudget = false

	/**
	 * Index into [rootMoves] (the legal moves of [state], in any order; ties go to the earlier one) of the best
	 * move found within [maxDepth] plies and the budget. At least depth 1 is always completed.
	 */
	fun bestMove(state: CheckersState, rootMoves: List<SearchMove>, maxDepth: Int): Int {
		load(state)
		val root = lists[0]
		root.clear()
		rootMoves.forEach { root.add(it.from, it.to, it.taken, it.crown, dedupe = false) }
		val startNanos = System.nanoTime()
		val remainingMillis = budget.remainingMillis()
		val halfBudgetNanos = if (remainingMillis > Long.MAX_VALUE / 1_000_000L) Long.MAX_VALUE else remainingMillis * 500_000L
		val scores = IntArray(root.size)
		var order = (0 until root.size).toList()
		var best = order.first()
		for (depth in 1..maxDepth.coerceIn(1, MAX_PLY - 1)) {
			var alpha = -INFINITY
			var iterationBest = -1
			checkBudget = depth > 1
			try {
				for ((position, index) in order.withIndex()) {
					make(0, root, index)
					var score = if (position == 0) {
						-negamax(1, depth - 1, -INFINITY, INFINITY)
					} else {
						-negamax(1, depth - 1, -alpha - 1, -alpha)
					}
					if (position > 0 && score > alpha) score = -negamax(1, depth - 1, -INFINITY, -alpha)
					scores[index] = score
					if (score > alpha) {
						alpha = score
						iterationBest = index
					}
				}
			} catch (_: OutOfTime) {
				// The previous best is searched first, so any move that completed above it is genuinely better.
				if (iterationBest >= 0) best = iterationBest
				break
			}
			best = iterationBest
			order = order.sortedByDescending { if (it == best) Int.MAX_VALUE else scores[it] }
			val decided = abs(alpha) >= WIN - MAX_PLY
			if (decided || System.nanoTime() - startNanos > halfBudgetNanos) break
		}
		return best
	}

	/** Static score of the position after each move, from the mover's point of view (no search). */
	fun staticScores(state: CheckersState, rootMoves: List<SearchMove>): IntArray {
		load(state)
		val root = lists[0]
		root.clear()
		rootMoves.forEach { root.add(it.from, it.to, it.taken, it.crown, dedupe = false) }
		return IntArray(root.size) { index ->
			make(0, root, index)
			generate(1, lists[1])
			when {
				lists[1].size == 0 -> WIN
				quiet[1] >= CheckersRules.QUIET_PLY_LIMIT -> 0
				else -> -evaluate(1)
			}
		}
	}

	/** The moves this search generates for the side to move of [state]; tests compare them with the rules. */
	fun generatedMoves(state: CheckersState): List<SearchMove> {
		load(state)
		val list = lists[0]
		generate(0, list)
		return List(list.size) { SearchMove(list.from[it], list.to[it], list.taken[it], list.crown[it]) }
	}

	private fun load(state: CheckersState) {
		var own0 = 0L
		var own1 = 0L
		var crowned = 0L
		state.board.forEachIndexed { square, cell ->
			if (cell == CheckersRules.EMPTY) return@forEachIndexed
			val bit = 1L shl square
			if (CheckersRules.ownerOf(cell) == 0) own0 = own0 or bit else own1 = own1 or bit
			if (CheckersRules.isKing(cell)) crowned = crowned or bit
		}
		pieces0[0] = own0
		pieces1[0] = own1
		kings[0] = crowned
		side[0] = state.turn
		quiet[0] = state.quietPlies
		var hash = ZOBRIST_QUIET[state.quietPlies.coerceAtMost(CheckersRules.QUIET_PLY_LIMIT)]
		if (state.turn == 1) hash = hash xor ZOBRIST_SIDE
		for (square in 0 until CheckersRules.CELLS) {
			val cell = state.board[square]
			if (cell != CheckersRules.EMPTY) hash = hash xor ZOBRIST_PIECE[cell][square]
		}
		hashes[0] = hash
	}

	private fun negamax(ply: Int, depth: Int, alphaIn: Int, beta: Int): Int {
		nodes++
		if (checkBudget && nodes and 1023L == 0L && budget.expired()) throw OutOfTime()
		val list = lists[ply]
		generate(ply, list)
		if (list.size == 0) return -WIN + ply
		if (quiet[ply] >= CheckersRules.QUIET_PLY_LIMIT) return 0
		if (ply >= MAX_PLY || (depth <= 0 && !list.captures)) return evaluate(ply)

		var alpha = alphaIn
		val key = hashes[ply]
		val slot = (key and tableMask).toInt()
		var tableMove = NO_MOVE
		if (tableKeys[slot] == key) {
			val data = tableData[slot]
			tableMove = (data ushr 42).toInt() and 0xFFF
			if (depth > 0 && ((data ushr 32).toInt() and 0xFF) >= depth) {
				val stored = fromTable(data.toInt(), ply)
				when ((data ushr 40).toInt() and 3) {
					EXACT -> return stored
					LOWER -> if (stored >= beta) return stored
					UPPER -> if (stored <= alpha) return stored
				}
			}
		}

		scoreMoves(ply, list, tableMove)
		var best = -INFINITY
		var bestKey = NO_MOVE
		for (position in 0 until list.size) {
			list.selectBest(position)
			make(ply, list, position)
			var score = if (position == 0) {
				-negamax(ply + 1, depth - 1, -beta, -alpha)
			} else {
				-negamax(ply + 1, depth - 1, -alpha - 1, -alpha)
			}
			if (position > 0 && score > alpha && score < beta) score = -negamax(ply + 1, depth - 1, -beta, -alpha)
			if (score > best) {
				best = score
				bestKey = list.key(position)
			}
			if (score > alpha) alpha = score
			if (alpha >= beta) {
				if (!list.captures) rememberCutoff(ply, list.key(position), depth)
				break
			}
		}

		if (depth > 0) {
			val flag = when {
				best <= alphaIn -> UPPER
				best >= beta -> LOWER
				else -> EXACT
			}
			tableKeys[slot] = key
			tableData[slot] = (toTable(best, ply).toLong() and 0xFFFFFFFFL) or
				(depth.coerceAtMost(0xFF).toLong() shl 32) or (flag.toLong() shl 40) or (bestKey.toLong() shl 42)
		}
		return best
	}

	private fun rememberCutoff(ply: Int, move: Int, depth: Int) {
		if (killers[ply * 2] != move) {
			killers[ply * 2 + 1] = killers[ply * 2]
			killers[ply * 2] = move
		}
		val index = (move and 0x3F) * CheckersRules.CELLS + (move ushr 6)
		history[index] = (history[index] + depth * depth).coerceAtMost(HISTORY_CAP)
	}

	private fun scoreMoves(ply: Int, list: MoveList, tableMove: Int) {
		val killer1 = killers[ply * 2]
		val killer2 = killers[ply * 2 + 1]
		val crowned = kings[ply]
		for (index in 0 until list.size) {
			val key = list.key(index)
			var score = when {
				key == tableMove -> 1_000_000
				list.captures -> 10_000 + 100 * list.taken[index].countOneBits() + 50 * (list.taken[index] and crowned).countOneBits()
				key == killer1 -> 4_000
				key == killer2 -> 3_500
				else -> history[list.from[index] * CheckersRules.CELLS + list.to[index]]
			}
			if (list.crown[index]) score += 5_000
			list.score[index] = score
		}
	}

	private fun evaluate(ply: Int): Int {
		val score = CheckersEvaluation.score(pieces0[ply], pieces1[ply], kings[ply], quiet[ply])
		return if (side[ply] == 0) score else -score
	}

	/** Fills [list] with the legal moves of the side to move at [ply]; jumps exclude steps. */
	private fun generate(ply: Int, list: MoveList) {
		list.clear()
		val seat = side[ply]
		val own = if (seat == 0) pieces0[ply] else pieces1[ply]
		val opponent = if (seat == 0) pieces1[ply] else pieces0[ply]
		val crowned = kings[ply]
		val empty = DARK and (own or opponent).inv()
		var rest = own
		while (rest != 0L) {
			val from = rest.countTrailingZeroBits()
			rest = rest and (rest - 1)
			// The moving piece is lifted, so a king's capture loop may end on its own origin.
			collectJumps(list, from, from, crowned and (1L shl from) != 0L, seat, opponent, empty or (1L shl from), 0L)
		}
		if (list.size > 0) {
			list.captures = true
			return
		}
		rest = own
		while (rest != 0L) {
			val from = rest.countTrailingZeroBits()
			rest = rest and (rest - 1)
			val king = crowned and (1L shl from) != 0L
			for (direction in firstDirection(king, seat)..lastDirection(king, seat)) {
				val to = STEP[direction][from]
				if (to >= 0 && empty and (1L shl to) != 0L) list.add(from, to, 0L, !king && CROWN[seat] and (1L shl to) != 0L, dedupe = false)
			}
		}
	}

	private fun collectJumps(list: MoveList, from: Int, at: Int, king: Boolean, seat: Int, opponent: Long, empty: Long, taken: Long) {
		var extended = false
		for (direction in firstDirection(king, seat)..lastDirection(king, seat)) {
			val land = JUMP[direction][at]
			if (land < 0 || empty and (1L shl land) == 0L) continue
			val over = 1L shl STEP[direction][at]
			if (opponent and taken.inv() and over == 0L) continue
			extended = true
			if (!king && CROWN[seat] and (1L shl land) != 0L) {
				list.add(from, land, taken or over, crown = true, dedupe = true)
				continue
			}
			collectJumps(list, from, land, king, seat, opponent, empty, taken or over)
		}
		if (!extended && taken != 0L) list.add(from, at, taken, crown = false, dedupe = true)
	}

	/** Copy-make: writes the position after move [index] of [list] into ply + 1. */
	private fun make(ply: Int, list: MoveList, index: Int) {
		val next = ply + 1
		val seat = side[ply]
		val from = list.from[index]
		val to = list.to[index]
		val taken = list.taken[index]
		val crown = list.crown[index]
		val fromBit = 1L shl from
		val toBit = 1L shl to
		val crownedBefore = kings[ply]
		val wasKing = crownedBefore and fromBit != 0L
		val moverPiece = seat + if (wasKing) 2 else 0
		var hash = hashes[ply] xor ZOBRIST_PIECE[moverPiece][from] xor ZOBRIST_PIECE[if (crown) seat + 2 else moverPiece][to] xor ZOBRIST_SIDE
		var rest = taken
		while (rest != 0L) {
			val square = rest.countTrailingZeroBits()
			rest = rest and (rest - 1)
			hash = hash xor ZOBRIST_PIECE[1 - seat + if (crownedBefore and (1L shl square) != 0L) 2 else 0][square]
		}
		val quietPlies = if (taken != 0L || crown) 0 else quiet[ply] + 1
		hash = hash xor ZOBRIST_QUIET[quiet[ply].coerceAtMost(CheckersRules.QUIET_PLY_LIMIT)] xor
			ZOBRIST_QUIET[quietPlies.coerceAtMost(CheckersRules.QUIET_PLY_LIMIT)]
		var crownedAfter = crownedBefore and taken.inv()
		if (wasKing) crownedAfter = (crownedAfter and fromBit.inv()) or toBit else if (crown) crownedAfter = crownedAfter or toBit
		if (seat == 0) {
			pieces0[next] = (pieces0[ply] and fromBit.inv()) or toBit
			pieces1[next] = pieces1[ply] and taken.inv()
		} else {
			pieces1[next] = (pieces1[ply] and fromBit.inv()) or toBit
			pieces0[next] = pieces0[ply] and taken.inv()
		}
		kings[next] = crownedAfter
		side[next] = 1 - seat
		quiet[next] = quietPlies
		hashes[next] = hash
	}

	// Mate scores are stored relative to the node so they stay correct when reached at another ply.
	private fun toTable(score: Int, ply: Int): Int = when {
		score >= WIN - MAX_PLY * 2 -> score + ply
		score <= -WIN + MAX_PLY * 2 -> score - ply
		else -> score
	}

	private fun fromTable(score: Int, ply: Int): Int = when {
		score >= WIN - MAX_PLY * 2 -> score - ply
		score <= -WIN + MAX_PLY * 2 -> score + ply
		else -> score
	}

	/** Growable move buffer of one ply; [key] packs from/to for killers and the transposition table. */
	private class MoveList {
		var size = 0
		var captures = false
		var from = IntArray(INITIAL_CAPACITY)
		var to = IntArray(INITIAL_CAPACITY)
		var taken = LongArray(INITIAL_CAPACITY)
		var crown = BooleanArray(INITIAL_CAPACITY)
		var score = IntArray(INITIAL_CAPACITY)

		fun clear() {
			size = 0
			captures = false
		}

		fun key(index: Int): Int = from[index] or (to[index] shl 6)

		fun add(from: Int, to: Int, taken: Long, crown: Boolean, dedupe: Boolean) {
			// Different jump orders that capture the same pieces and end on the same square are one move here.
			if (dedupe) {
				for (index in 0 until size) {
					if (this.from[index] == from && this.to[index] == to && this.taken[index] == taken) return
				}
			}
			if (size == this.from.size) grow()
			this.from[size] = from
			this.to[size] = to
			this.taken[size] = taken
			this.crown[size] = crown
			size++
		}

		/** Selection-sort step: moves the best-scored remaining move to [position]. */
		fun selectBest(position: Int) {
			var best = position
			for (index in position + 1 until size) {
				if (score[index] > score[best]) best = index
			}
			if (best == position) return
			swap(from, position, best)
			swap(to, position, best)
			swap(score, position, best)
			taken[position] = taken[best].also { taken[best] = taken[position] }
			crown[position] = crown[best].also { crown[best] = crown[position] }
		}

		private fun swap(array: IntArray, first: Int, second: Int) {
			array[first] = array[second].also { array[second] = array[first] }
		}

		private fun grow() {
			val capacity = from.size * 2
			from = from.copyOf(capacity)
			to = to.copyOf(capacity)
			taken = taken.copyOf(capacity)
			crown = crown.copyOf(capacity)
			score = score.copyOf(capacity)
		}
	}

	private class OutOfTime : RuntimeException(null, null, false, false)

	companion object {
		const val WIN = 1_000_000
		const val MAX_PLY = 64
		private const val STACK = MAX_PLY + 2
		private const val INFINITY = WIN + 1
		private const val INITIAL_CAPACITY = 48
		private const val NO_MOVE = 0xFFF
		private const val HISTORY_CAP = 3_000
		private const val EXACT = 0
		private const val LOWER = 1
		private const val UPPER = 2
	}
}
