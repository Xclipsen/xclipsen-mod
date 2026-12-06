package de.xclipsen.ircbridge.minigame.client

import com.google.gson.Gson
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import org.slf4j.Logger
import java.io.IOException
import java.io.InputStream
import java.net.URI
import java.net.URLEncoder
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.net.http.HttpTimeoutException
import java.nio.charset.StandardCharsets
import java.time.Duration
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.Executor
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/**
 * HTTP client of the minigame backend v2. One daemon thread long-polls `/events`; every other request runs on a
 * bounded single-thread executor. Nothing here blocks the caller: results and events are handed to
 * [callbackExecutor] (the client thread) and dropped when the connection [generation] changed meanwhile, e.g.
 * after a logout, account switch or config change. A 401 creates a new session transparently.
 */
class MinigameNetwork(
	private val logger: Logger,
	private val callbackExecutor: Executor,
	private val listener: Listener,
	val clock: ServerClock = ServerClock(),
	private val timing: Timing = Timing(),
	private val httpClient: HttpClient = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build(),
) {
	/** [baseUrl] already includes [MinigameProtocol.API_PATH]; [credential] is the mod credential of the active account. */
	data class Endpoint(val baseUrl: String, val credential: String, val clientVersion: String) {
		override fun toString(): String = "Endpoint(baseUrl=$baseUrl, clientVersion=$clientVersion)"
	}

	data class Timing(
		val longPollWaitSeconds: Int = 25,
		val longPollTimeoutMillis: Long = 35_000L,
		val requestTimeoutMillis: Long = 10_000L,
		val disconnectTimeoutMillis: Long = 3_000L,
		val backoff: () -> ReconnectBackoff = { ReconnectBackoff() },
	)

	enum class State { STOPPED, CONNECTING, ONLINE, OFFLINE, REJECTED }

	/** Called on the client thread, only for the current connection generation. */
	interface Listener {
		/** [retryAtMillis] is set while OFFLINE and a retry is scheduled. */
		fun onStateChanged(state: State, detail: String?, retryAtMillis: Long?)

		/** A new session; its snapshot replaces all online state. */
		fun onSession(session: SessionInfo)

		/** The cursor fell out of the backend's retention: the snapshot replaces all online state. */
		fun onResync(snapshot: ServerSnapshot)

		fun onEvents(events: List<EventEnvelope>)
	}

	private class ActiveSession(val token: String, val player: PlayerRef, val generation: Long, @Volatile var cursor: String)

	private sealed interface SessionResult {
		class Ready(val session: ActiveSession) : SessionResult
		class Rejected(val message: String) : SessionResult
		class Failed(val message: String) : SessionResult
		data object Stale : SessionResult
	}

	private class HttpOutcome(val status: Int, val body: JsonObject?, val receivedAt: Long, val transportError: String?) {
		val ok: Boolean get() = transportError == null && status in 200..299 && body != null
	}

	private val generation = AtomicLong()
	private val sessionLock = Any()
	private val wakeLock = ReentrantLock()
	private val wakeSignal = wakeLock.newCondition()
	private val requestExecutor = ThreadPoolExecutor(
		1,
		1,
		0L,
		TimeUnit.MILLISECONDS,
		ArrayBlockingQueue(MAX_QUEUED_REQUESTS),
		{ runnable -> Thread(runnable, "xclipsen-minigame-net").apply { isDaemon = true } },
		ThreadPoolExecutor.AbortPolicy(),
	)

	@Volatile private var endpoint: Endpoint? = null
	@Volatile private var session: ActiveSession? = null
	@Volatile private var shutDown = false
	private var pollThread: Thread? = null
	@Volatile private var published: Triple<State, String?, Long?> = Triple(State.STOPPED, null, null)
	@Volatile private var lastFailure: String? = null
	@Volatile private var failures = 0

	val state: State get() = published.first

	/** (Re)starts the connection when [next] differs from the current endpoint; null stops it. */
	@Synchronized
	fun configure(next: Endpoint?) {
		if (shutDown || next == endpoint) return
		restart(next)
	}

	/** Retries immediately: wakes a waiting backoff, or restarts after the credential was rejected. */
	@Synchronized
	fun reconnectNow() {
		val current = endpoint ?: return
		if (shutDown) return
		if (pollThread?.isAlive != true) {
			restart(current)
			return
		}
		wakeLock.withLock { wakeSignal.signalAll() }
	}

	/** Stops polling, says goodbye to the backend in the background and releases the threads. Non-blocking. */
	fun shutdown() {
		val farewell: Pair<Endpoint, String>?
		synchronized(this) {
			if (shutDown) return
			shutDown = true
			farewell = stopLocked()
		}
		requestExecutor.queue.clear()
		farewell?.let { (target, token) -> sendDisconnect(target, token) }
		requestExecutor.shutdown()
	}

	fun get(path: String, query: Map<String, String> = emptyMap(), callback: (CallResult<JsonObject>) -> Unit) =
		enqueue("GET", path, query, null, callback)

	fun post(path: String, body: JsonObject, callback: (CallResult<JsonObject>) -> Unit) =
		enqueue("POST", path, emptyMap(), body, callback)

	fun currentPlayer(): PlayerRef? = session?.takeIf { it.generation == generation.get() }?.player

	fun diagnostics(): String {
		val active = session?.takeIf { it.generation == generation.get() }
		return "net=${published.first}, session=${if (active != null) "yes" else "no"}, cursor=${active?.cursor ?: "-"}, " +
			"failures=$failures, offset=${clock.offsetMillis()}ms, queued=${requestExecutor.queue.size}, lastError=${lastFailure ?: "-"}"
	}

	private fun restart(next: Endpoint?) {
		val farewell = stopLocked()
		farewell?.let { (target, token) -> sendDisconnect(target, token) }
		endpoint = next
		val currentGeneration = generation.get()
		if (next == null) {
			publishState(currentGeneration, State.STOPPED, null, null)
			return
		}
		publishState(currentGeneration, State.CONNECTING, null, null)
		pollThread = Thread({ pollLoop(currentGeneration, next) }, POLL_THREAD_NAME).apply {
			isDaemon = true
			start()
		}
	}

	/** Invalidates the generation and returns the endpoint and token of a session that should be closed. */
	private fun stopLocked(): Pair<Endpoint, String>? {
		generation.incrementAndGet()
		val previousEndpoint = endpoint
		val previousSession = session
		session = null
		endpoint = null
		failures = 0
		pollThread?.interrupt()
		pollThread = null
		return if (previousEndpoint != null && previousSession != null) previousEndpoint to previousSession.token else null
	}

	private fun isCurrent(generationValue: Long): Boolean = !shutDown && generation.get() == generationValue

	// ── Long poll ────────────────────────────────────────────────────────────

	private fun pollLoop(loopGeneration: Long, target: Endpoint) {
		val backoff = timing.backoff()
		var unauthorizedInRow = 0
		// The session whose /events already answered since the last failure. Until then the backend may hold an
		// empty poll for the whole wait, so the first poll after a new session or a failure asks with wait=0 and
		// confirms the connection at once.
		var confirmed: ActiveSession? = null
		while (isCurrent(loopGeneration)) {
			val active = when (val result = ensureSession(loopGeneration, target)) {
				is SessionResult.Ready -> result.session
				is SessionResult.Rejected -> {
					publishState(loopGeneration, State.REJECTED, result.message, null)
					return
				}
				is SessionResult.Failed -> {
					confirmed = null
					if (!waitBeforeRetry(loopGeneration, backoff, result.message)) return
					continue
				}
				SessionResult.Stale -> return
			}
			val response = execute(
				target,
				"GET",
				"/events",
				MinigameRequests.events(active.cursor, pollWaitSeconds(active === confirmed)),
				null,
				active.token,
				timing.longPollTimeoutMillis,
			)
			if (!isCurrent(loopGeneration)) return
			if (response.status == 401) {
				confirmed = null
				invalidateSession(active)
				unauthorizedInRow++
				// A session that is rejected right after creation points to a backend problem: slow down.
				if (unauthorizedInRow >= 3 && !waitBeforeRetry(loopGeneration, backoff, "The minigame session keeps expiring.")) return
				continue
			}
			val batch = if (response.ok) MinigameProtocol.parseEvents(response.body) else null
			if (batch == null) {
				confirmed = null
				val message = response.transportError ?: if (response.ok) MinigameProtocol.INVALID_RESPONSE else MinigameProtocol.parseError(response.status, response.body).message
				if (!waitBeforeRetry(loopGeneration, backoff, message)) return
				continue
			}
			unauthorizedInRow = 0
			backoff.reset()
			failures = 0
			confirmed = active
			batch.serverTime?.let { clock.recordArrival(it, response.receivedAt) }
			publishState(loopGeneration, State.ONLINE, null, null)
			if (session !== active) continue
			active.cursor = batch.cursor
			if (batch.resync && batch.snapshot != null) dispatch(loopGeneration) { listener.onResync(batch.snapshot) }
			if (batch.events.isNotEmpty()) dispatch(loopGeneration) { listener.onEvents(batch.events) }
		}
	}

	/** A full long poll once the session is confirmed; a quick one (0 s) to confirm a new or recovered connection. */
	private fun pollWaitSeconds(confirmed: Boolean): Int = if (confirmed) timing.longPollWaitSeconds else 0

	/** Publishes OFFLINE with the retry time and sleeps; returns false when the loop should end. */
	private fun waitBeforeRetry(loopGeneration: Long, backoff: ReconnectBackoff, message: String): Boolean {
		val delay = backoff.nextDelayMillis()
		failures = backoff.failures
		lastFailure = message
		publishState(loopGeneration, State.OFFLINE, message, System.currentTimeMillis() + delay)
		try {
			wakeLock.withLock { wakeSignal.await(delay, TimeUnit.MILLISECONDS) }
		} catch (_: InterruptedException) {
			return false
		}
		return isCurrent(loopGeneration)
	}

	// ── Sessions ─────────────────────────────────────────────────────────────

	private fun ensureSession(requestGeneration: Long, target: Endpoint): SessionResult {
		// Only the two network threads take this lock, so holding it during the request never blocks the client.
		synchronized(sessionLock) {
			if (!isCurrent(requestGeneration)) return SessionResult.Stale
			session?.takeIf { it.generation == requestGeneration }?.let { return SessionResult.Ready(it) }
			val sentAt = System.currentTimeMillis()
			val response = execute(target, "POST", "/session", emptyMap(), MinigameRequests.session(target.clientVersion), target.credential, timing.requestTimeoutMillis)
			val info = if (response.ok) MinigameProtocol.parseSession(response.body) else null
			if (!isCurrent(requestGeneration)) {
				info?.let { sendDisconnect(target, it.token) }
				return SessionResult.Stale
			}
			return when {
				response.transportError != null -> SessionResult.Failed(response.transportError)
				isCredentialRejection(response) -> SessionResult.Rejected(CREDENTIAL_REJECTED)
				// Anything else (a proxy's 401 or 403 page, a maintenance page, 5xx) is temporary: back off and retry.
				!response.ok -> SessionResult.Failed(MinigameProtocol.parseError(response.status, response.body).message)
				info == null -> SessionResult.Failed(MinigameProtocol.INVALID_RESPONSE)
				else -> {
					info.snapshot?.serverTime?.let { clock.recordExchange(it, sentAt, response.receivedAt) }
					val active = ActiveSession(info.token, info.player, requestGeneration, info.cursor)
					if (!install(active)) {
						sendDisconnect(target, info.token)
						return SessionResult.Stale
					}
					dispatch(requestGeneration) { listener.onSession(info) }
					SessionResult.Ready(active)
				}
			}
		}
	}

	/**
	 * Makes [active] the session unless its generation was stopped meanwhile. Under the same lock as [stopLocked]:
	 * a stop (e.g. going away) between the check above and this point would otherwise leave a live session nobody
	 * says goodbye to, so the player would still look online (and invitable) until the backend's presence timeout.
	 */
	private fun install(active: ActiveSession): Boolean = synchronized(this) {
		if (!isCurrent(active.generation)) return false
		session = active
		true
	}

	/** Only the backend's own answer to a bad credential (401 `unauthorized`, docs section 4.1) stops reconnecting. */
	private fun isCredentialRejection(response: HttpOutcome): Boolean =
		response.status == 401 && MinigameProtocol.parseError(response.status, response.body).code == CREDENTIAL_REJECTED_CODE

	private fun invalidateSession(expired: ActiveSession) {
		synchronized(sessionLock) {
			if (session === expired) session = null
		}
	}

	// ── Requests ─────────────────────────────────────────────────────────────

	private fun enqueue(method: String, path: String, query: Map<String, String>, body: JsonObject?, callback: (CallResult<JsonObject>) -> Unit) {
		val requestGeneration = generation.get()
		val target = endpoint
		if (target == null || shutDown) {
			deliver(requestGeneration, callback, CallResult.Failure(NOT_CONNECTED))
			return
		}
		val payload = body?.deepCopy()
		try {
			requestExecutor.execute {
				val result = if (isCurrent(requestGeneration)) perform(requestGeneration, target, method, path, query, payload) else CallResult.Failure(CONNECTION_CHANGED)
				deliver(requestGeneration, callback, result)
			}
		} catch (_: RejectedExecutionException) {
			deliver(requestGeneration, callback, CallResult.Failure("Too many pending minigame requests. Try again in a moment.", retryable = true))
		}
	}

	private fun perform(
		requestGeneration: Long,
		target: Endpoint,
		method: String,
		path: String,
		query: Map<String, String>,
		body: JsonObject?,
	): CallResult<JsonObject> {
		repeat(2) { attempt ->
			val active = when (val result = ensureSession(requestGeneration, target)) {
				is SessionResult.Ready -> result.session
				is SessionResult.Rejected -> return CallResult.Failure(result.message, status = 401)
				is SessionResult.Failed -> return CallResult.Failure(result.message, retryable = true)
				SessionResult.Stale -> return CallResult.Failure(CONNECTION_CHANGED)
			}
			val sentAt = System.currentTimeMillis()
			val response = execute(target, method, path, query, body, active.token, timing.requestTimeoutMillis)
			if (response.status == 401 && attempt == 0) {
				invalidateSession(active)
				return@repeat
			}
			// The backend answered while the poll loop still waits out a backoff: let it confirm the connection now.
			if (response.ok && published.first == State.OFFLINE) wakeLock.withLock { wakeSignal.signalAll() }
			response.body?.let { json -> MinigameProtocol.parseServerTime(json)?.let { clock.recordExchange(it, sentAt, response.receivedAt) } }
			return toCallResult(response)
		}
		return CallResult.Failure("Your minigame session expired.", status = 401)
	}

	private fun toCallResult(response: HttpOutcome): CallResult<JsonObject> {
		response.transportError?.let { return CallResult.Failure(it, retryable = true) }
		if (response.ok) return CallResult.Success(response.body!!)
		if (response.status in 200..299) return CallResult.Failure(MinigameProtocol.INVALID_RESPONSE)
		val error = MinigameProtocol.parseError(response.status, response.body)
		return CallResult.Failure(error.message, error.code, response.status, response.body, retryable = response.status >= 500)
	}

	private fun sendDisconnect(target: Endpoint, token: String) {
		try {
			requestExecutor.execute {
				execute(target, "POST", "/disconnect", emptyMap(), MinigameRequests.disconnect(), token, timing.disconnectTimeoutMillis)
			}
		} catch (_: RejectedExecutionException) {
			// Best effort: the backend also notices the missing long poll.
		}
	}

	private fun <T> deliver(requestGeneration: Long, callback: (CallResult<T>) -> Unit, result: CallResult<T>) {
		try {
			callbackExecutor.execute {
				val effective = if (generation.get() == requestGeneration) result else CallResult.Failure(CONNECTION_CHANGED)
				try {
					callback(effective)
				} catch (exception: RuntimeException) {
					logger.error("Minigame request callback failed", exception)
				}
			}
		} catch (_: RejectedExecutionException) {
			// The client is shutting down.
		}
	}

	private fun dispatch(eventGeneration: Long, action: () -> Unit) {
		try {
			callbackExecutor.execute {
				if (!isCurrent(eventGeneration)) return@execute
				try {
					action()
				} catch (exception: RuntimeException) {
					logger.error("Minigame network callback failed", exception)
				}
			}
		} catch (_: RejectedExecutionException) {
			// The client is shutting down.
		}
	}

	private fun publishState(stateGeneration: Long, state: State, detail: String?, retryAtMillis: Long?) {
		synchronized(this) {
			if (generation.get() != stateGeneration) return
			val next = Triple(state, detail, retryAtMillis)
			if (published == next) return
			published = next
		}
		dispatch(stateGeneration) { listener.onStateChanged(state, detail, retryAtMillis) }
	}

	// ── HTTP ─────────────────────────────────────────────────────────────────

	private fun execute(
		target: Endpoint,
		method: String,
		path: String,
		query: Map<String, String>,
		body: JsonObject?,
		bearer: String,
		timeoutMillis: Long,
	): HttpOutcome {
		val request = try {
			HttpRequest.newBuilder(URI.create(target.baseUrl + path + encodeQuery(query)))
				.timeout(Duration.ofMillis(timeoutMillis))
				.header("Accept", "application/json")
				.header("Authorization", "Bearer $bearer")
				.apply {
					if (method == "POST") {
						header("Content-Type", "application/json")
						POST(HttpRequest.BodyPublishers.ofString(GSON.toJson(body ?: JsonObject())))
					} else {
						GET()
					}
				}
				.build()
		} catch (_: IllegalArgumentException) {
			return HttpOutcome(-1, null, System.currentTimeMillis(), "The minigame server address is invalid.")
		}
		return try {
			val response = httpClient.send(request, HttpResponse.BodyHandlers.ofInputStream())
			val text = response.body().use(::readLimited)
			val receivedAt = System.currentTimeMillis()
			if (text == null) return HttpOutcome(response.statusCode(), null, receivedAt, "The minigame server sent too much data.")
			val json = runCatching { JsonParser.parseString(text) }.getOrNull()?.takeIf { it.isJsonObject }?.asJsonObject
			HttpOutcome(response.statusCode(), json, receivedAt, null)
		} catch (_: InterruptedException) {
			Thread.currentThread().interrupt()
			HttpOutcome(-1, null, System.currentTimeMillis(), "The request was interrupted.")
		} catch (_: HttpTimeoutException) {
			HttpOutcome(-1, null, System.currentTimeMillis(), "The minigame server did not answer in time.")
		} catch (exception: IOException) {
			logger.debug("Minigame request {} {} failed", method, path, exception)
			HttpOutcome(-1, null, System.currentTimeMillis(), UNREACHABLE)
		}
	}

	private fun encodeQuery(query: Map<String, String>): String {
		if (query.isEmpty()) return ""
		return query.entries.joinToString("&", prefix = "?") { (key, value) ->
			URLEncoder.encode(key, StandardCharsets.UTF_8) + "=" + URLEncoder.encode(value, StandardCharsets.UTF_8)
		}
	}

	/** Reads at most [MAX_RESPONSE_BYTES]; null when the body is larger. */
	private fun readLimited(stream: InputStream): String? {
		val bytes = stream.readNBytes(MAX_RESPONSE_BYTES + 1)
		if (bytes.size > MAX_RESPONSE_BYTES) return null
		return String(bytes, StandardCharsets.UTF_8)
	}

	companion object {
		const val POLL_THREAD_NAME = "xclipsen-minigame-poll"
		const val NOT_CONNECTED = "Online play is not connected."
		const val CONNECTION_CHANGED = "The minigame connection changed. Try again."
		const val UNREACHABLE = "The minigame server is unreachable."
		const val CREDENTIAL_REJECTED = "Your account link is no longer valid. Use /xclipsen link to link again."
		private const val CREDENTIAL_REJECTED_CODE = "unauthorized"
		private const val MAX_QUEUED_REQUESTS = 16
		private const val MAX_RESPONSE_BYTES = 2 * 1024 * 1024
		private val GSON = Gson()
	}
}
