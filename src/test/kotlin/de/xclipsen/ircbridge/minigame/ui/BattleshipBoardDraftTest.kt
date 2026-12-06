package de.xclipsen.ircbridge.minigame.ui

import com.google.gson.JsonObject
import com.mojang.blaze3d.platform.InputConstants
import de.xclipsen.ircbridge.minigame.client.MatchMode
import de.xclipsen.ircbridge.minigame.client.MatchPlayer
import de.xclipsen.ircbridge.minigame.client.MatchSnapshot
import de.xclipsen.ircbridge.minigame.client.MatchStatus
import de.xclipsen.ircbridge.minigame.games.battleship.logic.BattleshipRules
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import de.xclipsen.ircbridge.minigame.games.battleship.BattleshipBoard as BattleshipBoardView

/**
 * The match screen keeps one board per match, so a fleet placed during setup survives reopening the screen (each
 * new screen starts with a fresh sync, `previous == null`), while a new round still starts with an empty editor.
 */
class BattleshipBoardDraftTest {
	private fun setup(round: Int): MatchSnapshot {
		val state = BattleshipRules.initialState(JsonObject(), 0, Random(7))
		return MatchSnapshot(
			gameId = BattleshipRules.id,
			mode = MatchMode.COMPUTER,
			revision = 1L,
			status = MatchStatus.ACTIVE,
			mySeat = 0,
			players = listOf(MatchPlayer("Alex", MatchPlayer.KIND_MINECRAFT, true), MatchPlayer("Computer", MatchPlayer.KIND_COMPUTER, true)),
			view = BattleshipRules.view(state, 0),
			actors = BattleshipRules.actors(state),
			canAct = 0 in BattleshipRules.actors(state),
			pendingAction = null,
			result = null,
			turnDeadlineMillis = null,
			lastAction = null,
			lastActionSeat = null,
			round = round,
			rematchVotes = emptyList(),
			difficulty = null,
			opponentLeft = false,
		)
	}

	/** Places a random fleet (X) on a board that has seen [first], then lets it see [reopened] as a new screen would. */
	private fun placeThenReopen(first: MatchSnapshot, reopened: MatchSnapshot): BattleshipBoardView {
		val board = BattleshipBoardView().also { it.layout(0, 0, 400, 260) }
		board.onSnapshotChanged(null, first)
		assertNull(board.keyPressed(InputConstants.KEY_X, first))
		board.onSnapshotChanged(null, reopened)
		return board
	}

	@Test
	fun `a fleet placed during setup survives reopening the match screen`() {
		val snapshot = setup(round = 1)
		val board = placeThenReopen(snapshot, snapshot)
		assertNotNull(board.keyPressed(InputConstants.KEY_RETURN, snapshot), "Enter confirms the complete fleet placed before")
	}

	@Test
	fun `a new round starts with an empty fleet`() {
		val next = setup(round = 2)
		val board = placeThenReopen(setup(round = 1), next)
		assertNull(board.keyPressed(InputConstants.KEY_RETURN, next), "nothing to confirm: the old fleet was cleared")
	}
}
