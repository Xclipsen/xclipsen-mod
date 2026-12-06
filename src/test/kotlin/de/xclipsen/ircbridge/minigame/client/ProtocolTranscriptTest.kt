package de.xclipsen.ircbridge.minigame.client

import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import de.xclipsen.ircbridge.minigame.core.CanonicalJson
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlin.test.fail

/**
 * Runs a transcript recorded from the real backend service through the client's request builders, parsers and
 * [OnlineMatch]. The transcript comes from the backend repo (`node scripts/generate-minigame-protocol-samples.js`,
 * copied to `src/test/resources/minigames/protocol/transcript.json`); when the wire format changes on either side,
 * regenerate it and update docs/minigames.md section 4 together with the key lists below.
 */
class ProtocolTranscriptTest {
	private class Exchange(
		val step: String,
		val actor: String?,
		val method: String,
		val path: String,
		val query: Map<String, String>,
		val body: JsonObject?,
		val status: Int,
		val response: JsonObject,
	) {
		val ok: Boolean get() = status in 200..299

		override fun toString(): String = "$method $path ($step)"
	}

	private val exchanges = load()

	@Test
	fun theClientBuildsTheRequestsTheBackendAccepted() {
		var checked = 0
		for (exchange in exchanges) {
			val body = exchange.body
			if (body != null) {
				// The malformed body is deliberately invalid, and the mod never changes presence (it disconnects instead).
				if (exchange.response.get("code")?.asString == "invalid_request" || exchange.path == "/presence") continue
				assertJsonEquals(body, clientBody(exchange.path, body), exchange.toString())
				checked++
			} else if (exchange.query.isNotEmpty()) {
				assertEquals(exchange.query, clientQuery(exchange.path, exchange.query), exchange.toString())
				checked++
			}
		}
		assertTrue(checked > 40, "the transcript should exercise most requests")
	}

	@Test
	fun everySuccessfulResponseParses() {
		for (exchange in exchanges.filter { it.ok }) {
			val response = exchange.response
			val label = exchange.toString()
			when (exchange.path) {
				"/games" -> assertTrue(response.getAsJsonArray("games").size() > 0, label)
				"/session" -> {
					val session = assertNotNull(MinigameProtocol.parseSession(response), label)
					assertEquals(response.string("sessionToken"), session.token, label)
					assertEquals(response.get("cursor").asLong.toString(), session.cursor, label)
					assertEquals(response.getAsJsonObject("player").string("id"), session.player.id, label)
					assertNotNull(session.snapshot, label)
				}
				"/events" -> {
					val batch = assertNotNull(MinigameProtocol.parseEvents(response), label)
					assertEquals(response.get("cursor").asLong.toString(), batch.cursor, label)
					assertEquals(response.getAsJsonArray("events").size(), batch.events.size, "$label: no event may be dropped")
					assertEquals(response.has("resync"), batch.resync, label)
					if (batch.resync) assertNotNull(batch.snapshot, label)
				}
				"/snapshot" -> assertNotNull(MinigameProtocol.parseSnapshot(response), label)
				"/presence" -> assertNotNull(MinigameProtocol.parsePlayer(response.getAsJsonObject("player")), label)
				"/disconnect", "/matches/close" -> assertEquals(true, response.get("ok")?.asBoolean, label)
				"/invites", "/invites/cancel" -> assertNotNull(MinigameProtocol.parseInvite(response.getAsJsonObject("invite")), label)
				"/invites/respond" -> {
					assertNotNull(MinigameProtocol.parseInvite(response.getAsJsonObject("invite")), label)
					response.objectOrNull("match")?.let { assertNotNull(MinigameProtocol.parseMatch(it), label) }
				}
				"/lobbies", "/lobbies/close" -> assertNotNull(MinigameProtocol.parseLobby(response.getAsJsonObject("lobby")), label)
				"/lobbies/join", "/matches/action", "/matches/resign", "/matches/rematch" ->
					assertNotNull(MinigameProtocol.parseMatch(response.getAsJsonObject("match")), label)
				"/stats" -> assertEquals(response.getAsJsonObject("player").string("name"), MinigameProtocol.parseStats(response)?.playerName, label)
				"/leaderboard" -> assertEquals(response.getAsJsonArray("entries").size(), MinigameProtocol.parseLeaderboard(response)?.entries?.size, label)
				else -> fail("$label: unknown endpoint; teach the client and this test about it")
			}
		}
	}

	@Test
	fun everyEventIsUnderstood() {
		val envelopes = exchanges.filter { it.path == "/events" }.flatMap { exchange ->
			exchange.response.getAsJsonArray("events").map { it.asJsonObject }
		}
		assertEquals(EVENT_DATA_KEYS.keys, envelopes.map { it.string("type") }.toSet(), "the transcript covers every event type")
		for (raw in envelopes) {
			val envelope = assertNotNull(MinigameProtocol.parseEnvelope(raw), raw.toString())
			val event = assertNotNull(MinigameProtocol.parseEvent(envelope), "${envelope.type} must parse")
			val data = raw.getAsJsonObject("data")
			when (event) {
				is ServerEvent.MatchClosed -> assertEquals(data.get("seat").asInt, event.seat)
				is ServerEvent.ActionRejected -> {
					assertEquals(data.string("code"), event.code)
					assertNotNull(event.match, "action.rejected carries the current match")
				}
				is ServerEvent.PresenceChanged -> assertEquals(data.get("online").asBoolean, event.online)
				is ServerEvent.MatchEnded -> assertEquals(data.getAsJsonObject("match").getAsJsonObject("result").get("rated").asBoolean, event.match.result?.rated)
				is ServerEvent.RematchStarted -> assertEquals(data.string("previousMatchId"), event.previousMatchId)
				else -> Unit
			}
		}
	}

	@Test
	fun errorResponsesCarryACodeAndAMessage() {
		val errors = exchanges.filterNot { it.ok }
		assertTrue(errors.isNotEmpty())
		for (exchange in errors) {
			val error = MinigameProtocol.parseError(exchange.status, exchange.response)
			assertEquals(exchange.response.string("code"), error.code, exchange.toString())
			assertEquals(exchange.response.string("error"), error.message, exchange.toString())
			exchange.response.objectOrNull("match")?.let { assertNotNull(MinigameProtocol.parseMatch(it), exchange.toString()) }
		}
		val statusByCode = errors.associate { it.response.string("code") to it.status }
		assertEquals(409, statusByCode["not_your_turn"])
		assertEquals(409, statusByCode["revision_mismatch"])
		assertEquals(401, statusByCode["invalid_session"])
		assertEquals(401, statusByCode["unauthorized"])
	}

	@Test
	fun wireObjectsHaveExactlyTheDocumentedKeys() {
		for (exchange in exchanges.filter { it.ok }) {
			val response = exchange.response
			val label = exchange.toString()
			when (exchange.path) {
				"/session" -> {
					assertKeys(SESSION_KEYS, response, label)
					assertKeys(SELF_KEYS, response.getAsJsonObject("player"), label)
					checkSnapshot(response.getAsJsonObject("snapshot"), label)
				}
				"/snapshot" -> checkSnapshot(response, label)
				"/events" -> {
					assertKeys(if (response.has("resync")) RESYNC_KEYS else EVENTS_KEYS, response, label)
					response.objectOrNull("snapshot")?.let { checkSnapshot(it, label) }
					for (element in response.getAsJsonArray("events")) {
						val envelope = element.asJsonObject
						assertKeys(ENVELOPE_KEYS, envelope, label)
						val type = envelope.string("type")
						val data = envelope.getAsJsonObject("data")
						assertKeys(EVENT_DATA_KEYS.getValue(type), data, "$label $type")
						data.objectOrNull("match")?.let { checkMatch(it, "$label $type") }
						data.objectOrNull("invite")?.let { checkInvite(it, "$label $type") }
						data.objectOrNull("lobby")?.let { checkLobby(it, "$label $type") }
					}
				}
				else -> {
					response.objectOrNull("match")?.let { checkMatch(it, label) }
					response.objectOrNull("invite")?.let { checkInvite(it, label) }
					response.objectOrNull("lobby")?.let { checkLobby(it, label) }
				}
			}
		}
	}

	@Test
	fun onlineMatchesFollowTheBackendForBothPlayers() {
		for (player in listOf("Steve", "Alex")) {
			val replay = Replay(player)
			exchanges.filter { it.actor == player }.forEach(replay::apply)
			val handle = assertNotNull(replay.handle, "$player saw a match")
			val latest = assertNotNull(replay.latest)
			val snapshot = handle.snapshot
			assertEquals(latest.matchId, snapshot.matchId, player)
			assertEquals(latest.revision, snapshot.revision, player)
			assertEquals(latest.status, snapshot.status, player)
			assertEquals(latest.round, snapshot.round, player)
			assertJsonEquals(latest.state, snapshot.view, player)
			assertTrue(replay.confirmedActions > 0, "$player had own actions confirmed")
			assertFalse(handle.hasPendingAction, player)
		}
	}

	/** Feeds one player's responses and events into [OnlineMatch] the way the controller does. */
	private inner class Replay(private val player: String) {
		var handle: OnlineMatch? = null
		var latest: MatchData? = null
		var confirmedActions = 0
		private val transport = RecordingTransport()
		private var nextRequestId = ""

		fun apply(exchange: Exchange) {
			val response = exchange.response
			when (exchange.path) {
				"/matches/action" -> submit(exchange)
				"/session" -> response.objectOrNull("snapshot")?.objectOrNull("match")?.let { show(parse(it)) }
				"/events" -> {
					response.objectOrNull("snapshot")?.objectOrNull("match")?.let { show(parse(it)) }
					response.getAsJsonArray("events").forEach { event(it.asJsonObject) }
				}
				"/matches/rematch" -> response.objectOrNull("match")?.let { match ->
					val parsed = parse(match)
					val current = assertNotNull(handle)
					if (parsed.matchId == current.matchId) show(parsed) else nextRound(current.matchId, parsed)
				}
				else -> response.objectOrNull("match")?.let { show(parse(it)) }
			}
		}

		private fun submit(exchange: Exchange) {
			val current = handle
			val body = assertNotNull(exchange.body)
			val stale = body.get("expectedRevision").asLong != current?.snapshot?.revision
			if (current == null || !current.snapshot.canAct || stale || exchange.response.has("duplicate")) {
				// The mod never sends these attempts (out of turn, on an old revision, or a retry); it only sees the answer.
				exchange.response.objectOrNull("match")?.let { show(parse(it)) }
				return
			}
			nextRequestId = body.string("requestId")
			current.submit(body.getAsJsonObject("action"))
			val sent = transport.actions.removeAt(transport.actions.lastIndex)
			assertJsonEquals(body, MinigameRequests.action(sent.matchId, sent.requestId, sent.expectedRevision, sent.action), "$player: ${exchange.step}")
			if (exchange.ok) {
				sent.callback(CallResult.Success(parse(assertNotNull(exchange.response.objectOrNull("match")))))
				confirmedActions++
				assertFalse(current.hasPendingAction, "$player: ${exchange.step}")
			} else {
				val error = MinigameProtocol.parseError(exchange.status, exchange.response)
				sent.callback(CallResult.Failure(error.message, error.code, exchange.status, exchange.response))
			}
			latest = maxOf(latest, current.current)
		}

		private fun event(raw: JsonObject) {
			val event = assertNotNull(MinigameProtocol.parseEnvelope(raw)?.let(MinigameProtocol::parseEvent))
			val current = handle
			when (event) {
				is ServerEvent.MatchStarted -> show(event.match)
				is ServerEvent.MatchUpdated -> show(event.match)
				is ServerEvent.MatchEnded -> show(event.match)
				is ServerEvent.RematchStarted -> nextRound(event.previousMatchId, event.match)
				is ServerEvent.ActionRejected -> {
					assertNotNull(current).rejectAction(event.requestId, event.error, event.match)
					event.match?.let { latest = maxOf(latest, it) }
				}
				is ServerEvent.PresenceChanged -> {
					assertNotNull(current).presenceChanged(event.seat, event.online, event.reconnectDeadline)
					assertEquals(event.online, current.snapshot.players[event.seat].online)
				}
				is ServerEvent.MatchClosed -> {
					assertNotNull(current).closedBy(event.seat)
					assertTrue(current.snapshot.opponentLeft)
				}
				else -> Unit
			}
		}

		private fun show(match: MatchData) {
			val current = handle
			if (current == null || current.matchId != match.matchId) {
				handle = OnlineMatch(match, transport, ServerClock { 0L }, Listener, now = { 0L }, newRequestId = { nextRequestId })
			} else {
				// Revisions only ever move forward; an older one (e.g. inside a late action.rejected) is ignored.
				assertEquals(match.revision >= current.snapshot.revision, current.accept(match), "$player: revision ${match.revision}")
			}
			latest = maxOf(latest, match)
		}

		private fun nextRound(previousMatchId: String, match: MatchData) {
			val current = assertNotNull(handle)
			if (current.matchId == match.matchId) return show(match)
			assertTrue(current.startNextRound(previousMatchId, match), "$player: rematch of $previousMatchId")
			latest = match
		}

		private fun maxOf(known: MatchData?, candidate: MatchData): MatchData = when {
			known == null || known.matchId != candidate.matchId || candidate.revision >= known.revision -> candidate
			else -> known
		}
	}

	private class SentAction(val matchId: String, val requestId: String, val expectedRevision: Long, val action: JsonObject, val callback: (CallResult<MatchData>) -> Unit)

	private class RecordingTransport : OnlineMatch.Transport {
		val actions = mutableListOf<SentAction>()

		override fun sendAction(matchId: String, requestId: String, expectedRevision: Long, action: JsonObject, callback: (CallResult<MatchData>) -> Unit) {
			actions += SentAction(matchId, requestId, expectedRevision, action, callback)
		}

		override fun resign(matchId: String, callback: (CallResult<MatchData>) -> Unit) = Unit

		override fun rematch(matchId: String, callback: (CallResult<MatchData>) -> Unit) = Unit

		override fun close(matchId: String, callback: (CallResult<Unit>) -> Unit) = Unit
	}

	private object Listener : OnlineMatch.Listener {
		override fun onChanged(match: OnlineMatch, previous: MatchSnapshot, current: MatchSnapshot) = Unit
	}

	private fun clientBody(path: String, recorded: JsonObject): JsonObject = when (path) {
		"/session" -> MinigameRequests.session(recorded.string("clientVersion"))
		"/disconnect" -> MinigameRequests.disconnect()
		"/invites" -> MinigameRequests.invite(recorded.string("target"), recorded.string("gameId"), recorded.getAsJsonObject("options"))
		"/invites/respond" -> MinigameRequests.respondToInvite(recorded.string("inviteId"), recorded.get("accept").asBoolean)
		"/invites/cancel" -> MinigameRequests.cancelInvite(recorded.string("inviteId"))
		"/lobbies" -> MinigameRequests.createLobby(recorded.string("gameId"), recorded.getAsJsonObject("options"))
		"/lobbies/join", "/lobbies/close" -> MinigameRequests.lobbyCode(recorded.string("code"))
		"/matches/action" -> MinigameRequests.action(
			recorded.string("matchId"),
			recorded.string("requestId"),
			recorded.get("expectedRevision").asLong,
			recorded.getAsJsonObject("action"),
		)
		"/matches/resign", "/matches/rematch", "/matches/close" -> MinigameRequests.match(recorded.string("matchId"))
		else -> fail("POST $path is not built by the client")
	}

	private fun clientQuery(path: String, recorded: Map<String, String>): Map<String, String> = when (path) {
		"/events" -> MinigameRequests.events(recorded.getValue("after"), recorded.getValue("wait").toInt())
		"/stats" -> MinigameRequests.stats(recorded["player"])
		"/leaderboard" -> MinigameRequests.leaderboard(recorded.getValue("gameId"))
		else -> fail("GET $path with a query is not built by the client")
	}

	private fun checkSnapshot(snapshot: JsonObject, label: String) {
		assertKeys(SNAPSHOT_KEYS, snapshot, label)
		assertKeys(SELF_KEYS, snapshot.getAsJsonObject("player"), label)
		assertKeys(setOf("incoming", "outgoing"), snapshot.getAsJsonObject("invites"), label)
		snapshot.getAsJsonObject("invites").entrySet().forEach { (_, list) -> list.asJsonArray.forEach { checkInvite(it.asJsonObject, label) } }
		snapshot.objectOrNull("match")?.let { checkMatch(it, label) }
		snapshot.objectOrNull("lobby")?.let { checkLobby(it, label) }
	}

	private fun checkMatch(match: JsonObject, label: String) {
		assertKeys(MATCH_KEYS, match, label)
		match.getAsJsonArray("players").forEach { assertKeys(SEAT_KEYS, it.asJsonObject, label) }
		match.objectOrNull("result")?.let { assertKeys(RESULT_KEYS, it, label) }
		match.objectOrNull("lastAction")?.let { assertKeys(LAST_ACTION_KEYS, it, label) }
	}

	private fun checkInvite(invite: JsonObject, label: String) {
		assertKeys(INVITE_KEYS, invite, label)
		assertKeys(PLAYER_KEYS, invite.getAsJsonObject("from"), label)
		assertKeys(PLAYER_KEYS, invite.getAsJsonObject("to"), label)
	}

	private fun checkLobby(lobby: JsonObject, label: String) {
		assertKeys(LOBBY_KEYS, lobby, label)
		assertKeys(PLAYER_KEYS, lobby.getAsJsonObject("host"), label)
	}

	private fun assertKeys(expected: Set<String>, json: JsonObject, label: String) =
		assertEquals(expected, json.keySet(), "$label: keys differ from docs/minigames.md section 4")

	private fun assertJsonEquals(expected: JsonElement, actual: JsonElement, label: String) =
		assertEquals(CanonicalJson.stringify(expected), CanonicalJson.stringify(actual), label)

	private fun parse(match: JsonObject): MatchData = assertNotNull(MinigameProtocol.parseMatch(match), match.toString())

	private fun JsonObject.string(name: String): String = get(name).asString

	private fun JsonObject.objectOrNull(name: String): JsonObject? = get(name)?.takeIf { it.isJsonObject }?.asJsonObject

	private fun load(): List<Exchange> {
		val stream = ProtocolTranscriptTest::class.java.getResourceAsStream(RESOURCE)
			?: fail("Missing $RESOURCE; run the backend's scripts/generate-minigame-protocol-samples.js and copy the file.")
		val transcript = stream.bufferedReader().use { JsonParser.parseReader(it).asJsonObject }
		assertEquals(1, transcript.get("version").asInt, "transcript version")
		return transcript.getAsJsonArray("exchanges").map { element ->
			val json = element.asJsonObject
			Exchange(
				step = json.string("step"),
				actor = json.get("actor")?.takeUnless { it.isJsonNull }?.asString,
				method = json.string("method"),
				path = json.string("path"),
				query = json.objectOrNull("query")?.entrySet()?.associate { (key, value) -> key to value.asString }.orEmpty(),
				body = json.objectOrNull("body"),
				status = json.get("status").asInt,
				response = assertIs<JsonObject>(json.get("response")),
			)
		}
	}

	private companion object {
		const val RESOURCE = "/minigames/protocol/transcript.json"

		val PLAYER_KEYS = setOf("id", "name", "kind")
		val SELF_KEYS = PLAYER_KEYS + "acceptInvites"
		val SEAT_KEYS = PLAYER_KEYS + "online"
		val SESSION_KEYS = setOf("sessionToken", "player", "cursor", "snapshot")
		val SNAPSHOT_KEYS = setOf("player", "match", "invites", "lobby", "serverTime")
		val EVENTS_KEYS = setOf("events", "cursor", "serverTime")
		val RESYNC_KEYS = EVENTS_KEYS + setOf("resync", "snapshot")
		val ENVELOPE_KEYS = setOf("id", "type", "data", "at")
		val MATCH_KEYS = setOf(
			"matchId", "gameId", "revision", "status", "round", "options", "yourSeat", "players", "actors", "turnDeadline",
			"turnMs", "serverTime", "state", "result", "rematchVotes", "closedSeats", "lastAction",
		)
		val RESULT_KEYS = setOf("winnerSeat", "draw", "reason", "highlight", "rated")
		val LAST_ACTION_KEYS = setOf("seat", "action", "requestId")
		val INVITE_KEYS = setOf("inviteId", "gameId", "options", "from", "to", "createdAt", "expiresAt", "status")
		val LOBBY_KEYS = setOf("code", "gameId", "options", "host", "createdAt", "expiresAt", "status", "matchId")
		val EVENT_DATA_KEYS = mapOf(
			"invite.received" to setOf("invite"),
			"invite.updated" to setOf("invite"),
			"match.started" to setOf("match"),
			"match.updated" to setOf("match"),
			"match.ended" to setOf("match"),
			"match.closed" to setOf("matchId", "seat"),
			"action.rejected" to setOf("matchId", "requestId", "code", "error", "match"),
			"presence.changed" to setOf("matchId", "seat", "online", "reconnectDeadline"),
			"lobby.updated" to setOf("lobby"),
			"rematch.started" to setOf("previousMatchId", "match"),
		)
	}
}
