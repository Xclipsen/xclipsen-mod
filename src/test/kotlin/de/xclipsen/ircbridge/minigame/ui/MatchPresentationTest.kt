package de.xclipsen.ircbridge.minigame.ui

import com.google.gson.JsonObject
import de.xclipsen.ircbridge.minigame.client.MatchMode
import de.xclipsen.ircbridge.minigame.client.MatchPlayer
import de.xclipsen.ircbridge.minigame.client.MatchResult
import de.xclipsen.ircbridge.minigame.client.MatchSnapshot
import de.xclipsen.ircbridge.minigame.client.MatchStatus
import de.xclipsen.ircbridge.minigame.client.MinigameSounds.Cue
import de.xclipsen.ircbridge.minigame.core.Difficulty
import de.xclipsen.ircbridge.minigame.core.jsonObjectOf
import de.xclipsen.ircbridge.minigame.ui.MatchPresentation.RematchState
import de.xclipsen.ircbridge.minigame.ui.MatchPresentation.Tone
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class MatchPresentationTest {
	private fun snapshot(
		mode: MatchMode = MatchMode.ONLINE,
		status: MatchStatus = MatchStatus.ACTIVE,
		actors: List<Int> = listOf(0),
		revision: Long = 1L,
		result: MatchResult? = null,
		pendingAction: JsonObject? = null,
		lastActionSeat: Int? = null,
		rematchVotes: List<Int> = emptyList(),
		opponentOnline: Boolean = true,
		round: Int = 1,
		deadline: Long? = null,
		reconnectDeadline: Long? = null,
	) = MatchSnapshot(
		gameId = "tictactoe",
		mode = mode,
		revision = revision,
		status = status,
		mySeat = 0,
		players = listOf(MatchPlayer("Alex", MatchPlayer.KIND_MINECRAFT, true), MatchPlayer("Steve", MatchPlayer.KIND_WEB, opponentOnline)),
		view = JsonObject(),
		actors = actors,
		canAct = status == MatchStatus.ACTIVE && 0 in actors && pendingAction == null,
		pendingAction = pendingAction,
		result = result,
		turnDeadlineMillis = deadline,
		lastAction = lastActionSeat?.let { jsonObjectOf("cell" to 4) },
		lastActionSeat = lastActionSeat,
		round = round,
		rematchVotes = rematchVotes,
		difficulty = if (mode == MatchMode.COMPUTER) Difficulty.HARD else null,
		opponentLeft = false,
		reconnectDeadlineMillis = reconnectDeadline,
	)

	@Test
	fun `status describes whose turn it is`() {
		assertEquals("Your turn · press 1-9", MatchPresentation.status(snapshot(), "press 1-9").text)
		assertEquals(Tone.WAITING, MatchPresentation.status(snapshot(actors = listOf(1)), null).tone)
		assertEquals("Waiting for Steve…", MatchPresentation.status(snapshot(actors = listOf(1)), null).text)
		assertEquals("Sending your move…", MatchPresentation.status(snapshot(pendingAction = JsonObject()), null).text)
	}

	@Test
	fun `results name the reason from the local player's view`() {
		val won = snapshot(status = MatchStatus.FINISHED, actors = emptyList(), result = MatchResult(0, false, MatchResult.REASON_RESIGN))
		assertEquals(MatchPresentation.Line("You won! · Steve resigned", Tone.SUCCESS), MatchPresentation.result(won))
		val lost = snapshot(status = MatchStatus.FINISHED, actors = emptyList(), result = MatchResult(1, false, MatchResult.REASON_TIMEOUT))
		assertEquals("You lost · Your time ran out", MatchPresentation.result(lost).text)
		val draw = snapshot(status = MatchStatus.FINISHED, actors = emptyList(), result = MatchResult(null, true, MatchResult.REASON_DRAW))
		assertEquals("Draw", MatchPresentation.result(draw).text)
	}

	@Test
	fun `rematch state follows the votes`() {
		val finished = MatchResult(0, false, MatchResult.REASON_WIN)
		assertEquals(RematchState.UNAVAILABLE, MatchPresentation.rematchState(snapshot()))
		assertEquals(RematchState.PLAY_AGAIN, MatchPresentation.rematchState(snapshot(mode = MatchMode.COMPUTER, status = MatchStatus.FINISHED, result = finished)))
		assertEquals(RematchState.REQUEST, MatchPresentation.rematchState(snapshot(status = MatchStatus.FINISHED, result = finished)))
		assertEquals(RematchState.WAITING, MatchPresentation.rematchState(snapshot(status = MatchStatus.FINISHED, result = finished, rematchVotes = listOf(0))))
		assertEquals(RematchState.ACCEPT, MatchPresentation.rematchState(snapshot(status = MatchStatus.FINISHED, result = finished, rematchVotes = listOf(1))))
	}

	@Test
	fun `subtitle summary and opponent note`() {
		assertEquals("vs Steve (web) · Game 2", MatchPresentation.subtitle(snapshot(round = 2)))
		assertEquals("Tic-Tac-Toe vs Steve — your turn 0:42", MatchPresentation.summary("Tic-Tac-Toe", snapshot(deadline = 42_000L), 0L))
		assertEquals("Steve is offline · forfeits in 1:05", MatchPresentation.opponentNote(snapshot(opponentOnline = false, reconnectDeadline = 65_000L), 0L))
		assertNull(MatchPresentation.opponentNote(snapshot(mode = MatchMode.COMPUTER), 0L))
	}

	@Test
	fun `clock rounds up and never goes negative`() {
		assertEquals("1:05", MatchPresentation.clock(64_001L))
		assertEquals("0:00", MatchPresentation.clock(-5_000L))
	}

	@Test
	fun `cues sound once per move`() {
		val waiting = snapshot(actors = listOf(1), revision = 3L)
		val myTurnAgain = snapshot(actors = listOf(0), revision = 4L, lastActionSeat = 1)
		assertEquals(Cue.TURN, MatchPresentation.cueFor(waiting, myTurnAgain))
		val computerMoved = snapshot(mode = MatchMode.COMPUTER, actors = listOf(0), revision = 4L, lastActionSeat = 1)
		assertEquals(Cue.PLACE, MatchPresentation.cueFor(snapshot(mode = MatchMode.COMPUTER, actors = listOf(1), revision = 3L), computerMoved))
		val sending = snapshot(revision = 3L, pendingAction = JsonObject())
		assertEquals(Cue.PLACE, MatchPresentation.cueFor(snapshot(revision = 3L), sending))
		assertNull(MatchPresentation.cueFor(sending, snapshot(actors = listOf(1), revision = 4L, lastActionSeat = 0)), "own move already sounded")
		val won = snapshot(status = MatchStatus.FINISHED, actors = emptyList(), revision = 4L, result = MatchResult(0, false, MatchResult.REASON_WIN))
		assertEquals(Cue.WIN, MatchPresentation.cueFor(waiting, won))
		assertNull(MatchPresentation.cueFor(waiting, snapshot(round = 2)), "a new round is silent")
	}
}
