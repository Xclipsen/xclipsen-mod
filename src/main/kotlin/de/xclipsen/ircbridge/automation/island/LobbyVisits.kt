package de.xclipsen.ircbridge.automation.island

/**
 * The lobbies (servers) of a run's lobby hops: the one the bot is in, and when each one it left was left, so a hop that
 * lands in a lobby visited a few minutes ago hops on ([shouldSkip]). A lobby is forgotten [TTL_MS] after leaving it.
 * Pure bookkeeping; the caller passes the clock.
 */
internal class LobbyVisits {
	/** Server -> wall-clock time it was left (0 while in it). */
	private val visited = LinkedHashMap<String, Long>()

	/** The server of the lobby the bot is in; "" while unknown (on the way, or the tab list has not named it yet). */
	var lobby = ""
		private set

	/** Recently visited lobbies skipped in a row ([reject]); [MAX_REVISIT_REJECTS] of them accept the next one anyway. */
	var revisitRejects = 0
		private set

	/** Remembered lobbies, the current one included. */
	val size: Int
		get() = visited.size

	/** Forgets every lobby; [lobby] is the one the run starts in ("" before a trip). */
	fun reset(lobby: String) {
		visited.clear()
		this.lobby = lobby
		if (lobby.isNotEmpty()) visited[lobby] = 0L
		revisitRejects = 0
	}

	/** A hop leaves the current lobby at [nowMs]; it may be revisited once [TTL_MS] has passed. */
	fun leave(nowMs: Long) {
		if (lobby.isNotEmpty()) visited[lobby] = nowMs
	}

	/** A hop was cancelled before its first warp: the bot is still in its lobby. */
	fun stay() {
		if (lobby.isNotEmpty()) visited[lobby] = 0L
	}

	/**
	 * The tab list names the lobby the bot is in: after an arrival whose server was not named yet, or after a move by
	 * something else, which left the previous lobby at [nowMs].
	 */
	fun adopt(server: String, nowMs: Long) {
		if (lobby.isNotEmpty() && lobby != server) visited[lobby] = nowMs
		lobby = server
		visited[server] = 0L
	}

	/**
	 * Whether a lobby the hop landed in should be skipped: visited recently, unless it is the least recently left of the
	 * remembered ones (its mobs had the longest time to respawn) or [MAX_REVISIT_REJECTS] revisits in a row were already
	 * skipped.
	 */
	fun shouldSkip(server: String, nowMs: Long): Boolean {
		prune(nowMs)
		val leftAt = visited[server] ?: return false
		if (revisitRejects >= MAX_REVISIT_REJECTS) return false
		val oldest = visited.entries.filter { it.value > 0L }.minByOrNull { it.value }
		return !(visited.size >= 2 && oldest?.key == server && leftAt > 0L)
	}

	/** How long ago [server] was left (from its remembered time; 0 counts as the epoch). */
	fun leftAgoMs(server: String, nowMs: Long): Long = nowMs - (visited[server] ?: 0L)

	/** The landing lobby is skipped ([shouldSkip]): the next hop leaves from no known lobby. */
	fun reject() {
		revisitRejects++
	}

	/** Forgets the current lobby without marking it left (a skipped landing is left again at once). */
	fun clearLobby() {
		lobby = ""
	}

	/** Settled in [server] after a hop, a trip or an external move ("" while its name is unknown). */
	fun arrive(server: String) {
		revisitRejects = 0
		if (server.isNotEmpty()) visited[server] = 0L
		lobby = server
	}

	/** The remembered servers for status lines, oldest first, or "none". */
	fun text(): String = visited.keys.joinToString("/").ifEmpty { "none" }

	/** Drops lobbies left more than [TTL_MS] ago. */
	private fun prune(nowMs: Long) {
		visited.entries.removeIf { (_, leftAt) -> leftAt > 0L && nowMs - leftAt > TTL_MS }
	}

	companion object {
		/** A lobby is forgotten (may be revisited) this long after leaving it. */
		const val TTL_MS = 3 * 60_000L
		/** Recently visited lobbies skipped in a row before one is accepted anyway. */
		const val MAX_REVISIT_REJECTS = 3
	}
}
