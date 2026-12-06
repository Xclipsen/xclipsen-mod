package de.xclipsen.ircbridge.minigame.client

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class OnlineMatchTest {
	private class Call(val kind: String, val matchId: String, val requestId: String?, val expectedRevision: Long?, val action: JsonObject?, val callback: (CallResult<MatchData>) -> Unit)

	private class FakeTransport : OnlineMatch.Transport {
		val calls = mutableListOf<Call>()
		val closes = mutableListOf<String>()

		override fun sendAction(matchId: String, requestId: String, expectedRevision: Long, action: JsonObject, callback: (CallResult<MatchData>) -> Unit) {
			calls += Call("action", matchId, requestId, expectedRevision, action, callback)
		}

		override fun resign(matchId: String, callback: (CallResult<MatchData>) -> Unit) {
			calls += Call("resign", matchId, null, null, null, callback)
		}

		override fun rematch(matchId: String, callback: (CallResult<MatchData>) -> Unit) {
			calls += Call("rematch", matchId, null, null, null, callback)
		}

		override fun close(matchId: String, callback: (CallResult<Unit>) -> Unit) {
			closes += matchId
		}
	}

	private class Recorder : OnlineMatch.Listener {
		val snapshots = mutableListOf<MatchSnapshot>()
		var closed = 0

		override fun onChanged(match: OnlineMatch, previous: MatchSnapshot, current: MatchSnapshot) {
			snapshots += current
		}

		override fun onClosed(match: OnlineMatch) {
			closed++
		}
	}

	private val transport = FakeTransport()
	private val recorder = Recorder()
	private val clock = ServerClock { 0L }
	private var requestCounter = 0

	private fun newMatch(initial: MatchData = data()) =
		OnlineMatch(initial, transport, clock, recorder, now = { 1_000L }, newRequestId = { "request${++requestCounter}" })

	private fun data(
		matchId: String = MATCH_A,
		revision: Long = 1L,
		status: MatchStatus = MatchStatus.ACTIVE,
		actors: List<Int> = listOf(0),
		board: List<Int> = List(9) { -1 },
		lastAction: LastAction? = null,
		result: MatchResult? = null,
		rematchVotes: List<Int> = emptyList(),
		closedSeats: List<Int> = emptyList(),
		round: Int = 1,
		players: List<MatchSeat> = listOf(MatchSeat("id-steve", "Steve", "minecraft", true), MatchSeat("id-alex", "Alex", "minecraft", true)),
	) = MatchData(
		matchId = matchId,
		gameId = "tictactoe",
		revision = revision,
		status = status,
		round = round,
		options = JsonObject(),
		yourSeat = 0,
		players = players,
		actors = if (status == MatchStatus.ACTIVE) actors else emptyList(),
		turnDeadline = 61_000L,
		serverTime = 1_000L,
		state = JsonParser.parseString("""{"board":${board.joinToString(",", "[", "]")}}""").asJsonObject,
		result = result,
		rematchVotes = rematchVotes,
		lastAction = lastAction,
		closedSeats = closedSeats,
	)

	private fun cell(index: Int) = JsonObject().apply { addProperty("cell", index) }

	@Test
	fun submitIsOptimisticUntilTheServerConfirms() {
		val match = newMatch()
		assertTrue(match.snapshot.canAct)
		match.submit(cell(4))
		val pending = match.snapshot
		assertFalse(pending.canAct, "no second action while one is pending")
		assertEquals(4, pending.pendingAction?.get("cell")?.asInt)
		assertTrue(match.hasPendingAction)

		val call = transport.calls.single()
		assertEquals(MATCH_A, call.matchId)
		assertEquals("request1", call.requestId)
		assertEquals(1L, call.expectedRevision)

		match.submit(cell(5))
		assertEquals(1, transport.calls.size)
		assertNotNull(match.snapshot.notice)

		call.callback(CallResult.Success(data(revision = 2L, actors = listOf(1), board = board(4 to 0), lastAction = LastAction(0, cell(4), "request1"))))
		val confirmed = match.snapshot
		assertNull(confirmed.pendingAction)
		assertFalse(confirmed.canAct)
		assertEquals(2L, confirmed.revision)
		assertEquals(0, confirmed.lastActionSeat)
		assertNull(confirmed.notice)
	}

	@Test
	fun rejectionRollsBackAndShowsTheReason() {
		val match = newMatch()
		match.submit(cell(4))
		val body = JsonParser.parseString(
			"""{"code":"revision_mismatch","error":"The match changed in the meantime.","match":${matchJson(revision = 3)}}""",
		).asJsonObject
		transport.calls.single().callback(CallResult.Failure("The match changed in the meantime.", "revision_mismatch", 409, body, retryable = false))
		val rolledBack = match.snapshot
		assertNull(rolledBack.pendingAction)
		assertEquals("The match changed in the meantime.", rolledBack.notice?.message)
		assertEquals(3L, rolledBack.revision, "the match from the error body is applied")
		assertTrue(rolledBack.canAct)

		// The action.rejected event for the same request arrives afterwards and changes nothing.
		match.rejectAction("request1", "Other text", null)
		assertEquals("The match changed in the meantime.", match.snapshot.notice?.message)
	}

	@Test
	fun rejectedEventRollsBackAPendingAction() {
		val match = newMatch()
		match.submit(cell(4))
		match.rejectAction("request1", "That move is not allowed.", data(revision = 1L))
		assertNull(match.snapshot.pendingAction)
		assertEquals("That move is not allowed.", match.snapshot.notice?.message)
		// A late success of the rejected request is still applied as authoritative data, but no longer pending.
		transport.calls.single().callback(CallResult.Success(data(revision = 1L)))
		assertNull(match.snapshot.pendingAction)
	}

	@Test
	fun retryableFailuresResendTheSameRequestIdUpToThreeTimes() {
		val match = newMatch()
		match.submit(cell(4))
		repeat(2) { attempt ->
			transport.calls.last().callback(CallResult.Failure("Timed out", retryable = true))
			assertEquals(attempt + 2, transport.calls.size)
			assertEquals("request1", transport.calls.last().requestId)
			assertEquals(1L, transport.calls.last().expectedRevision)
			assertNotNull(match.snapshot.pendingAction)
		}
		transport.calls.last().callback(CallResult.Failure("Timed out", retryable = true))
		assertEquals(3, transport.calls.size)
		assertNull(match.snapshot.pendingAction)
		assertEquals("Timed out", match.snapshot.notice?.message)
	}

	@Test
	fun eventsConfirmThePendingActionBeforeTheResponse() {
		val match = newMatch()
		match.submit(cell(4))
		assertTrue(match.accept(data(revision = 2L, actors = listOf(1), lastAction = LastAction(0, cell(4), "request1"))))
		assertNull(match.snapshot.pendingAction)
		transport.calls.single().callback(CallResult.Success(data(revision = 2L, actors = listOf(1))))
		assertEquals(2L, match.snapshot.revision)
	}

	@Test
	fun opponentMoveInASimultaneousPhaseKeepsThePendingAction() {
		val match = newMatch(data(actors = listOf(0, 1)))
		match.submit(cell(4))
		// The opponent acted first; this seat may still act, so the own action is still in flight.
		match.accept(data(revision = 2L, actors = listOf(0), lastAction = LastAction(1, cell(0), null)))
		assertNotNull(match.snapshot.pendingAction)
		// Once the turn moved on without this seat among the actors, the action was applied.
		match.accept(data(revision = 3L, actors = listOf(1)))
		assertNull(match.snapshot.pendingAction)
	}

	@Test
	fun olderRevisionsAndOtherMatchesAreIgnored() {
		val match = newMatch(data(revision = 5L))
		assertFalse(match.accept(data(revision = 4L)))
		assertFalse(match.accept(data(matchId = MATCH_B, revision = 9L)))
		assertEquals(5L, match.snapshot.revision)
		assertTrue(match.accept(data(revision = 5L)))
	}

	@Test
	fun deadlinesAreConvertedToTheLocalClock() {
		val clock = ServerClock { 0L }
		clock.recordExchange(serverTime = 11_000L, sentAtMillis = 1_000L, receivedAtMillis = 1_000L) // server 10 s ahead
		val match = OnlineMatch(data(), transport, clock, recorder)
		assertEquals(51_000L, match.snapshot.turnDeadlineMillis)
		match.presenceChanged(seat = 1, online = false, reconnectDeadlineServer = 55_000L)
		assertEquals(45_000L, match.snapshot.reconnectDeadlineMillis)
		assertFalse(assertNotNull(match.snapshot.opponent).online)
		match.presenceChanged(seat = 1, online = true, reconnectDeadlineServer = null)
		assertNull(match.snapshot.reconnectDeadlineMillis)
		assertTrue(assertNotNull(match.snapshot.opponent).online)
	}

	@Test
	fun theTurnLengthIsOnlyReportedWhileTheMatchRuns() {
		val match = newMatch(data().copy(turnMs = 45_000L))
		assertEquals(45_000L, match.snapshot.turnDurationMillis)
		match.accept(data(revision = 2L, status = MatchStatus.FINISHED, result = MatchResult(0, false, MatchResult.REASON_WIN)).copy(turnMs = null))
		assertNull(match.snapshot.turnDurationMillis)
	}

	@Test
	fun aMatchCancelledWithoutAViewKeepsTheLastBoard() {
		val match = newMatch(data(board = board(4 to 0)))
		val cancelled = data(revision = 2L, status = MatchStatus.CANCELLED, result = MatchResult(null, false, "error")).copy(state = JsonObject())
		assertTrue(match.accept(cancelled))
		assertEquals(MatchStatus.CANCELLED, match.snapshot.status)
		assertEquals(0, match.snapshot.view.getAsJsonArray("board")[4].asInt)
	}

	@Test
	fun rematchVoteThenNextRoundKeepsTheHandle() {
		val finished = data(revision = 7L, status = MatchStatus.FINISHED, result = MatchResult(0, false, MatchResult.REASON_WIN))
		val match = newMatch(finished)
		assertEquals(SeatOutcome.WON, match.snapshot.myOutcome)
		match.rematch()
		val vote = transport.calls.single()
		assertEquals("rematch", vote.kind)
		vote.callback(CallResult.Success(data(revision = 8L, status = MatchStatus.FINISHED, result = finished.result, rematchVotes = listOf(0))))
		assertTrue(match.snapshot.rematchRequestedByMe)
		match.rematch()
		assertEquals(1, transport.calls.size, "a second vote is not sent")

		assertTrue(match.startNextRound(MATCH_A, data(matchId = MATCH_B, round = 2, actors = listOf(1))))
		val next = match.snapshot
		assertEquals(MATCH_B, next.matchId)
		assertEquals(2, next.round)
		assertEquals(MatchStatus.ACTIVE, next.status)
		assertFalse(match.startNextRound(MATCH_A, data(matchId = MATCH_B)), "the same rematch is applied only once")
	}

	@Test
	fun secondRematchVoteAnswersWithTheNewMatch() {
		val match = newMatch(data(revision = 7L, status = MatchStatus.FINISHED, result = MatchResult(null, true, MatchResult.REASON_DRAW), rematchVotes = listOf(1)))
		assertTrue(match.snapshot.rematchRequestedByOpponent)
		match.rematch()
		transport.calls.single().callback(CallResult.Success(data(matchId = MATCH_B, round = 2)))
		assertEquals(MATCH_B, match.snapshot.matchId)
		assertTrue(match.snapshot.canAct)
	}

	@Test
	fun doubleClickedRematchSendsOneVoteAndNoStaleNotice() {
		val match = newMatch(data(revision = 7L, status = MatchStatus.FINISHED, result = MatchResult(null, true, MatchResult.REASON_DRAW), rematchVotes = listOf(1)))
		match.rematch()
		match.rematch()
		assertEquals(1, transport.calls.size, "the second click waits for the first vote")
		val vote = transport.calls.single()
		vote.callback(CallResult.Success(data(matchId = MATCH_B, round = 2)))
		assertEquals(MATCH_B, match.snapshot.matchId)
		// A stray answer for the old match (e.g. a duplicate request) arrives after the new round started.
		vote.callback(CallResult.Failure("A rematch is no longer possible.", code = "rematch_unavailable", status = 409))
		assertEquals(MATCH_B, match.snapshot.matchId)
		assertNull(match.snapshot.notice, "a failure about the old match must not show on the new round")
	}

	@Test
	fun failedRematchVoteCanBeRetried() {
		val match = newMatch(data(revision = 7L, status = MatchStatus.FINISHED, result = MatchResult(0, false, MatchResult.REASON_WIN)))
		match.rematch()
		transport.calls.single().callback(CallResult.Failure("The minigame server is not reachable.", retryable = true))
		assertNotNull(match.snapshot.notice, "a failure for the current match is shown")
		match.rematch()
		assertEquals(2, transport.calls.size, "the vote can be sent again once the first one failed")
	}

	@Test
	fun resignReportsTheBackendResult() {
		val match = newMatch()
		val results = mutableListOf<CallResult<Unit>>()
		match.resign { results += it }
		assertTrue(results.isEmpty(), "nothing is reported before the backend answered")
		val call = transport.calls.single()
		assertEquals("resign", call.kind)
		call.callback(CallResult.Failure("Too many requests.", code = "rate_limited", status = 429))
		assertEquals(listOf<CallResult<Unit>>(CallResult.Failure("Too many requests.", code = "rate_limited", status = 429)), results)
		assertEquals(MatchStatus.ACTIVE, match.snapshot.status)

		match.resign { results += it }
		transport.calls.last().callback(CallResult.Success(data(revision = 2L, status = MatchStatus.FINISHED, result = MatchResult(1, false, MatchResult.REASON_RESIGN))))
		assertEquals(CallResult.Success(Unit), results.last())
		assertEquals(SeatOutcome.LOST, match.snapshot.myOutcome)

		match.resign { results += it }
		assertTrue(results.last() is CallResult.Failure, "a finished match cannot be resigned")
		assertEquals(2, transport.calls.size)
	}

	@Test
	fun noRematchOnceTheOpponentLeft() {
		val match = newMatch(data(status = MatchStatus.FINISHED, result = MatchResult(1, false, MatchResult.REASON_RESIGN)))
		match.closedBy(1)
		assertTrue(match.snapshot.opponentLeft)
		match.rematch()
		assertTrue(transport.calls.isEmpty())
		assertNotNull(match.snapshot.notice)

		val fromSnapshot = newMatch(data(status = MatchStatus.FINISHED, result = MatchResult(1, false, MatchResult.REASON_RESIGN)))
		fromSnapshot.accept(data(revision = 2L, status = MatchStatus.FINISHED, result = MatchResult(1, false, MatchResult.REASON_RESIGN), closedSeats = listOf(1)))
		assertTrue(fromSnapshot.snapshot.opponentLeft)
	}

	@Test
	fun expiredMatchEndsTheRematchWithoutBlamingTheOpponent() {
		// The backend's 10-min retention sends match.closed {seat: other seat, reason: "expired"}.
		val match = newMatch(data(revision = 7L, status = MatchStatus.FINISHED, result = MatchResult(0, false, MatchResult.REASON_WIN), rematchVotes = listOf(0)))
		match.closedBy(1, expired = true)
		assertTrue(match.snapshot.rematchExpired)
		assertTrue(match.snapshot.opponentLeft, "a rematch is no longer possible")
		match.rematch()
		assertTrue(transport.calls.isEmpty())
		assertEquals("This match expired, so a rematch is not possible.", match.snapshot.notice?.message)

		// A missed expiry notice: the vote answers 404, after which the button is unavailable too.
		val missed = newMatch(data(revision = 7L, status = MatchStatus.FINISHED, result = MatchResult(0, false, MatchResult.REASON_WIN)))
		missed.rematch()
		transport.calls.single().callback(CallResult.Failure("Match not found.", code = "match_not_found", status = 404))
		assertTrue(missed.snapshot.rematchExpired)
		assertNotNull(missed.snapshot.notice)

		assertTrue(missed.startNextRound(MATCH_A, data(matchId = MATCH_B, round = 2)))
		assertFalse(missed.snapshot.rematchExpired, "a new round starts fresh")
	}

	@Test
	fun closeLeavesTheMatchOnTheBackendOnce() {
		val match = newMatch()
		match.close()
		match.close()
		assertEquals(listOf(MATCH_A), transport.closes)
		assertEquals(1, recorder.closed)
		match.submit(cell(0))
		assertTrue(transport.calls.isEmpty())
	}

	@Test
	fun markCancelledEndsAnActiveMatchLocally() {
		val match = newMatch()
		match.submit(cell(4))
		match.markCancelled("The match is no longer available on the server.")
		assertEquals(MatchStatus.CANCELLED, match.snapshot.status)
		assertNull(match.snapshot.pendingAction)
		assertFalse(match.snapshot.canAct)
		match.close()
		assertTrue(transport.closes.isEmpty(), "a cancelled match needs no close request")
		assertNull(match.snapshot.result, "a local cancel has no result, so the controller does not report it twice")
	}

	@Test
	fun aRoundTheBackendCancelledCanBeClosedFromTheChangeCallback() {
		// The controller drops a rematch round the player had left (backend reason `left`) right in onChanged.
		var cancelledWith: MatchResult? = null
		val listener = object : OnlineMatch.Listener {
			override fun onChanged(match: OnlineMatch, previous: MatchSnapshot, current: MatchSnapshot) {
				if (previous.status == MatchStatus.ACTIVE && current.status == MatchStatus.CANCELLED) {
					cancelledWith = current.result
					match.close()
				}
			}
		}
		val match = OnlineMatch(data(round = 2), transport, clock, listener, now = { 1_000L })
		val left = MatchResult(null, false, "left")
		assertTrue(match.accept(data(revision = 2L, status = MatchStatus.CANCELLED, result = left, round = 2)))
		assertEquals(left, cancelledWith, "a backend cancellation carries its result")
		assertTrue(match.closed)
		assertTrue(transport.closes.isEmpty(), "the backend already closed the seat; closing sends nothing")
		assertFalse(match.accept(data(revision = 3L, status = MatchStatus.CANCELLED, result = left, round = 2)), "late updates are ignored")
	}

	@Test
	fun submitRejectsOversizedActionsLocally() {
		val match = newMatch()
		match.submit(JsonObject().apply { addProperty("text", "x".repeat(5_000)) })
		assertTrue(transport.calls.isEmpty())
		assertNotNull(match.snapshot.notice)
	}

	private fun board(vararg marks: Pair<Int, Int>): List<Int> = MutableList(9) { -1 }.also { board -> marks.forEach { (cell, seat) -> board[cell] = seat } }

	private fun matchJson(revision: Int) =
		"""{"matchId":"$MATCH_A","gameId":"tictactoe","revision":$revision,"status":"ACTIVE","round":1,"options":{},"yourSeat":0,
		   "players":[{"id":"id-steve","name":"Steve","kind":"minecraft","online":true},{"id":"id-alex","name":"Alex","kind":"minecraft","online":true}],
		   "actors":[0],"turnDeadline":61000,"serverTime":1000,"state":{"board":[1,-1,-1,-1,-1,-1,-1,-1,-1]},"result":null,
		   "rematchVotes":[],"closedSeats":[],"lastAction":{"seat":1,"action":{"cell":0},"requestId":null}}"""

	private companion object {
		const val MATCH_A = "aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa"
		const val MATCH_B = "bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbbbb"
	}
}
