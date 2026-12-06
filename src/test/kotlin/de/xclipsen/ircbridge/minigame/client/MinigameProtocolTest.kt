package de.xclipsen.ircbridge.minigame.client

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class MinigameProtocolTest {
	@Test
	fun parsesSessionWithSnapshot() {
		val session = assertNotNull(
			MinigameProtocol.parseSession(
				json(
					"""
					{"sessionToken":"$TOKEN","player":{"id":"$UUID_A","name":"Steve","kind":"minecraft","acceptInvites":true},
					 "cursor":17,
					 "snapshot":{"player":{"id":"$UUID_A","name":"Steve","kind":"minecraft"},"match":${match()},
					   "invites":{"incoming":[${invite("$UUID_C", "PENDING")}],"outgoing":[]},
					   "lobby":${lobby()},"serverTime":1700000000000}}
					""",
				),
			),
		)
		assertEquals(TOKEN, session.token)
		assertEquals("Steve", session.player.name)
		assertEquals("17", session.cursor)
		val snapshot = assertNotNull(session.snapshot)
		assertEquals(UUID_M, snapshot.match?.matchId)
		assertEquals(listOf(UUID_C), snapshot.incoming.map { it.inviteId })
		assertTrue(snapshot.outgoing.isEmpty())
		assertEquals("K7QF2M", snapshot.lobby?.code)
		assertEquals("Alex", snapshot.lobby?.host?.name)
		assertEquals(1_700_000_000_000L, snapshot.serverTime)
		assertFalse(session.toString().contains(TOKEN), "toString must not reveal the session token")
	}

	@Test
	fun rejectsSessionsWithoutValidToken() {
		assertNull(MinigameProtocol.parseSession(json("""{"sessionToken":"short","player":{"id":"$UUID_A","name":"Steve"}}""")))
		assertNull(MinigameProtocol.parseSession(json("""{"sessionToken":"$TOKEN"}""")))
		assertNull(MinigameProtocol.parseSession(null))
	}

	@Test
	fun parsesBackendMatch() {
		val match = assertNotNull(MinigameProtocol.parseMatch(json(match(lastAction = """{"seat":1,"action":{"cell":4},"requestId":"abcdefgh1234"}"""))))
		assertEquals("tictactoe", match.gameId)
		assertEquals(3L, match.revision)
		assertEquals(MatchStatus.ACTIVE, match.status)
		assertEquals(1, match.yourSeat)
		assertEquals(listOf("Alex", "Steve"), match.players.map { it.name })
		assertEquals(listOf(1), match.actors)
		assertEquals(1_700_000_030_000L, match.turnDeadline)
		assertEquals(listOf(0), match.closedSeats)
		assertEquals(4, match.lastAction?.action?.get("cell")?.asInt)
		assertEquals("abcdefgh1234", match.lastAction?.requestId)
	}

	@Test
	fun readsTheTurnLength() {
		val active = assertNotNull(MinigameProtocol.parseMatch(json(match(extra = ""","turnMs":45000"""))))
		assertEquals(45_000L, active.turnMs)
		assertNull(assertNotNull(MinigameProtocol.parseMatch(json(match()))).turnMs, "older backends send no turn length")
	}

	@Test
	fun readsWhetherTheResultWasRated() {
		fun rated(result: String) = assertNotNull(MinigameProtocol.parseMatch(json(match(status = "FINISHED", result = result)))).result?.rated
		assertEquals(false, rated("""{"winnerSeat":0,"draw":false,"reason":"resign","highlight":null,"rated":false}"""))
		assertEquals(true, rated("""{"winnerSeat":0,"draw":false,"reason":"win","highlight":[0,4,8],"rated":true}"""))
		assertEquals(true, rated("""{"winnerSeat":0,"draw":false,"reason":"win","highlight":null}"""), "older backends send no flag; their results counted")
		assertEquals(true, rated("""{"winnerSeat":0,"draw":false,"reason":"win","highlight":null,"rated":"no"}"""), "a malformed flag is ignored")
		val cancelled = assertNotNull(
			MinigameProtocol.parseMatch(json(match(status = "CANCELLED", result = """{"winnerSeat":null,"draw":false,"reason":"disconnect","highlight":null,"rated":false}"""))),
		)
		assertEquals(false, cancelled.result?.rated)
		assertEquals(MatchResult.REASON_DISCONNECT, cancelled.result?.reason)
	}

	@Test
	fun onlyAMatchCancelledByAnEngineFailureMayLackItsView() {
		val cancelled = assertNotNull(
			MinigameProtocol.parseMatch(json(match(status = "CANCELLED", state = "null", result = """{"winnerSeat":null,"draw":false,"reason":"error","highlight":null}"""))),
		)
		assertEquals(0, cancelled.state.size())
		assertEquals("error", cancelled.result?.reason)
		assertNull(MinigameProtocol.parseMatch(json(match(status = "ACTIVE", state = "null"))))
		assertNull(MinigameProtocol.parseMatch(json(match(status = "FINISHED", state = "[]"))))
	}

	@Test
	fun lobbyUpdatesOnlyCloseTheCurrentLobby() {
		val current = assertNotNull(MinigameProtocol.parseLobby(json(lobby())))
		val older = assertNotNull(MinigameProtocol.parseLobby(json(lobby(code = "PQRSTU", status = "CLOSED"))))
		assertEquals(current, Lobby.afterUpdate(current, older), "a new lobby closes the previous one; that update must not clear the new one")
		assertNull(Lobby.afterUpdate(current, assertNotNull(MinigameProtocol.parseLobby(json(lobby(status = "STARTED"))))))
		assertNull(Lobby.afterUpdate(null, older))
	}

	@Test
	fun dropsHiddenLastAction() {
		val match = assertNotNull(MinigameProtocol.parseMatch(json(match(lastAction = """{"seat":0,"action":null,"requestId":null}"""))))
		assertNull(match.lastAction)
	}

	@Test
	fun rejectsMalformedMatches() {
		assertNull(MinigameProtocol.parseMatch(json(match(yourSeat = 2))))
		assertNull(MinigameProtocol.parseMatch(json(match(players = """[{"id":"$UUID_A","name":"Alex","kind":"minecraft","online":true}]"""))))
		assertNull(MinigameProtocol.parseMatch(json(match(matchId = "bad id with spaces"))))
		assertNull(MinigameProtocol.parseMatch(json(match(gameId = "Tic-Tac-Toe"))))
		assertNull(MinigameProtocol.parseMatch(json(match(state = "null"))))
	}

	@Test
	fun replacesOversizedOrNestedOptionsWithEmptyObject() {
		val nested = assertNotNull(MinigameProtocol.parseMatch(json(match(options = """{"size":{"w":7}}"""))))
		assertEquals(0, nested.options.size())
		val big = (1..20).joinToString(",", "{", "}") { "\"k$it\":$it" }
		assertEquals(0, assertNotNull(MinigameProtocol.parseMatch(json(match(options = big)))).options.size())
		val flat = assertNotNull(MinigameProtocol.parseMatch(json(match(options = """{"rows":6,"variant":"classic"}"""))))
		assertEquals(6, flat.options["rows"].asInt)
	}

	@Test
	fun parsesEveryEventType() {
		val batch = assertNotNull(
			MinigameProtocol.parseEvents(
				json(
					"""
					{"cursor":12,"serverTime":1700000000500,"events":[
					 {"id":1,"type":"invite.received","data":{"invite":${invite(UUID_C, "PENDING")}},"at":1},
					 {"id":2,"type":"invite.updated","data":{"invite":${invite(UUID_C, "DENIED")}},"at":2},
					 {"id":3,"type":"match.started","data":{"match":${match()}},"at":3},
					 {"id":4,"type":"match.updated","data":{"match":${match()}},"at":4},
					 {"id":5,"type":"match.ended","data":{"match":${match(status = "FINISHED", result = """{"winnerSeat":0,"draw":false,"reason":"resign","highlight":null}""")}},"at":5},
					 {"id":6,"type":"match.closed","data":{"matchId":"$UUID_M","seat":0},"at":6},
					 {"id":7,"type":"action.rejected","data":{"matchId":"$UUID_M","requestId":"abcdefgh1234","code":"revision_mismatch","error":"Changed.\u0007","match":${match()}},"at":7},
					 {"id":8,"type":"presence.changed","data":{"matchId":"$UUID_M","seat":0,"online":false,"reconnectDeadline":1700000045000},"at":8},
					 {"id":9,"type":"lobby.updated","data":{"lobby":${lobby(status = "STARTED")}},"at":9},
					 {"id":10,"type":"rematch.started","data":{"previousMatchId":"$UUID_M","match":${match(matchId = UUID_N)}},"at":10},
					 {"id":11,"type":"future.thing","data":{},"at":11},
					 {"id":12,"type":"match.updated","data":{"match":{"matchId":"$UUID_M"}},"at":12}
					]}
					""",
				),
			),
		)
		assertEquals("12", batch.cursor)
		assertEquals(1_700_000_000_500L, batch.serverTime)
		assertFalse(batch.resync)
		val events = batch.events.map(MinigameProtocol::parseEvent)
		assertIs<ServerEvent.InviteReceived>(events[0])
		assertEquals(Invite.STATUS_DENIED, assertIs<ServerEvent.InviteUpdated>(events[1]).invite.status)
		assertIs<ServerEvent.MatchStarted>(events[2])
		assertIs<ServerEvent.MatchUpdated>(events[3])
		val ended = assertIs<ServerEvent.MatchEnded>(events[4]).match
		assertEquals(MatchResult.REASON_RESIGN, ended.result?.reason)
		assertEquals(SeatOutcome.LOST, ended.result?.outcomeFor(1))
		assertEquals(ServerEvent.MatchClosed(UUID_M, 0), events[5])
		val rejected = assertIs<ServerEvent.ActionRejected>(events[6])
		assertEquals("Changed.", rejected.error)
		assertEquals("revision_mismatch", rejected.code)
		assertEquals(ServerEvent.PresenceChanged(UUID_M, 0, false, 1_700_000_045_000L), events[7])
		assertFalse(assertIs<ServerEvent.LobbyUpdated>(events[8]).lobby.open)
		assertEquals(UUID_N, assertIs<ServerEvent.RematchStarted>(events[9]).match.matchId)
		assertNull(events[10], "unknown types are ignored")
		assertNull(events[11], "malformed data is ignored")
	}

	@Test
	fun parsesTheExpiryReasonOfMatchClosed() {
		val batch = assertNotNull(
			MinigameProtocol.parseEvents(
				json(
					"""
					{"cursor":2,"events":[
					 {"id":1,"type":"match.closed","data":{"matchId":"$UUID_M","seat":1,"reason":"expired"},"at":1},
					 {"id":2,"type":"match.closed","data":{"matchId":"$UUID_M","seat":1,"reason":"Not A Reason!"},"at":2}
					]}
					""",
				),
			),
		)
		val (expired, junk) = batch.events.map { assertIs<ServerEvent.MatchClosed>(MinigameProtocol.parseEvent(it)) }
		assertTrue(expired.expired)
		assertEquals(1, expired.seat)
		assertNull(junk.reason, "an invalid reason is dropped")
		assertFalse(junk.expired)
	}

	@Test
	fun parsesResyncAndRequiresItsSnapshot() {
		val resync = assertNotNull(
			MinigameProtocol.parseEvents(json("""{"resync":true,"cursor":40,"events":[],"serverTime":5,"snapshot":{"match":null,"invites":{"incoming":[],"outgoing":[]},"lobby":null}}""")),
		)
		assertTrue(resync.resync)
		assertNotNull(resync.snapshot)
		assertNull(MinigameProtocol.parseEvents(json("""{"resync":true,"cursor":40,"events":[]}""")))
		assertNull(MinigameProtocol.parseEvents(json("""{"events":[]}""")), "a batch needs a cursor")
	}

	@Test
	fun parsesStatsAndLeaderboardOfTheBackend() {
		val stats = assertNotNull(
			MinigameProtocol.parseStats(
				json(
					"""{"player":{"id":"$UUID_A","name":"Steve"},"games":{"connectfour":{"wins":3,"losses":1,"draws":0,"rating":1032,"streak":2,"bestStreak":2,"played":4},"BAD ID":{"wins":1}}}""",
				),
			),
		)
		assertEquals("Steve", stats.playerName)
		assertEquals(setOf("connectfour"), stats.games.keys)
		assertEquals(GameStatLine(3, 1, 0, 1032, 2, 2, 4), stats.games["connectfour"])

		val board = assertNotNull(
			MinigameProtocol.parseLeaderboard(
				json("""{"gameId":"connectfour","entries":[{"name":"Steve","rating":1100,"wins":9,"losses":2,"draws":1},{"name":"bad name!","rating":1}]}"""),
			),
		)
		assertEquals(listOf(LeaderboardEntry("Steve", 1100, 9, 2, 1)), board.entries)
	}

	@Test
	fun errorMessagesAreSanitizedWithStatusDefaults() {
		val error = MinigameProtocol.parseError(409, json("""{"code":"target_offline","error":"Alex is\nnot online.\u0000"}"""))
		assertEquals("target_offline", error.code)
		assertEquals("Alex is not online.", error.message)
		assertEquals("Your minigame session expired.", MinigameProtocol.parseError(401, null).message)
		assertNull(MinigameProtocol.parseError(500, json("""{"code":"Bad Code!"}""")).code)
		assertTrue(MinigameProtocol.parseError(503, null).message.contains("503"))
	}

	@Test
	fun sanitizesAndCapsText() {
		assertEquals("a b", MinigameProtocol.sanitizeText("  a \t\u0001 b  "))
		assertEquals("abcd…", MinigameProtocol.sanitizeText("abcdefgh", 5))
		assertEquals("", MinigameProtocol.sanitizeText(null))
	}

	@Test
	fun cursorsAcceptNonNegativeIntegersAndShortStrings() {
		assertEquals("42", MinigameProtocol.cursorOf(JsonParser.parseString("42")))
		assertEquals("42", MinigameProtocol.cursorOf(JsonParser.parseString("42.0")))
		assertEquals("abc-1", MinigameProtocol.cursorOf(JsonParser.parseString("\"abc-1\"")))
		assertNull(MinigameProtocol.cursorOf(JsonParser.parseString("-1")))
		assertNull(MinigameProtocol.cursorOf(JsonParser.parseString("1.5")))
		assertNull(MinigameProtocol.cursorOf(JsonParser.parseString("\"has space\"")))
		assertNull(MinigameProtocol.cursorOf(JsonParser.parseString("{}")))
	}

	@Test
	fun validatesUserInput() {
		assertEquals("K7QF2M", MinigameProtocol.normalizeLobbyCode(" k7qf2m "))
		assertNull(MinigameProtocol.normalizeLobbyCode("K7QF2"))
		assertNull(MinigameProtocol.normalizeLobbyCode("O0I1LQ"), "codes never contain 0, O, 1, I or L")
		assertTrue(MinigameProtocol.isGameId("connectfour"))
		assertFalse(MinigameProtocol.isGameId("Connect4"))
		assertFalse(MinigameProtocol.isIdentifier("a".repeat(129)))
		assertTrue(MinigameProtocol.INVITABLE_NAME.matches("Steve_1"))
		assertFalse(MinigameProtocol.INVITABLE_NAME.matches("Al"))
		val requestId = MinigameProtocol.newRequestId()
		assertTrue(Regex("^[A-Za-z0-9_-]{8,128}$").matches(requestId), "request ids must pass the backend pattern")
	}

	@Test
	fun mapTurnsMissingValuesIntoFailures() {
		val missing = CallResult.Success(JsonObject()).map { it.get("match")?.asJsonObject }
		assertEquals(MinigameProtocol.INVALID_RESPONSE, assertIs<CallResult.Failure>(missing).message)
		val failure: CallResult<JsonObject> = CallResult.Failure("offline", retryable = true)
		assertEquals(failure, failure.map { it })
	}

	private fun json(text: String): JsonObject = JsonParser.parseString(text.trimIndent()).asJsonObject

	private fun invite(id: String, status: String) =
		"""{"inviteId":"$id","gameId":"connectfour","options":{},"from":{"id":"$UUID_B","name":"Alex","kind":"minecraft"},
		   "to":{"id":"$UUID_A","name":"Steve","kind":"minecraft"},"createdAt":1700000000000,"expiresAt":1700000060000,"status":"$status"}"""

	private fun lobby(status: String = "OPEN", code: String = "K7QF2M") =
		"""{"code":"$code","gameId":"connectfour","options":{},"host":{"id":"$UUID_B","name":"Alex","kind":"minecraft"},
		   "createdAt":1,"expiresAt":1700000600000,"status":"$status","matchId":null}"""

	private fun match(
		matchId: String = UUID_M,
		gameId: String = "tictactoe",
		status: String = "ACTIVE",
		yourSeat: Int = 1,
		options: String = "{}",
		state: String = """{"board":[0,0,0,0,0,0,0,0,0],"turn":1}""",
		result: String = "null",
		lastAction: String = "null",
		players: String = """[{"id":"$UUID_B","name":"Alex","kind":"minecraft","online":true},{"id":"web:$UUID_A","name":"Steve","kind":"web","online":false}]""",
		extra: String = "",
	) = """{"matchId":"$matchId","gameId":"$gameId","revision":3,"status":"$status","round":1,"options":$options,"yourSeat":$yourSeat,
		   "players":$players,"actors":[1],"turnDeadline":1700000030000,"serverTime":1700000000000,"state":$state,"result":$result,
		   "rematchVotes":[],"closedSeats":[0],"lastAction":$lastAction$extra}"""

	private companion object {
		const val TOKEN = "0123456789abcdef0123456789abcdef0123456789abcdef"
		const val UUID_A = "11111111-1111-4111-8111-111111111111"
		const val UUID_B = "22222222-2222-4222-8222-222222222222"
		const val UUID_C = "33333333-3333-4333-8333-333333333333"
		const val UUID_M = "44444444-4444-4444-8444-444444444444"
		const val UUID_N = "55555555-5555-4555-8555-555555555555"
	}
}
