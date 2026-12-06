package de.xclipsen.ircbridge.minigame.games.checkers

import com.google.gson.JsonObject
import de.xclipsen.ircbridge.minigame.games.checkers.logic.CheckersRules
import de.xclipsen.ircbridge.minigame.games.checkers.logic.CheckersState
import kotlin.random.Random

/** Position builders shared by the Checkers tests. */
object CheckersPositions {
	const val MAN0 = 0
	const val MAN1 = 1
	const val KING0 = 2
	const val KING1 = 3

	fun sq(row: Int, col: Int): Int = row * CheckersRules.SIZE + col

	fun custom(pieces: Map<Int, Int>, turn: Int = 0, quietPlies: Int = 0): CheckersState =
		CheckersState(List(CheckersRules.CELLS) { pieces[it] ?: CheckersRules.EMPTY }, turn, 0, quietPlies, null)

	/** A running position reached by random play from the start (never finished). */
	fun randomReachable(random: Random): CheckersState {
		while (true) {
			var state = CheckersRules.initialState(JsonObject(), random.nextInt(2), random)
			val plies = random.nextInt(0, 90)
			repeat(plies) {
				if (CheckersRules.outcome(state) != null) return@repeat
				state = CheckersRules.apply(state, state.turn, CheckersRules.legalActions(state, state.turn).random(random))
			}
			if (CheckersRules.outcome(state) == null) return state
		}
	}

	/** A running position with pieces scattered at random, kings included, so long king jumps and loops occur. */
	fun randomScattered(random: Random): CheckersState {
		while (true) {
			val density = random.nextDouble(0.2, 0.8)
			val board = List(CheckersRules.CELLS) { square ->
				val row = square / CheckersRules.SIZE
				val seat = random.nextInt(2)
				val king = random.nextDouble() < 0.35
				when {
					(row + square % CheckersRules.SIZE) % 2 == 0 || random.nextDouble() > density -> CheckersRules.EMPTY
					// A man on its own crown row would already be a king.
					!king && row == CheckersRules.crownRow(seat) -> CheckersRules.EMPTY
					else -> seat + if (king) 2 else 0
				}
			}
			val state = CheckersState(board, random.nextInt(2), 0, random.nextInt(CheckersRules.QUIET_PLY_LIMIT), null)
			if (CheckersRules.outcome(state) == null) return state
		}
	}
}
