package de.xclipsen.ircbridge.minigame.client

import com.google.gson.JsonObject

/**
 * Request bodies and queries of the minigame backend v2 (docs/minigames.md, section 4). The backend rejects
 * unknown body keys, so every request is built here and checked against a recorded backend transcript in tests.
 */
object MinigameRequests {
	const val CLIENT_ID = "mod"

	fun session(clientVersion: String): JsonObject = body("client" to CLIENT_ID, "clientVersion" to clientVersion)

	fun events(cursor: String, waitSeconds: Int): Map<String, String> = linkedMapOf("after" to cursor, "wait" to waitSeconds.toString())

	fun disconnect(): JsonObject = JsonObject()

	fun invite(target: String, gameId: String, options: JsonObject?): JsonObject =
		body("target" to target, "gameId" to gameId, "options" to (options?.deepCopy() ?: JsonObject()))

	fun respondToInvite(inviteId: String, accept: Boolean): JsonObject = body("inviteId" to inviteId, "accept" to accept)

	fun cancelInvite(inviteId: String): JsonObject = body("inviteId" to inviteId)

	fun createLobby(gameId: String, options: JsonObject?): JsonObject =
		body("gameId" to gameId, "options" to (options?.deepCopy() ?: JsonObject()))

	/** Join and close both name the lobby by its code. */
	fun lobbyCode(code: String): JsonObject = body("code" to code)

	fun action(matchId: String, requestId: String, expectedRevision: Long, action: JsonObject): JsonObject =
		body("matchId" to matchId, "requestId" to requestId, "expectedRevision" to expectedRevision, "action" to action.deepCopy())

	/** Resign, rematch and close only name the match. */
	fun match(matchId: String): JsonObject = body("matchId" to matchId)

	fun stats(playerName: String?): Map<String, String> = if (playerName != null) mapOf("player" to playerName) else emptyMap()

	fun leaderboard(gameId: String): Map<String, String> = mapOf("gameId" to gameId)

	private fun body(vararg entries: Pair<String, Any>): JsonObject = JsonObject().apply {
		for ((key, value) in entries) {
			when (value) {
				is String -> addProperty(key, value)
				is Boolean -> addProperty(key, value)
				is Number -> addProperty(key, value)
				is JsonObject -> add(key, value)
				else -> error("Unsupported request value for $key")
			}
		}
	}
}
