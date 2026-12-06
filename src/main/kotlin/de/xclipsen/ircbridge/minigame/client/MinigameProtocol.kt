package de.xclipsen.ircbridge.minigame.client

import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonPrimitive
import java.math.BigDecimal
import java.util.Locale
import java.util.UUID

/*
 * Wire model of the minigame backend v2 (docs/minigames.md, section 4) and its defensive parser. Every parse
 * function returns null for input that does not match the contract; list parsers drop invalid entries and cap
 * their length, so a misbehaving backend can never break the client.
 */

data class PlayerRef(val id: String, val name: String, val kind: String)

data class Invite(
	val inviteId: String,
	val gameId: String,
	val options: JsonObject,
	val from: PlayerRef,
	val to: PlayerRef,
	val createdAt: Long,
	val expiresAt: Long,
	val status: String,
) {
	val pending: Boolean get() = status == STATUS_PENDING

	companion object {
		const val STATUS_PENDING = "PENDING"
		const val STATUS_ACCEPTED = "ACCEPTED"
		const val STATUS_DENIED = "DENIED"
		const val STATUS_EXPIRED = "EXPIRED"
		const val STATUS_CANCELLED = "CANCELLED"
		val STATUSES = setOf(STATUS_PENDING, STATUS_ACCEPTED, STATUS_DENIED, STATUS_EXPIRED, STATUS_CANCELLED)
	}
}

data class Lobby(
	val code: String,
	val gameId: String,
	val options: JsonObject,
	val host: PlayerRef?,
	val expiresAt: Long,
	val status: String,
) {
	val open: Boolean get() = status == STATUS_OPEN

	companion object {
		const val STATUS_OPEN = "OPEN"

		/**
		 * The own open lobby after a `lobby.updated` event. Updates only ever report a lobby leaving OPEN, and an
		 * update for an older lobby (closed because a new one was created) must not clear the current one.
		 */
		fun afterUpdate(current: Lobby?, update: Lobby): Lobby? = if (current?.code == update.code) update.takeIf(Lobby::open) else current
	}
}

data class MatchSeat(val id: String, val name: String, val kind: String, val online: Boolean)

data class LastAction(val seat: Int, val action: JsonObject, val requestId: String?)

/** A match as the backend renders it for the receiving seat. */
data class MatchData(
	val matchId: String,
	val gameId: String,
	val revision: Long,
	val status: MatchStatus,
	val round: Int,
	val options: JsonObject,
	val yourSeat: Int,
	val players: List<MatchSeat>,
	val actors: List<Int>,
	val turnDeadline: Long?,
	val serverTime: Long?,
	/** The engine view for [yourSeat]; empty when the backend has none (a match cancelled by an engine error). */
	val state: JsonObject,
	val result: MatchResult?,
	val rematchVotes: List<Int>,
	val lastAction: LastAction?,
	/** Seats that left the (finished) match screen; no rematch is possible once one did. */
	val closedSeats: List<Int> = emptyList(),
	/** Length of the running turn clock that ends at [turnDeadline]. */
	val turnMs: Long? = null,
)

data class ServerSnapshot(
	val player: PlayerRef?,
	val match: MatchData?,
	val incoming: List<Invite>,
	val outgoing: List<Invite>,
	val lobby: Lobby?,
	val serverTime: Long?,
)

data class SessionInfo(val token: String, val player: PlayerRef, val cursor: String, val snapshot: ServerSnapshot?) {
	override fun toString(): String = "SessionInfo(player=$player, cursor=$cursor)"
}

data class EventEnvelope(val id: String, val type: String, val data: JsonObject, val at: Long)

data class EventBatch(
	val events: List<EventEnvelope>,
	val cursor: String,
	val serverTime: Long?,
	val resync: Boolean,
	val snapshot: ServerSnapshot?,
)

sealed interface ServerEvent {
	data class InviteReceived(val invite: Invite) : ServerEvent
	data class InviteUpdated(val invite: Invite) : ServerEvent
	data class MatchStarted(val match: MatchData) : ServerEvent
	data class MatchUpdated(val match: MatchData) : ServerEvent
	data class MatchEnded(val match: MatchData) : ServerEvent
	/** [reason] is `expired` when the backend dropped the finished match while both seats still had it open; [seat] is then the other seat. */
	data class MatchClosed(val matchId: String, val seat: Int, val reason: String? = null) : ServerEvent {
		val expired: Boolean get() = reason == REASON_EXPIRED

		companion object {
			const val REASON_EXPIRED = "expired"
		}
	}
	data class ActionRejected(val matchId: String, val requestId: String, val code: String, val error: String, val match: MatchData?) : ServerEvent
	data class PresenceChanged(val matchId: String, val seat: Int, val online: Boolean, val reconnectDeadline: Long?) : ServerEvent
	data class LobbyUpdated(val lobby: Lobby) : ServerEvent
	data class RematchStarted(val previousMatchId: String, val match: MatchData) : ServerEvent
}

data class GameStatLine(
	val wins: Int,
	val losses: Int,
	val draws: Int,
	val rating: Int,
	val streak: Int,
	val bestStreak: Int,
	val played: Int,
)

data class PlayerStats(val playerName: String, val games: Map<String, GameStatLine>)

data class LeaderboardEntry(val name: String, val rating: Int, val wins: Int, val losses: Int, val draws: Int)

data class Leaderboard(val gameId: String, val entries: List<LeaderboardEntry>)

/** An HTTP error body `{code, error}` reduced to safe text. */
data class ApiError(val code: String?, val message: String)

/** Result of a backend call, delivered on the client thread. */
sealed interface CallResult<out T> {
	data class Success<T>(val value: T) : CallResult<T>

	/** [retryable]: the request may not have reached the backend (transport error, timeout, 5xx). */
	data class Failure(
		val message: String,
		val code: String? = null,
		val status: Int? = null,
		val body: JsonObject? = null,
		val retryable: Boolean = false,
	) : CallResult<Nothing>
}

inline fun <T, R> CallResult<T>.map(transform: (T) -> R?): CallResult<R> = when (this) {
	is CallResult.Success -> transform(value)?.let { CallResult.Success(it) } ?: CallResult.Failure(MinigameProtocol.INVALID_RESPONSE)
	is CallResult.Failure -> this
}

object MinigameProtocol {
	const val API_PATH = "/api/minigames/v2"
	const val INVALID_RESPONSE = "The minigame server sent an invalid response."
	const val MAX_EVENTS = 200
	const val MAX_INVITES = 50
	const val MAX_LEADERBOARD_ENTRIES = 50
	const val MAX_STAT_GAMES = 64
	const val MAX_TEXT_LENGTH = 200
	private const val MAX_OPTION_ENTRIES = 16
	private const val MAX_OPTION_STRING_LENGTH = 64
	private const val INITIAL_CURSOR = "0"
	private const val DEFAULT_RATING = 1000

	val GAME_ID = Regex("^[a-z0-9]{2,24}$")
	/** Invite, match and request ids. */
	val IDENTIFIER = Regex("^[A-Za-z0-9_-]{1,128}$")
	val PLAYER_ID = Regex("^[A-Za-z0-9:._-]{1,128}$")
	val PLAYER_NAME = Regex("^[A-Za-z0-9_]{1,16}$")
	/** Names a player can be invited by (Minecraft rules). */
	val INVITABLE_NAME = Regex("^[A-Za-z0-9_]{3,16}$")
	val LOBBY_CODE = Regex("^[ABCDEFGHJKMNPQRSTUVWXYZ23456789]{6}$")
	private val PLAYER_KIND = Regex("^[a-z]{1,16}$")
	private val SESSION_TOKEN = Regex("^[A-Za-z0-9._~+/=-]{16,512}$")
	private val CURSOR = Regex("^[A-Za-z0-9_.:-]{1,64}$")
	private val EVENT_TYPE = Regex("^[a-z]{1,24}\\.[a-z_]{1,24}$")
	private val ERROR_CODE = Regex("^[a-z][a-z0-9_]{0,47}$")
	private val RESULT_REASON = Regex("^[a-z_]{1,32}$")
	private val LOBBY_STATUS = Regex("^[A-Z_]{1,16}$")
	private val WHITESPACE = Regex("\\s+")

	fun isGameId(value: String?): Boolean = value != null && GAME_ID.matches(value)

	fun isIdentifier(value: String?): Boolean = value != null && IDENTIFIER.matches(value)

	/** Upper-cases and trims user input; null when it is not a lobby code. */
	fun normalizeLobbyCode(raw: String?): String? = raw?.trim()?.uppercase(Locale.ROOT)?.takeIf(LOBBY_CODE::matches)

	fun newRequestId(): String = UUID.randomUUID().toString().replace("-", "")

	// ── Top-level responses ──────────────────────────────────────────────────

	fun parseSession(json: JsonObject?): SessionInfo? {
		json ?: return null
		val token = json.string("sessionToken")?.takeIf(SESSION_TOKEN::matches) ?: return null
		val player = json.obj("player")?.let(::parsePlayer) ?: return null
		val cursor = cursorOf(json.get("cursor")) ?: INITIAL_CURSOR
		return SessionInfo(token, player, cursor, json.obj("snapshot")?.let(::parseSnapshot))
	}

	fun parseSnapshot(json: JsonObject?): ServerSnapshot? {
		json ?: return null
		val invites = json.obj("invites")
		return ServerSnapshot(
			player = json.obj("player")?.let(::parsePlayer),
			match = json.obj("match")?.let(::parseMatch),
			incoming = parseInvites(invites?.array("incoming")),
			outgoing = parseInvites(invites?.array("outgoing")),
			lobby = json.obj("lobby")?.let(::parseLobby),
			serverTime = json.long("serverTime"),
		)
	}

	fun parseEvents(json: JsonObject?): EventBatch? {
		json ?: return null
		val cursor = cursorOf(json.get("cursor")) ?: return null
		val resync = json.bool("resync") == true
		val snapshot = json.obj("snapshot")?.let(::parseSnapshot)
		if (resync && snapshot == null) return null
		val events = json.array("events")?.asSequence()
			?.mapNotNull { it.asObjectOrNull()?.let(::parseEnvelope) }
			?.take(MAX_EVENTS)
			?.toList()
			.orEmpty()
		return EventBatch(events, cursor, json.long("serverTime"), resync, snapshot)
	}

	fun parseEnvelope(json: JsonObject): EventEnvelope? {
		val id = cursorOf(json.get("id")) ?: return null
		val type = json.string("type")?.takeIf(EVENT_TYPE::matches) ?: return null
		val data = json.obj("data") ?: return null
		return EventEnvelope(id, type, data, json.long("at") ?: 0L)
	}

	/** Typed event, or null for unknown types and malformed data. */
	fun parseEvent(envelope: EventEnvelope): ServerEvent? {
		val data = envelope.data
		return when (envelope.type) {
			"invite.received" -> data.obj("invite")?.let(::parseInvite)?.let(ServerEvent::InviteReceived)
			"invite.updated" -> data.obj("invite")?.let(::parseInvite)?.let(ServerEvent::InviteUpdated)
			"match.started" -> data.obj("match")?.let(::parseMatch)?.let(ServerEvent::MatchStarted)
			"match.updated" -> data.obj("match")?.let(::parseMatch)?.let(ServerEvent::MatchUpdated)
			"match.ended" -> data.obj("match")?.let(::parseMatch)?.let(ServerEvent::MatchEnded)
			"match.closed" -> {
				val matchId = data.string("matchId")?.takeIf(IDENTIFIER::matches) ?: return null
				val seat = data.seat("seat") ?: return null
				ServerEvent.MatchClosed(matchId, seat, data.string("reason")?.takeIf(RESULT_REASON::matches))
			}
			"action.rejected" -> {
				val matchId = data.string("matchId")?.takeIf(IDENTIFIER::matches) ?: return null
				val requestId = data.string("requestId")?.takeIf(IDENTIFIER::matches) ?: return null
				val code = data.string("code")?.takeIf(ERROR_CODE::matches) ?: "rejected"
				val error = sanitizeText(data.string("error")).ifEmpty { "The move was rejected." }
				ServerEvent.ActionRejected(matchId, requestId, code, error, data.obj("match")?.let(::parseMatch))
			}
			"presence.changed" -> {
				val matchId = data.string("matchId")?.takeIf(IDENTIFIER::matches) ?: return null
				val seat = data.seat("seat") ?: return null
				val online = data.bool("online") ?: return null
				ServerEvent.PresenceChanged(matchId, seat, online, data.long("reconnectDeadline"))
			}
			"lobby.updated" -> data.obj("lobby")?.let(::parseLobby)?.let(ServerEvent::LobbyUpdated)
			"rematch.started" -> {
				val previous = data.string("previousMatchId")?.takeIf(IDENTIFIER::matches) ?: return null
				val match = data.obj("match")?.let(::parseMatch) ?: return null
				ServerEvent.RematchStarted(previous, match)
			}
			else -> null
		}
	}

	// ── Entities ─────────────────────────────────────────────────────────────

	fun parsePlayer(json: JsonObject): PlayerRef? {
		val id = json.string("id")?.takeIf(PLAYER_ID::matches) ?: return null
		val name = json.string("name")?.takeIf(PLAYER_NAME::matches) ?: return null
		val kind = json.string("kind")?.takeIf(PLAYER_KIND::matches) ?: MatchPlayer.KIND_MINECRAFT
		return PlayerRef(id, name, kind)
	}

	fun parseInvite(json: JsonObject): Invite? {
		val inviteId = json.string("inviteId")?.takeIf(IDENTIFIER::matches) ?: return null
		val gameId = json.string("gameId")?.takeIf(GAME_ID::matches) ?: return null
		val from = json.obj("from")?.let(::parsePlayer) ?: return null
		val to = json.obj("to")?.let(::parsePlayer) ?: return null
		val status = json.string("status")?.takeIf(Invite.STATUSES::contains) ?: return null
		val expiresAt = json.long("expiresAt") ?: return null
		return Invite(inviteId, gameId, options(json.get("options")), from, to, json.long("createdAt") ?: 0L, expiresAt, status)
	}

	fun parseLobby(json: JsonObject): Lobby? {
		val code = json.string("code")?.takeIf(LOBBY_CODE::matches) ?: return null
		val gameId = json.string("gameId")?.takeIf(GAME_ID::matches) ?: return null
		val host = (json.obj("host") ?: json.obj("owner"))?.let(::parsePlayer)
		val status = json.string("status")?.takeIf(LOBBY_STATUS::matches) ?: Lobby.STATUS_OPEN
		return Lobby(code, gameId, options(json.get("options")), host, json.long("expiresAt") ?: 0L, status)
	}

	fun parseMatch(json: JsonObject): MatchData? {
		val matchId = json.string("matchId")?.takeIf(IDENTIFIER::matches) ?: return null
		val gameId = json.string("gameId")?.takeIf(GAME_ID::matches) ?: return null
		val revision = json.long("revision")?.takeIf { it >= 0L } ?: return null
		val status = json.string("status")?.let { value -> MatchStatus.entries.firstOrNull { it.name == value } } ?: return null
		val yourSeat = json.seat("yourSeat") ?: return null
		val players = json.array("players")?.mapNotNull { it.asObjectOrNull()?.let(::parseSeat) } ?: return null
		if (players.size != 2) return null
		// Only a match the backend cancelled after an engine failure has no view.
		val state = json.obj("state") ?: if (status != MatchStatus.ACTIVE && json.get("state")?.isJsonNull == true) JsonObject() else return null
		val result = json.get("result")?.asObjectOrNull()?.let { parseResult(it) ?: return null }
		return MatchData(
			matchId = matchId,
			gameId = gameId,
			revision = revision,
			status = status,
			round = json.int("round")?.takeIf { it >= 1 } ?: 1,
			options = options(json.get("options")),
			yourSeat = yourSeat,
			players = players,
			actors = seats(json.array("actors")),
			turnDeadline = json.long("turnDeadline")?.takeIf { it > 0L },
			serverTime = json.long("serverTime")?.takeIf { it > 0L },
			state = state,
			result = result,
			rematchVotes = seats(json.array("rematchVotes")),
			lastAction = json.obj("lastAction")?.let(::parseLastAction),
			closedSeats = seats(json.array("closedSeats")),
			turnMs = json.long("turnMs")?.takeIf { it > 0L },
		)
	}

	fun parseStats(json: JsonObject?): PlayerStats? {
		json ?: return null
		val name = json.obj("player")?.string("name")?.takeIf(PLAYER_NAME::matches) ?: return null
		val games = linkedMapOf<String, GameStatLine>()
		json.obj("games")?.entrySet()?.asSequence()
			?.filter { (gameId, _) -> GAME_ID.matches(gameId) }
			?.take(MAX_STAT_GAMES)
			?.forEach { (gameId, value) ->
				val line = value.asObjectOrNull() ?: return@forEach
				games[gameId] = GameStatLine(
					wins = line.count("wins"),
					losses = line.count("losses"),
					draws = line.count("draws"),
					rating = line.int("rating") ?: DEFAULT_RATING,
					streak = line.count("streak"),
					bestStreak = line.count("bestStreak"),
					played = line.int("played")?.coerceAtLeast(0) ?: (line.count("wins") + line.count("losses") + line.count("draws")),
				)
			}
		return PlayerStats(name, games)
	}

	fun parseLeaderboard(json: JsonObject?): Leaderboard? {
		json ?: return null
		val gameId = json.string("gameId")?.takeIf(GAME_ID::matches) ?: return null
		val entries = json.array("entries")?.asSequence()
			?.mapNotNull { element ->
				val entry = element.asObjectOrNull() ?: return@mapNotNull null
				val name = entry.string("name")?.takeIf(PLAYER_NAME::matches) ?: return@mapNotNull null
				LeaderboardEntry(name, entry.int("rating") ?: DEFAULT_RATING, entry.count("wins"), entry.count("losses"), entry.count("draws"))
			}
			?.take(MAX_LEADERBOARD_ENTRIES)
			?.toList()
			.orEmpty()
		return Leaderboard(gameId, entries)
	}

	fun parseError(status: Int, body: JsonObject?): ApiError {
		val code = body?.string("code")?.takeIf(ERROR_CODE::matches)
		val message = sanitizeText(body?.string("error")).ifEmpty {
			when (status) {
				401 -> "Your minigame session expired."
				403 -> "This action is not allowed."
				404 -> "Not found."
				409 -> "That is no longer possible."
				429 -> "Too many requests. Please slow down."
				in 500..599 -> "The minigame server had a problem (HTTP $status)."
				else -> "The minigame server rejected the request (HTTP $status)."
			}
		}
		return ApiError(code, message)
	}

	/** `serverTime` of a response, at the top level or inside its `match`. */
	fun parseServerTime(json: JsonObject): Long? =
		json.long("serverTime")?.takeIf { it > 0L } ?: json.obj("match")?.long("serverTime")?.takeIf { it > 0L }

	/** Strips control characters, collapses whitespace and caps the length of text shown to the player. */
	fun sanitizeText(raw: String?, maxLength: Int = MAX_TEXT_LENGTH): String {
		if (raw.isNullOrEmpty()) return ""
		val clean = raw.map { if (it.isISOControl()) ' ' else it }.joinToString("").replace(WHITESPACE, " ").trim()
		return if (clean.length <= maxLength) clean else clean.take(maxLength - 1).trimEnd() + "…"
	}

	/** Cursors and event ids may be JSON integers or short strings; both are kept as strings. */
	fun cursorOf(element: JsonElement?): String? {
		val primitive = element?.takeIf { it.isJsonPrimitive }?.asJsonPrimitive ?: return null
		return when {
			primitive.isNumber -> integerText(primitive)?.takeIf { !it.startsWith('-') }
			primitive.isString -> primitive.asString.takeIf(CURSOR::matches)
			else -> null
		}
	}

	private fun parseInvites(array: JsonArray?): List<Invite> =
		array?.asSequence()?.mapNotNull { it.asObjectOrNull()?.let(::parseInvite) }?.take(MAX_INVITES)?.toList().orEmpty()

	private fun parseSeat(json: JsonObject): MatchSeat? {
		val name = json.string("name")?.takeIf(PLAYER_NAME::matches) ?: return null
		val id = json.string("id")?.takeIf(PLAYER_ID::matches) ?: ""
		val kind = json.string("kind")?.takeIf(PLAYER_KIND::matches) ?: MatchPlayer.KIND_MINECRAFT
		return MatchSeat(id, name, kind, json.bool("online") ?: true)
	}

	private fun parseResult(json: JsonObject): MatchResult? {
		val winner = json.get("winnerSeat")
		val winnerSeat = if (winner == null || winner.isJsonNull) null else json.seat("winnerSeat") ?: return null
		val draw = json.bool("draw") ?: (winnerSeat == null)
		val reason = json.string("reason")?.takeIf(RESULT_REASON::matches) ?: if (draw) MatchResult.REASON_DRAW else MatchResult.REASON_WIN
		val highlight = json.get("highlight")?.takeUnless { it.isJsonNull }
		// Older backends send no `rated`; their finished matches always counted.
		return MatchResult(if (draw) null else winnerSeat, draw, reason, highlight, rated = json.bool("rated") ?: true)
	}

	/** The backend sends `action: null` for the opponent's hidden actions; those are dropped (nothing to show). */
	private fun parseLastAction(json: JsonObject): LastAction? {
		val seat = json.seat("seat") ?: return null
		val action = json.obj("action") ?: return null
		return LastAction(seat, action, json.string("requestId")?.takeIf(IDENTIFIER::matches))
	}

	/** Options are small flat objects of primitives; anything else is replaced by `{}`. */
	private fun options(element: JsonElement?): JsonObject {
		val json = element?.asObjectOrNull() ?: return JsonObject()
		if (json.size() > MAX_OPTION_ENTRIES) return JsonObject()
		val valid = json.entrySet().all { (key, value) ->
			key.length <= MAX_OPTION_STRING_LENGTH && value.isJsonPrimitive &&
				(!value.asJsonPrimitive.isString || value.asString.length <= MAX_OPTION_STRING_LENGTH)
		}
		return if (valid) json else JsonObject()
	}

	private fun seats(array: JsonArray?): List<Int> =
		array?.mapNotNull { element -> element.asIntOrNull()?.takeIf { it == 0 || it == 1 } }?.distinct()?.sorted().orEmpty()

	private fun integerText(primitive: JsonPrimitive): String? {
		val decimal = runCatching { BigDecimal(primitive.asString) }.getOrNull() ?: return null
		if (decimal.stripTrailingZeros().scale() > 0) return null
		return decimal.toBigInteger().toString().takeIf { it.length <= 19 }
	}

	private fun JsonElement.asObjectOrNull(): JsonObject? = takeIf { it.isJsonObject }?.asJsonObject

	private fun JsonElement.asIntOrNull(): Int? {
		if (!isJsonPrimitive || !asJsonPrimitive.isNumber) return null
		return integerText(asJsonPrimitive)?.toIntOrNull()
	}

	private fun JsonObject.obj(name: String): JsonObject? = get(name)?.asObjectOrNull()

	private fun JsonObject.array(name: String): JsonArray? = get(name)?.takeIf { it.isJsonArray }?.asJsonArray

	private fun JsonObject.string(name: String): String? =
		get(name)?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }?.asString

	private fun JsonObject.bool(name: String): Boolean? =
		get(name)?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isBoolean }?.asBoolean

	private fun JsonObject.long(name: String): Long? {
		val primitive = get(name)?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isNumber }?.asJsonPrimitive ?: return null
		return integerText(primitive)?.toLongOrNull()
	}

	private fun JsonObject.int(name: String): Int? = get(name)?.asIntOrNull()

	private fun JsonObject.seat(name: String): Int? = int(name)?.takeIf { it == 0 || it == 1 }

	private fun JsonObject.count(name: String): Int = int(name)?.coerceAtLeast(0) ?: 0
}
