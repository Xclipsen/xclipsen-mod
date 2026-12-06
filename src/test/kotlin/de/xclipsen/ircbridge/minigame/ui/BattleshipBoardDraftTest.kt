package de.xclipsen.ircbridge.minigame.ui

import com.google.gson.JsonObject
import com.mojang.blaze3d.platform.InputConstants
import de.xclipsen.ircbridge.minigame.client.BoardView
import de.xclipsen.ircbridge.minigame.client.MatchHandle
import de.xclipsen.ircbridge.minigame.client.MatchMode
import de.xclipsen.ircbridge.minigame.client.MatchPlayer
import de.xclipsen.ircbridge.minigame.client.MatchSnapshot
import de.xclipsen.ircbridge.minigame.client.MatchStatus
import de.xclipsen.ircbridge.minigame.games.battleship.BattleshipGame
import de.xclipsen.ircbridge.minigame.games.battleship.logic.BattleshipRules
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertNotNull
import kotlin.test.assertNotSame
import kotlin.test.assertNull

/**
 * Fleet placement during setup must survive reopening the match screen. Every new match screen takes its board from
 * [MatchBoards] for its match handle, lays it out and syncs the current snapshot as its first one (`previous == null`);
 * [openScreen] repeats exactly that, so these tests fail when the screen gets a fresh board per opening (the fleet
 * would be gone) or when a board forgets its fleet on that first sync. A new round still starts with an empty editor.
 */
class BattleshipBoardDraftTest {
	private class FakeHandle(override var snapshot: MatchSnapshot) : MatchHandle {
		override fun submit(action: JsonObject) = Unit

		override fun resign() = Unit

		override fun rematch() = Unit

		override fun close() = Unit
	}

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

	/** What a new match screen does with its board in its field initialiser and `init()`. */
	private fun openScreen(handle: MatchHandle, width: Int = 400, height: Int = 260): BoardView =
		MatchBoards.boardFor(handle, BattleshipGame).also { board ->
			board.layout(0, 0, width, height)
			board.onSnapshotChanged(null, handle.snapshot)
		}

	/** Places a random fleet (X) on the board of a freshly opened screen. */
	private fun placeFleet(handle: MatchHandle) {
		assertNull(openScreen(handle).keyPressed(InputConstants.KEY_X, handle.snapshot))
	}

	@Test
	fun `a fleet placed during setup survives reopening the match screen`() {
		val handle = FakeHandle(setup(round = 1))
		placeFleet(handle)
		// Back from the hub, in a window of another size.
		val reopened = openScreen(handle, width = 320, height = 200)
		assertNotNull(reopened.keyPressed(InputConstants.KEY_RETURN, handle.snapshot), "Enter confirms the complete fleet placed before")
	}

	@Test
	fun `every match keeps its own board`() {
		val placed = FakeHandle(setup(round = 1))
		val other = FakeHandle(setup(round = 1))
		placeFleet(placed)
		val otherBoard = openScreen(other)
		assertNotSame(openScreen(placed), otherBoard)
		assertNull(otherBoard.keyPressed(InputConstants.KEY_RETURN, other.snapshot), "another match has no fleet to confirm")
	}

	@Test
	fun `a new round starts with an empty fleet`() {
		val handle = FakeHandle(setup(round = 1))
		placeFleet(handle)
		handle.snapshot = setup(round = 2)
		val reopened = openScreen(handle)
		assertNull(reopened.keyPressed(InputConstants.KEY_RETURN, handle.snapshot), "nothing to confirm: the old fleet was cleared")
	}
}
