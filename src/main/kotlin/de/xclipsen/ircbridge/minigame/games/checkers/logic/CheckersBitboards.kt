package de.xclipsen.ircbridge.minigame.games.checkers.logic

/**
 * Precomputed tables for the AI's bitboard search: bit i of a Long is board index i (row * 8 + col).
 * Directions 0/1 lead up (towards row 0, seat 0's crown row), 2/3 lead down.
 */
internal object CheckersBitboards {
	private const val SIZE = CheckersRules.SIZE
	private val DELTAS = arrayOf(-1 to -1, -1 to 1, 1 to -1, 1 to 1)

	/** Neighbour square per direction, or -1 off the board. */
	val STEP: Array<IntArray> = Array(4) { direction -> IntArray(CheckersRules.CELLS) { square -> offset(square, direction, 1) } }

	/** Landing square of a jump per direction (the jumped square is [STEP]), or -1 off the board. */
	val JUMP: Array<IntArray> = Array(4) { direction -> IntArray(CheckersRules.CELLS) { square -> offset(square, direction, 2) } }

	/** The 32 playable squares. */
	val DARK: Long = (0 until CheckersRules.CELLS).filter { (it / SIZE + it % SIZE) % 2 == 1 }.fold(0L) { mask, square -> mask or (1L shl square) }

	/** Crown row mask per seat. */
	val CROWN: LongArray = longArrayOf(0xFFL, 0xFFL shl (SIZE * (SIZE - 1)))

	/** Zobrist keys: [piece][square] with piece = seat + 2 for kings, plus side to move and quiet-ply count. */
	val ZOBRIST_PIECE: Array<LongArray>
	val ZOBRIST_QUIET: LongArray
	val ZOBRIST_SIDE: Long

	init {
		var seed = 0x2545F4914F6CDD1DL
		fun next(): Long {
			seed += -0x61C8864680B583EBL
			var z = seed
			z = (z xor (z ushr 30)) * -0x40A7B892E31B1A47L
			z = (z xor (z ushr 27)) * -0x6B2FB644ECCEEE15L
			return z xor (z ushr 31)
		}
		ZOBRIST_PIECE = Array(4) { LongArray(CheckersRules.CELLS) { next() } }
		ZOBRIST_QUIET = LongArray(CheckersRules.QUIET_PLY_LIMIT + 1) { next() }
		ZOBRIST_SIDE = next()
	}

	/** First direction a piece may use: men of seat 0 use 0..1, men of seat 1 use 2..3, kings 0..3. */
	fun firstDirection(king: Boolean, seat: Int): Int = if (king || seat == 0) 0 else 2

	fun lastDirection(king: Boolean, seat: Int): Int = if (king || seat == 1) 3 else 1

	private fun offset(square: Int, direction: Int, distance: Int): Int {
		val (dRow, dCol) = DELTAS[direction]
		val row = square / SIZE + dRow * distance
		val col = square % SIZE + dCol * distance
		return if (row in 0 until SIZE && col in 0 until SIZE) row * SIZE + col else -1
	}
}
