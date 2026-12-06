package de.xclipsen.ircbridge.minigame.games.checkers.logic

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sign

/** Static evaluation for the AI search: material, advancement, king centralisation and endgame technique. */
internal object CheckersEvaluation {
	const val MAN = 100
	const val KING = 135
	private const val SIZE = CheckersRules.SIZE
	private const val ENDGAME_PIECES = 10
	private const val HUNT_WEIGHT = 3

	/** Seat 0's men by square (mirrored for seat 1): guarding the back row keeps enemy men from crowning, advanced men are close to crowning. */
	private val MAN_TABLE: IntArray = IntArray(CheckersRules.CELLS) { square ->
		val row = square / SIZE
		val col = square % SIZE
		val advancement = intArrayOf(0, 16, 11, 7, 4, 2, 0, 8)[row]
		val centre = if (row in 3..4 && col in 2..5) 2 else 0
		advancement + centre
	}

	/** Kings are strongest in the centre and weakest in the single corners. */
	private val KING_TABLE: IntArray = IntArray(CheckersRules.CELLS) { square ->
		7 - (abs(2 * (square / SIZE) - 7) + abs(2 * (square % SIZE) - 7)) / 2
	}

	/** Score from seat 0's point of view. */
	fun score(pieces0: Long, pieces1: Long, kings: Long, quietPlies: Int): Int {
		val kings0 = pieces0 and kings
		val kings1 = pieces1 and kings
		val men0 = pieces0 and kings.inv()
		val men1 = pieces1 and kings.inv()
		val material = MAN * (men0.countOneBits() - men1.countOneBits()) + KING * (kings0.countOneBits() - kings1.countOneBits())
		var score = material
		score += tableSum(men0, MAN_TABLE, false) - tableSum(men1, MAN_TABLE, true)
		score += tableSum(kings0, KING_TABLE, false) - tableSum(kings1, KING_TABLE, false)
		if (material != 0) {
			val total = (pieces0 or pieces1).countOneBits()
			// The side ahead wants to trade down, and to make progress before the quiet-ply draw.
			score += material * (24 - total) / 48
			score -= material.sign * quietPlies
			if (total <= ENDGAME_PIECES) {
				score += if (material > 0) -hunt(kings0, pieces1) else hunt(kings1, pieces0)
			}
		}
		return score
	}

	private fun tableSum(squares: Long, table: IntArray, mirrored: Boolean): Int {
		var sum = 0
		var rest = squares
		while (rest != 0L) {
			val square = rest.countTrailingZeroBits()
			rest = rest and (rest - 1)
			sum += table[if (mirrored) CheckersRules.CELLS - 1 - square else square]
		}
		return sum
	}

	/** Sum of the distances from each hunting king to its nearest prey; the stronger side wants it small. */
	private fun hunt(hunters: Long, prey: Long): Int {
		var total = 0
		var rest = hunters
		while (rest != 0L) {
			val square = rest.countTrailingZeroBits()
			rest = rest and (rest - 1)
			var nearest = SIZE
			var targets = prey
			while (targets != 0L) {
				val target = targets.countTrailingZeroBits()
				targets = targets and (targets - 1)
				nearest = min(nearest, max(abs(square / SIZE - target / SIZE), abs(square % SIZE - target % SIZE)))
			}
			total += nearest
		}
		return total * HUNT_WEIGHT
	}
}
