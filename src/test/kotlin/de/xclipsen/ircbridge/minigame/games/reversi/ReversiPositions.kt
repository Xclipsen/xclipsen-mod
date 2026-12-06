package de.xclipsen.ircbridge.minigame.games.reversi

import com.google.gson.JsonObject
import de.xclipsen.ircbridge.minigame.games.reversi.logic.ReversiAction
import de.xclipsen.ircbridge.minigame.games.reversi.logic.ReversiRules
import de.xclipsen.ircbridge.minigame.games.reversi.logic.ReversiState
import kotlin.random.Random
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** Test positions shared by the Reversi rule and AI tests. */
internal object ReversiPositions {
	private val rules = ReversiRules

	fun initial(startingSeat: Int = 0): ReversiState = rules.initialState(JsonObject(), startingSeat, Random(0))

	/** Builds a position from eight rows of '.', '0' and '1' (row 0 first). */
	fun of(vararg rows: String, turn: Int, startingSeat: Int = 0): ReversiState {
		assertEquals(8, rows.size)
		val cells = rows.joinToString("")
		assertEquals(64, cells.length)
		var discs0 = 0L
		var discs1 = 0L
		cells.forEachIndexed { cell, owner ->
			when (owner) {
				'0' -> discs0 = discs0 or (1L shl cell)
				'1' -> discs1 = discs1 or (1L shl cell)
			}
		}
		return ReversiState(discs0, discs1, turn, startingSeat, null, 0L)
	}

	/** Plays [cells] in order, each by the seat to move. */
	fun play(state: ReversiState, vararg cells: Int): ReversiState = cells.fold(state) { current, cell ->
		val action = ReversiAction(cell)
		assertNull(rules.validate(current, current.turn, action), "cell $cell rejected in ${rules.encode(current)}")
		rules.apply(current, current.turn, action)
	}

	/** Unfinished positions reached by random play, [minPlies] to [maxPlies] plies deep. */
	fun random(count: Int, seed: Int, minPlies: Int = 0, maxPlies: Int = 58): List<ReversiState> {
		val random = Random(seed)
		val positions = ArrayList<ReversiState>(count)
		while (positions.size < count) {
			var state = initial(random.nextInt(2))
			repeat(random.nextInt(minPlies, maxPlies + 1)) {
				if (rules.outcome(state) == null) state = rules.apply(state, state.turn, rules.legalActions(state, state.turn).random(random))
			}
			if (rules.outcome(state) == null) positions += state
		}
		return positions
	}

	/** After seat 0 takes 2, seat 1 (left with 62) cannot move, so seat 0 plays 61 and nobody can move any more. */
	val PASS_THEN_WIPEOUT: ReversiState = of(
		"01......", "........", "........", "........", "........", "........", "........", "......10",
		turn = 0,
	)

	/** Seat 0 fills the last cell (63) and flips 62: 32 discs each. */
	val LAST_MOVE_DRAW: ReversiState = of(
		"00000000", "00000000", "00000000", "00011111", "11111111", "11111111", "11111100", "1111101.",
		turn = 0,
	)
}
