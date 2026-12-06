package de.xclipsen.ircbridge.minigame.games.ultimatettt.logic

import java.lang.Integer.bitCount
import java.lang.Integer.numberOfTrailingZeros

/*
 * Bitboard form of a position for the AI searches. Every 3x3 grid (a small board, or the nine boards) is a
 * 9-bit mask with bit n = cell n, so lines, threats and legal cells are a few table lookups and bit operations
 * and a whole position fits in 22 ints.
 */
internal const val FULL_GRID = 0x1FF
internal const val RUNNING = -1
internal const val DRAW = 2

internal val LINE_MASKS: IntArray = UltimateTicTacToeRules.LINES.map { line -> line.fold(0) { mask, cell -> mask or (1 shl cell) } }.toIntArray()

/** Lines through each cell of a 3x3 grid. */
internal val LINES_THROUGH: Array<IntArray> = Array(9) { cell -> LINE_MASKS.filter { it and (1 shl cell) != 0 }.toIntArray() }

private val HAS_LINE = BooleanArray(1 shl 9) { mask -> LINE_MASKS.any { mask and it == it } }

/** Cells that would complete a line if added to the mask (occupancy by the other seat is not checked). */
internal val COMPLETING = IntArray(1 shl 9) { mask ->
	(0 until 9).fold(0) { cells, cell -> if (mask and (1 shl cell) == 0 && HAS_LINE[mask or (1 shl cell)]) cells or (1 shl cell) else cells }
}

/** Index of the [n]-th set bit (0-based) of [mask]. */
private fun nthBit(mask: Int, n: Int): Int {
	var bits = mask
	repeat(n) { bits = bits and (bits - 1) }
	return numberOfTrailingZeros(bits)
}

/** Mutable position reused across a search so playouts and tree walks allocate nothing; moves are cell indices. */
internal class UltimateTicTacToePosition {
	/** Marks per seat and board at index seat * 9 + board. */
	val marks = IntArray(18)

	/** Boards won per seat. */
	val won = IntArray(2)
	var drawn = 0
	var active = -1
	var toMove = 0

	/** [RUNNING], the winning seat, or [DRAW]. */
	var winner = RUNNING

	val decided: Int get() = won[0] or won[1] or drawn

	fun copyFrom(other: UltimateTicTacToePosition) {
		other.marks.copyInto(marks)
		won[0] = other.won[0]
		won[1] = other.won[1]
		drawn = other.drawn
		active = other.active
		toMove = other.toMove
		winner = other.winner
	}

	fun emptyCells(board: Int): Int = FULL_GRID and (marks[board] or marks[9 + board]).inv()

	/** Boards the side to move may play in. */
	fun playableBoards(): Int = if (active >= 0) 1 shl active else FULL_GRID and decided.inv()

	fun play(move: Int) {
		val board = move / 9
		val cell = move - board * 9
		val seat = toMove
		val mine = marks[seat * 9 + board] or (1 shl cell)
		marks[seat * 9 + board] = mine
		if (HAS_LINE[mine]) {
			won[seat] = won[seat] or (1 shl board)
			if (HAS_LINE[won[seat]]) winner = seat
		} else if (mine or marks[(1 - seat) * 9 + board] == FULL_GRID) {
			drawn = drawn or (1 shl board)
		}
		val decided = decided
		if (winner == RUNNING && decided == FULL_GRID) winner = DRAW
		active = if (decided and (1 shl cell) != 0) -1 else cell
		toMove = 1 - seat
	}

	fun moveCount(): Int {
		var boards = playableBoards()
		var count = 0
		while (boards != 0) {
			count += bitCount(emptyCells(numberOfTrailingZeros(boards)))
			boards = boards and (boards - 1)
		}
		return count
	}

	/** The [n]-th legal move in [moves] order. */
	fun moveAt(n: Int): Int {
		var boards = playableBoards()
		var remaining = n
		while (boards != 0) {
			val board = numberOfTrailingZeros(boards)
			val empty = emptyCells(board)
			val count = bitCount(empty)
			if (remaining < count) return board * 9 + nthBit(empty, remaining)
			remaining -= count
			boards = boards and (boards - 1)
		}
		error("Move $n out of range")
	}

	/** Writes the legal moves (ascending) into [out] and returns their number. */
	fun moves(out: IntArray): Int {
		var boards = playableBoards()
		var count = 0
		while (boards != 0) {
			val board = numberOfTrailingZeros(boards)
			var empty = emptyCells(board)
			while (empty != 0) {
				out[count++] = board * 9 + numberOfTrailingZeros(empty)
				empty = empty and (empty - 1)
			}
			boards = boards and (boards - 1)
		}
		return count
	}

	/** A move that wins the whole game at once for the side to move, or -1. */
	fun winningMove(): Int {
		val seat = toMove
		var boards = COMPLETING[won[seat]] and playableBoards()
		while (boards != 0) {
			val board = numberOfTrailingZeros(boards)
			val cells = COMPLETING[marks[seat * 9 + board]] and emptyCells(board)
			if (cells != 0) return board * 9 + numberOfTrailingZeros(cells)
			boards = boards and (boards - 1)
		}
		return -1
	}

	/** True when [move] wins its small board for the side to move. */
	fun winsBoard(move: Int, seat: Int = toMove): Boolean {
		val board = move / 9
		return COMPLETING[marks[seat * 9 + board]] and (1 shl (move - board * 9)) != 0
	}

	companion object {
		fun of(state: UltimateTicTacToeState): UltimateTicTacToePosition = UltimateTicTacToePosition().apply {
			state.cells.forEachIndexed { index, owner ->
				if (owner == 0 || owner == 1) marks[owner * 9 + index / 9] = marks[owner * 9 + index / 9] or (1 shl index % 9)
			}
			state.boards.forEachIndexed { board, value ->
				when (value) {
					0, 1 -> won[value] = won[value] or (1 shl board)
					UltimateTicTacToeRules.DRAWN -> drawn = drawn or (1 shl board)
				}
			}
			active = state.activeBoard ?: -1
			toMove = state.turn
			winner = UltimateTicTacToeRules.outcome(state)?.let { it.winnerSeat ?: DRAW } ?: RUNNING
		}
	}
}
