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
import de.xclipsen.ircbridge.minigame.ui.MatchPresentation.ResignPress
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
	fun `an unrated online result says so in a muted note`() {
		val unrated = MatchResult(0, false, MatchResult.REASON_RESIGN, rated = false)
		val finished = snapshot(status = MatchStatus.FINISHED, actors = emptyList(), result = unrated)
		assertEquals(MatchPresentation.Line("You won! · Steve resigned", Tone.SUCCESS, "Unrated"), MatchPresentation.status(finished, null))
		assertEquals("Unrated", MatchPresentation.ratingNote(finished))
		assertEquals("Tic-Tac-Toe vs Steve — You won! · Steve resigned", MatchPresentation.summary("Tic-Tac-Toe", finished, 0L), "the one-line summary stays short")

		val rated = finished.copy(result = MatchResult(0, false, MatchResult.REASON_WIN))
		assertNull(MatchPresentation.status(rated, null).note, "rated matches need no note")
		assertNull(MatchPresentation.ratingNote(finished.copy(mode = MatchMode.COMPUTER, difficulty = Difficulty.HARD)), "games against the computer are never rated")
		val cancelled = snapshot(status = MatchStatus.CANCELLED, actors = emptyList(), result = MatchResult(null, false, MatchResult.REASON_DISCONNECT, rated = false))
		assertNull(MatchPresentation.ratingNote(cancelled), "a cancelled match never counts anyway")
	}

	@Test
	fun `a match the backend cancelled names the reason`() {
		fun cancelled(reason: String, opponentLeft: Boolean = false) =
			snapshot(status = MatchStatus.CANCELLED, actors = emptyList(), result = MatchResult(null, false, reason, rated = false)).copy(opponentLeft = opponentLeft)
		// The remaining seat of a rematch round the opponent left just as it started (match.ended, then match.closed).
		assertEquals(MatchPresentation.Line("Match cancelled", Tone.NEUTRAL, "Steve left"), MatchPresentation.status(cancelled(MatchResult.REASON_LEFT, opponentLeft = true), null))
		assertNull(MatchPresentation.cancelNote(cancelled(MatchResult.REASON_LEFT)), "the leaver knows why")
		assertEquals("Both players were away", MatchPresentation.status(cancelled(MatchResult.REASON_DISCONNECT), null).note)
		assertNull(MatchPresentation.status(cancelled("error"), null).note)
		// A local cancel (the backend lost the match) has no result and shows its own notice.
		assertNull(MatchPresentation.status(snapshot(status = MatchStatus.CANCELLED, actors = emptyList()), null).note)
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
	fun `an expired finished match says so instead of blaming the opponent`() {
		val finished = snapshot(status = MatchStatus.FINISHED, actors = emptyList(), result = MatchResult(0, false, MatchResult.REASON_WIN))
		val left = finished.copy(opponentLeft = true)
		assertEquals("Steve left the match", MatchPresentation.opponentNote(left, 0L))
		val expired = left.copy(rematchExpired = true)
		assertEquals("This match expired", MatchPresentation.opponentNote(expired, 0L))
		assertEquals("The rematch offer expired", MatchPresentation.opponentNote(expired.copy(rematchVotes = listOf(0)), 0L))
		assertEquals(RematchState.UNAVAILABLE, MatchPresentation.rematchState(expired.copy(rematchVotes = listOf(1))))
	}

	@Test
	fun `clock rounds up and never goes negative`() {
		assertEquals("1:05", MatchPresentation.clock(64_001L))
		assertEquals("0:00", MatchPresentation.clock(-5_000L))
	}

	@Test
	fun `the clock bar shows the share of the whole turn`() {
		// A 30 s turn with 5 s left is a sixth full, also for a screen opened just now.
		assertEquals(5f / 30f, MatchPresentation.clockFraction(5_000L, 30_000L))
		assertEquals(1f, MatchPresentation.clockFraction(31_000L, 30_000L), "a deadline beyond the turn length stays full")
		assertEquals(0f, MatchPresentation.clockFraction(-200L, 30_000L), "an expired turn is empty")
		assertEquals(1f, MatchPresentation.clockFraction(10L, 0L), "an unknown length never divides by zero")
	}

	@Test
	fun `resign needs a second deliberate press`() {
		val armed = 1_000_000L
		assertEquals(ResignPress.ARM, MatchPresentation.resignPress(armed, 0L), "the first press arms")
		assertEquals(ResignPress.IGNORE, MatchPresentation.resignPress(armed + 30L, armed), "key repeat or a double-tap")
		assertEquals(ResignPress.IGNORE, MatchPresentation.resignPress(armed + MatchPresentation.RESIGN_MIN_GAP_MILLIS - 1, armed))
		assertEquals(ResignPress.CONFIRM, MatchPresentation.resignPress(armed + MatchPresentation.RESIGN_MIN_GAP_MILLIS, armed))
		assertEquals(ResignPress.CONFIRM, MatchPresentation.resignPress(armed + 2_000L, armed))
		assertEquals(ResignPress.ARM, MatchPresentation.resignPress(armed + MatchPresentation.RESIGN_CONFIRM_MILLIS, armed), "too late arms again")
		assertEquals(ResignPress.ARM, MatchPresentation.resignPress(armed - 5L, armed), "a clock step back never confirms")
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

	@Test
	fun `a hidden opponent action that hands the turn back still cues the turn`() {
		// The backend sends {seat, action: null} for actions that would leak (Battleship shots), which parses to no lastAction.
		val waiting = snapshot(actors = listOf(1), revision = 3L)
		assertEquals(Cue.TURN, MatchPresentation.cueFor(waiting, snapshot(actors = listOf(0), revision = 4L)))
		assertNull(MatchPresentation.cueFor(waiting, snapshot(actors = listOf(1), revision = 4L)), "the opponent keeps the turn (a hit)")
		val simultaneous = snapshot(actors = listOf(0, 1), revision = 3L)
		assertNull(MatchPresentation.cueFor(simultaneous, snapshot(actors = listOf(0), revision = 4L)), "the turn never left this player")
		assertNull(MatchPresentation.cueFor(snapshot(mode = MatchMode.COMPUTER, actors = listOf(1), revision = 3L), snapshot(mode = MatchMode.COMPUTER, revision = 4L)))
	}
}
