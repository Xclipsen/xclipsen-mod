package de.xclipsen.ircbridge.minigame.games.reversi.logic

import java.lang.Long.numberOfTrailingZeros

/*
 * Bitboards: bit i is cell i (index = row * 8 + col, row 0 at the top), so shifting left by 1 moves a disc
 * one column right and shifting left by 8 one row down. The masks drop discs that would wrap around the
 * left or right edge; discs shifted past the top or bottom simply fall off.
 */
internal object ReversiBitboards {
	const val SIZE = 8
	const val CELLS = SIZE * SIZE

	const val EAST = 0
	const val WEST = 1
	const val SOUTH = 2
	const val NORTH = 3
	private const val DIRECTIONS = 8

	private const val LEFT_COLUMN = 0x0101010101010101L
	private const val NOT_LEFT_COLUMN = LEFT_COLUMN.inv()
	private const val NOT_RIGHT_COLUMN = (LEFT_COLUMN shl 7).inv()

	// Even directions shift left (towards higher cells), odd ones right: E, W, S, N, SE, NW, SW, NE.
	private val AMOUNTS = intArrayOf(1, 1, 8, 8, 9, 9, 7, 7)
	private val MASKS = longArrayOf(NOT_LEFT_COLUMN, NOT_RIGHT_COLUMN, -1L, -1L, NOT_LEFT_COLUMN, NOT_RIGHT_COLUMN, NOT_RIGHT_COLUMN, NOT_LEFT_COLUMN)

	fun bit(cell: Int): Long = 1L shl cell

	fun shift(bits: Long, direction: Int): Long =
		(if (direction and 1 == 0) bits shl AMOUNTS[direction] else bits ushr AMOUNTS[direction]) and MASKS[direction]

	/** Cells adjacent (in any of the eight directions) to at least one cell of [bits]. */
	fun neighbours(bits: Long): Long {
		var result = 0L
		for (direction in 0 until DIRECTIONS) result = result or shift(bits, direction)
		return result
	}

	/** Empty cells where the owner of [own] may play: each one brackets at least one line of [opponent] discs. */
	fun moves(own: Long, opponent: Long): Long {
		val empty = (own or opponent).inv()
		var moves = 0L
		for (direction in 0 until DIRECTIONS) {
			var line = shift(own, direction) and opponent
			// A bracketed line holds at most six opponent discs.
			repeat(5) { line = line or (shift(line, direction) and opponent) }
			moves = moves or (shift(line, direction) and empty)
		}
		return moves
	}

	/** Opponent discs turned when the owner of [own] plays [cell]; 0 when the move is not legal. */
	fun flips(own: Long, opponent: Long, cell: Int): Long {
		val move = bit(cell)
		if ((own or opponent) and move != 0L) return 0L
		var flipped = 0L
		for (direction in 0 until DIRECTIONS) {
			var line = 0L
			var next = shift(move, direction)
			while (next and opponent != 0L) {
				line = line or next
				next = shift(next, direction)
			}
			if (next and own != 0L) flipped = flipped or line
		}
		return flipped
	}

	/** Cell indices of the set bits, ascending. */
	fun cells(bits: Long): List<Int> {
		val cells = ArrayList<Int>(java.lang.Long.bitCount(bits))
		var remaining = bits
		while (remaining != 0L) {
			cells += numberOfTrailingZeros(remaining)
			remaining = remaining and (remaining - 1)
		}
		return cells
	}
}
