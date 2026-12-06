package de.xclipsen.ircbridge.minigame.games.tictactoe

import de.xclipsen.ircbridge.minigame.core.AiBudget
import de.xclipsen.ircbridge.minigame.core.Difficulty
import de.xclipsen.ircbridge.minigame.games.tictactoe.logic.TicTacToeAi
import de.xclipsen.ircbridge.minigame.games.tictactoe.logic.TicTacToeRules
import de.xclipsen.ircbridge.minigame.games.tictactoe.logic.TicTacToeState
import com.google.gson.JsonObject
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class TicTacToeAiTest {
	private fun play(first: Difficulty, second: Difficulty, seed: Int): Int? {
		val random = Random(seed)
		var state: TicTacToeState = TicTacToeRules.initialState(JsonObject(), seed % 2, random)
		while (TicTacToeRules.outcome(state) == null) {
			val seat = TicTacToeRules.actors(state).single()
			val difficulty = if (seat == 0) first else second
			val action = TicTacToeAi.chooseAction(state, seat, difficulty, random, AiBudget.unlimited())
			assertNull(TicTacToeRules.validate(state, seat, action), "AI chose an illegal move")
			state = TicTacToeRules.apply(state, seat, action)
		}
		return TicTacToeRules.outcome(state)!!.winnerSeat
	}

	@Test
	fun hardNeverLoses() {
		repeat(60) { seed ->
			assertNotEquals(1, play(Difficulty.HARD, Difficulty.EASY, seed), "Hard lost against Easy (seed $seed)")
			assertNotEquals(1, play(Difficulty.HARD, Difficulty.NORMAL, seed), "Hard lost against Normal (seed $seed)")
		}
	}

	@Test
	fun hardAgainstHardIsAlwaysADraw() {
		repeat(10) { seed -> assertEquals(null, play(Difficulty.HARD, Difficulty.HARD, seed)) }
	}

	@Test
	fun hardBeatsEasyOften() {
		val wins = (0 until 60).count { play(Difficulty.HARD, Difficulty.EASY, it) == 0 }
		assertTrue(wins >= 30, "Hard won only $wins of 60 games against Easy")
	}
}
