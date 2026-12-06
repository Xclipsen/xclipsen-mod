package de.xclipsen.ircbridge.minigame.client

import com.google.gson.JsonObject
import de.xclipsen.ircbridge.minigame.core.CanonicalJson
import de.xclipsen.ircbridge.minigame.core.GameErrors

/**
 * A match on the backend, which is the only authority. A submitted action stays pending (drawn as a ghost) until
 * the backend confirms it or rejects it; a rejection rolls back and shows the reason. Server updates are applied
 * only when their revision is not older than the current one. After a rematch the same handle shows the next
 * round. All methods must be called on the client thread.
 */
class OnlineMatch(
	initial: MatchData,
	private val transport: Transport,
	private val clock: ServerClock,
	private val listener: Listener,
	private val now: () -> Long = System::currentTimeMillis,
	private val newRequestId: () -> String = MinigameProtocol::newRequestId,
) : MatchHandle {
	/** Backend calls; callbacks arrive on the client thread. */
	interface Transport {
		fun sendAction(matchId: String, requestId: String, expectedRevision: Long, action: JsonObject, callback: (CallResult<MatchData>) -> Unit)

		fun resign(matchId: String, callback: (CallResult<MatchData>) -> Unit)

		fun rematch(matchId: String, callback: (CallResult<MatchData>) -> Unit)

		fun close(matchId: String, callback: (CallResult<Unit>) -> Unit)
	}

	interface Listener {
		fun onChanged(match: OnlineMatch, previous: MatchSnapshot, current: MatchSnapshot)

		fun onClosed(match: OnlineMatch) {}
	}

	private data class PendingAction(
		val matchId: String,
		val requestId: String,
		val expectedRevision: Long,
		val action: JsonObject,
		val attempt: Int,
	)

	private var data = initial
	private var pending: PendingAction? = null
	private var notice: MatchNotice? = null
	private var opponentLeft = false
	/** The backend dropped the finished match (10-min retention), so a rematch is no longer possible. */
	private var expired = false
	private val onlineOverride = arrayOfNulls<Boolean>(2)
	private var reconnectDeadline: Long? = null
	/** The match whose rematch vote is on its way; a second click must not send another one. */
	private var rematchInFlightFor: String? = null

	var closed: Boolean = false
		private set

	override var snapshot: MatchSnapshot = buildSnapshot()
		private set

	val matchId: String get() = data.matchId
	val current: MatchData get() = data
	val hasPendingAction: Boolean get() = pending != null

	override fun submit(action: JsonObject) {
		if (closed) return
		val problem = when {
			data.status != MatchStatus.ACTIVE -> GameErrors.describe(GameErrors.GAME_OVER)
			pending != null -> "Waiting for the server to confirm your last move."
			data.yourSeat !in data.actors -> GameErrors.describe(GameErrors.NOT_YOUR_TURN)
			!isReasonableAction(action) -> GameErrors.describe(GameErrors.INVALID_ACTION)
			else -> null
		}
		if (problem != null) {
			setNotice(problem)
			return
		}
		val next = PendingAction(data.matchId, newRequestId(), data.revision, action.deepCopy(), attempt = 1)
		pending = next
		notice = null
		publish()
		send(next)
	}

	override fun resign() = resign {}

	/** Resigns the running match; [onResult] gets the backend's answer, or a failure at once when nothing was sent. */
	fun resign(onResult: (CallResult<Unit>) -> Unit) {
		if (closed || data.status != MatchStatus.ACTIVE) {
			onResult(CallResult.Failure("The match is no longer running."))
			return
		}
		val resignedOn = data.matchId
		transport.resign(resignedOn) { result ->
			when (result) {
				is CallResult.Success -> accept(result.value)
				// A late failure for a match this handle has already left behind is no news for the current one.
				is CallResult.Failure -> if (data.matchId == resignedOn) setNotice(result.message)
			}
			onResult(result.map { })
		}
	}

	override fun rematch() {
		if (closed) return
		when {
			data.status == MatchStatus.ACTIVE -> setNotice("The match is still running.")
			expired -> setNotice("This match expired, so a rematch is not possible.")
			opponentLeft -> setNotice("Your opponent left, so a rematch is not possible.")
			data.yourSeat in data.rematchVotes -> Unit
			rematchInFlightFor == data.matchId -> Unit
			else -> {
				val votedOn = data.matchId
				rematchInFlightFor = votedOn
				transport.rematch(votedOn) { result ->
					if (rematchInFlightFor == votedOn) rematchInFlightFor = null
					when (result) {
						// The second vote answers with the new match already.
						is CallResult.Success -> if (result.value.matchId != votedOn) startNextRound(votedOn, result.value) else accept(result.value)
						// Once the handle shows the next round, a failure about the old match must not be shown there.
						is CallResult.Failure -> if (data.matchId == votedOn) {
							// 404: the backend already dropped the finished match (its `match.closed` expiry notice was missed).
							if (result.status == 404) markExpired()
							setNotice(result.message)
						}
					}
				}
			}
		}
	}

	override fun close() {
		if (closed) return
		closed = true
		val id = data.matchId
		// The backend resigns an active match on close.
		if (data.status != MatchStatus.CANCELLED) transport.close(id) {}
		listener.onClosed(this)
	}

	/** Applies an authoritative match; returns false when it belongs to another match or is older. */
	fun accept(match: MatchData): Boolean {
		if (closed || match.matchId != data.matchId || match.revision < data.revision) return false
		// A match cancelled by an engine failure comes without a view: keep showing the last board.
		data = if (match.state.size() == 0 && match.status != MatchStatus.ACTIVE) match.copy(state = data.state) else match
		onlineOverride.fill(null)
		if (match.status != MatchStatus.ACTIVE) reconnectDeadline = null
		if (1 - match.yourSeat in match.closedSeats) opponentLeft = true
		pending?.let { action ->
			val confirmed = match.lastAction?.requestId == action.requestId
			// Once the turn moved on without us among the actors, the pending action was applied (or the match ended).
			val superseded = match.status != MatchStatus.ACTIVE || (match.revision > action.expectedRevision && match.yourSeat !in match.actors)
			if (confirmed || superseded) pending = null
		}
		publish()
		return true
	}

	/** `rematch.started`: the same handle continues with the new match. */
	fun startNextRound(previousMatchId: String, match: MatchData): Boolean {
		if (closed || previousMatchId != data.matchId || match.matchId == data.matchId) return false
		data = match
		pending = null
		notice = null
		opponentLeft = false
		expired = false
		onlineOverride.fill(null)
		reconnectDeadline = null
		publish()
		return true
	}

	/** `action.rejected`: rolls back the pending action when it matches [requestId]. */
	fun rejectAction(requestId: String, message: String, match: MatchData?) {
		if (closed) return
		val action = pending
		if (action != null && action.requestId == requestId) {
			pending = null
			notice = MatchNotice(message, true, now())
		}
		if (match == null || !accept(match)) publish()
	}

	/** `presence.changed`; [reconnectDeadlineServer] is the server time at which an absent seat forfeits. */
	fun presenceChanged(seat: Int, online: Boolean, reconnectDeadlineServer: Long?) {
		if (closed || seat !in 0..1) return
		onlineOverride[seat] = online
		if (seat != data.yourSeat) reconnectDeadline = if (online) null else reconnectDeadlineServer
		publish()
	}

	/**
	 * `match.closed` by [seat]: the opponent left the finished match. With [expired] the backend dropped the match
	 * after its retention instead (then [seat] is the other seat); either way a rematch is no longer possible.
	 */
	fun closedBy(seat: Int, expired: Boolean = false) {
		if (closed || seat == data.yourSeat) return
		if (expired) markExpired() else opponentLeft = true
		publish()
	}

	private fun markExpired() {
		if (data.status == MatchStatus.ACTIVE) return
		expired = true
		opponentLeft = true
	}

	/** The backend no longer knows this match (e.g. it restarted). */
	fun markCancelled(message: String) {
		if (closed || data.status != MatchStatus.ACTIVE) return
		data = data.copy(status = MatchStatus.CANCELLED, actors = emptyList())
		pending = null
		notice = MatchNotice(message, true, now())
		publish()
	}

	private fun send(action: PendingAction) {
		transport.sendAction(action.matchId, action.requestId, action.expectedRevision, action.action) { result -> onActionResult(action, result) }
	}

	private fun onActionResult(action: PendingAction, result: CallResult<MatchData>) {
		if (closed) return
		if (pending !== action) {
			if (result is CallResult.Success) accept(result.value)
			return
		}
		when (result) {
			is CallResult.Success -> {
				pending = null
				notice = null
				if (!accept(result.value)) publish()
			}
			is CallResult.Failure -> {
				if (result.retryable && action.attempt < MAX_ACTION_ATTEMPTS) {
					// Same request id: the backend answers a repeated request idempotently.
					val retry = action.copy(attempt = action.attempt + 1)
					pending = retry
					send(retry)
					return
				}
				pending = null
				notice = MatchNotice(result.message, true, now())
				val match = result.body?.get("match")?.takeIf { it.isJsonObject }?.asJsonObject?.let(MinigameProtocol::parseMatch)
				if (match == null || !accept(match)) publish()
			}
		}
	}

	private fun setNotice(message: String) {
		if (closed) return
		notice = MatchNotice(message, true, now())
		publish()
	}

	private fun publish() {
		val previous = snapshot
		snapshot = buildSnapshot()
		listener.onChanged(this, previous, snapshot)
	}

	private fun buildSnapshot(): MatchSnapshot {
		val active = data.status == MatchStatus.ACTIVE
		val actors = if (active) data.actors else emptyList()
		return MatchSnapshot(
			gameId = data.gameId,
			mode = MatchMode.ONLINE,
			revision = data.revision,
			status = data.status,
			mySeat = data.yourSeat,
			players = data.players.mapIndexed { seat, player -> MatchPlayer(player.name, player.kind, onlineOverride[seat] ?: player.online) },
			view = data.state.deepCopy(),
			actors = actors,
			canAct = active && data.yourSeat in actors && pending == null,
			pendingAction = pending?.action?.deepCopy(),
			result = data.result,
			turnDeadlineMillis = data.turnDeadline?.takeIf { active }?.let(clock::toLocal),
			lastAction = data.lastAction?.action?.deepCopy(),
			lastActionSeat = data.lastAction?.seat,
			round = data.round,
			rematchVotes = data.rematchVotes,
			difficulty = null,
			opponentLeft = opponentLeft,
			rematchExpired = expired,
			matchId = data.matchId,
			options = data.options.deepCopy(),
			notice = notice,
			reconnectDeadlineMillis = reconnectDeadline?.takeIf { active }?.let(clock::toLocal),
			turnDurationMillis = data.turnMs?.takeIf { active && data.turnDeadline != null },
		)
	}

	private fun isReasonableAction(action: JsonObject): Boolean =
		runCatching { CanonicalJson.stringify(action).length <= MAX_ACTION_LENGTH }.getOrDefault(false)

	companion object {
		const val MAX_ACTION_ATTEMPTS = 3
		private const val MAX_ACTION_LENGTH = 4_096
	}
}
