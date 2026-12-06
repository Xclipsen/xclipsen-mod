package de.xclipsen.ircbridge.minigame.ui

import com.google.gson.JsonObject
import de.xclipsen.ircbridge.minigame.client.MatchMode
import de.xclipsen.ircbridge.minigame.client.MatchPlayer
import de.xclipsen.ircbridge.minigame.client.MatchResult
import de.xclipsen.ircbridge.minigame.client.MatchSnapshot
import de.xclipsen.ircbridge.minigame.client.MatchStatus
import de.xclipsen.ircbridge.minigame.core.jsonObjectOf
import de.xclipsen.ircbridge.minigame.games.tictactoe.TicTacToeView
import de.xclipsen.ircbridge.minigame.games.tictactoe.logic.TicTacToeRules
import de.xclipsen.ircbridge.minigame.games.tictactoe.logic.TicTacToeState
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertSame

/** The reference board reads the engine view the rules produce; this guards that contract (UI test, not core harness). */
class TicTacToeViewTest {
	private fun snapshot(state: TicTacToeState, pending: JsonObject? = null): MatchSnapshot {
		val outcome = TicTacToeRules.outcome(state)
		return MatchSnapshot(
			gameId = TicTacToeRules.id,
			mode = MatchMode.COMPUTER,
			revision = 1L,
			status = if (outcome == null) MatchStatus.ACTIVE else MatchStatus.FINISHED,
			mySeat = 0,
			players = listOf(MatchPlayer("Alex", MatchPlayer.KIND_MINECRAFT, true), MatchPlayer("Computer", MatchPlayer.KIND_COMPUTER, true)),
			view = TicTacToeRules.view(state, 0),
			actors = TicTacToeRules.actors(state),
			canAct = false,
			pendingAction = pending,
			result = outcome?.let { MatchResult(it.winnerSeat, it.draw, it.reason, it.highlight) },
			turnDeadlineMillis = null,
			lastAction = null,
			lastActionSeat = null,
			round = 1,
			rematchVotes = emptyList(),
			difficulty = null,
			opponentLeft = false,
		)
	}

	@Test
	fun `marks follow the starting seat`() {
		val state = TicTacToeState(listOf(1, 0, -1, -1, -1, -1, -1, -1, -1), turn = 1, startingSeat = 1)
		val view = TicTacToeView.parse(snapshot(state, pending = jsonObjectOf("cell" to 4)))
		assertContentEquals(arrayOf("O", "X"), view.marks)
		assertContentEquals(intArrayOf(1, 0, -1, -1, -1, -1, -1, -1, -1), view.board)
		assertEquals(4, view.pendingCell)
		assertNull(view.winning)
	}

	@Test
	fun `a won game exposes the winning line and winner`() {
		val state = TicTacToeState(listOf(0, 0, 0, 1, 1, -1, -1, -1, -1), turn = 1, startingSeat = 0)
		val view = TicTacToeView.parse(snapshot(state))
		assertContentEquals(intArrayOf(0, 1, 2), view.winning)
		assertEquals(0, view.winnerSeat)
	}

	@Test
	fun `views are parsed once per snapshot`() {
		val current = snapshot(TicTacToeRules.initialState(JsonObject(), 0, Random(1)))
		assertSame(TicTacToeView.of(current), TicTacToeView.of(current))
	}
}
