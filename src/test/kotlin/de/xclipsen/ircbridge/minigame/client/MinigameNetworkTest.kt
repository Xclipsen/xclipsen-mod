package de.xclipsen.ircbridge.minigame.client

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import org.slf4j.LoggerFactory
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.nio.charset.StandardCharsets
import java.util.Collections
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executor
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlin.test.fail

/** Runs [MinigameNetwork] against a local HTTP server that speaks the backend v2 contract. */
class MinigameNetworkTest {
	private class Recorder : MinigameNetwork.Listener {
		val states = CopyOnWriteArrayList<Pair<MinigameNetwork.State, String?>>()
		val sessions = CopyOnWriteArrayList<SessionInfo>()
		val events = CopyOnWriteArrayList<EventEnvelope>()
		val callbackThreads = Collections.synchronizedSet(mutableSetOf<String>())

		override fun onStateChanged(state: MinigameNetwork.State, detail: String?, retryAtMillis: Long?) {
			callbackThreads += Thread.currentThread().name
			states += state to detail
		}

		override fun onSession(session: SessionInfo) {
			sessions += session
		}

		override fun onResync(snapshot: ServerSnapshot) {}

		override fun onEvents(events: List<EventEnvelope>) {
			this.events += events
		}
	}

	private class Request(val method: String, val path: String, val rawQuery: String?, val authorization: String?, val body: String)

	private lateinit var server: HttpServer
	private lateinit var serverThreads: ExecutorService
	private val requests = CopyOnWriteArrayList<Request>()
	private val sessionCount = AtomicInteger()
	private val pollCount = AtomicInteger()
	@Volatile private var sessionStatus = 200
	@Volatile private var statsRejectsFirstToken = false
	private val recorder = Recorder()
	private val callbacks = LinkedBlockingQueue<Runnable>()
	/** Stands in for the client thread: callbacks run when the test drains them. */
	private val clientThread = Executor { callbacks.add(it) }
	private var network: MinigameNetwork? = null

	@BeforeTest
	fun startServer() {
		serverThreads = Executors.newCachedThreadPool()
		server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
		server.executor = serverThreads
		server.createContext(BASE) { exchange -> handle(exchange) }
		server.start()
	}

	@AfterTest
	fun stopServer() {
		network?.shutdown()
		server.stop(0)
		serverThreads.shutdownNow()
	}

	private fun handle(exchange: HttpExchange) {
		val path = exchange.requestURI.path.removePrefix(BASE)
		val body = exchange.requestBody.readAllBytes().toString(StandardCharsets.UTF_8)
		val authorization = exchange.requestHeaders.getFirst("Authorization")
		requests += Request(exchange.requestMethod, path, exchange.requestURI.rawQuery, authorization, body)
		when (path) {
			"/session" -> {
				val number = sessionCount.incrementAndGet()
				if (sessionStatus != 200) {
					respond(exchange, sessionStatus, """{"code":"unauthorized","error":"A linked Xclipsen account is required."}""")
					return
				}
				respond(
					exchange,
					200,
					"""{"sessionToken":"${token(number)}","player":{"id":"$PLAYER_ID","name":"Steve","kind":"minecraft","acceptInvites":true},"cursor":0,
					   "snapshot":{"player":{"id":"$PLAYER_ID","name":"Steve","kind":"minecraft"},"match":null,"invites":{"incoming":[],"outgoing":[]},"lobby":null,"serverTime":$SERVER_TIME}}""",
				)
			}
			"/events" -> {
				val after = exchange.requestURI.rawQuery.substringAfter("after=").substringBefore('&')
				if (pollCount.incrementAndGet() == 1) {
					respond(
						exchange,
						200,
						"""{"cursor":1,"serverTime":$SERVER_TIME,"events":[{"id":1,"type":"lobby.updated","data":{"lobby":{"code":"K7QF2M","gameId":"connectfour","options":{},"status":"CLOSED"}},"at":1}]}""",
					)
				} else {
					Thread.sleep(100)
					respond(exchange, 200, """{"cursor":$after,"serverTime":$SERVER_TIME,"events":[]}""")
				}
			}
			"/stats" -> {
				if (statsRejectsFirstToken && authorization == "Bearer ${token(1)}") {
					respond(exchange, 401, """{"code":"invalid_session","error":"Your minigame session expired. Reconnect to continue."}""")
				} else {
					respond(exchange, 200, """{"player":{"id":"$PLAYER_ID","name":"Steve"},"games":{},"serverTime":$SERVER_TIME}""")
				}
			}
			"/invites" -> respond(exchange, 409, """{"code":"target_offline","error":"Alex is not online."}""")
			"/lobbies" -> respond(exchange, 503, "Service Unavailable")
			else -> respond(exchange, 200, """{"ok":true}""")
		}
	}

	private fun respond(exchange: HttpExchange, status: Int, body: String) {
		val bytes = body.trimIndent().toByteArray(StandardCharsets.UTF_8)
		exchange.responseHeaders.add("Content-Type", "application/json")
		exchange.sendResponseHeaders(status, bytes.size.toLong())
		exchange.responseBody.use { it.write(bytes) }
	}

	private fun connect(baseUrl: String = "http://127.0.0.1:${server.address.port}$BASE"): MinigameNetwork {
		val created = MinigameNetwork(
			LoggerFactory.getLogger("minigame-network-test"),
			clientThread,
			recorder,
			timing = MinigameNetwork.Timing(
				longPollWaitSeconds = 1,
				longPollTimeoutMillis = 5_000L,
				requestTimeoutMillis = 5_000L,
				disconnectTimeoutMillis = 1_000L,
				backoff = { ReconnectBackoff(initialMillis = 50L, maxMillis = 200L, jitter = 0.0) },
			),
		)
		network = created
		created.configure(MinigameNetwork.Endpoint(baseUrl, CREDENTIAL, "1.1.0"))
		return created
	}

	/** Drains client-thread callbacks until [condition] holds. */
	private fun awaitOnClient(description: String, condition: () -> Boolean) {
		val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
		while (System.nanoTime() < deadline) {
			callbacks.poll(20, TimeUnit.MILLISECONDS)?.run()
			if (condition()) return
		}
		fail("Timed out waiting for $description")
	}

	private fun <T> call(start: ((CallResult<T>) -> Unit) -> Unit): CallResult<T> {
		var result: CallResult<T>? = null
		start { result = it }
		awaitOnClient("the request callback") { result != null }
		return result!!
	}

	@Test
	fun opensASessionWithTheCredentialAndDeliversEvents() {
		val net = connect()
		awaitOnClient("the first event") { recorder.events.isNotEmpty() }
		assertEquals(PLAYER_ID, recorder.sessions.single().player.id)
		assertEquals("lobby.updated", recorder.events.single().type)
		assertEquals(MinigameNetwork.State.ONLINE, net.state)
		assertTrue(recorder.states.any { it.first == MinigameNetwork.State.ONLINE })
		assertTrue(recorder.callbackThreads.none { it.startsWith("xclipsen-minigame") }, "callbacks go through the client executor")

		val session = requests.first { it.path == "/session" }
		assertEquals("POST", session.method)
		assertEquals("Bearer $CREDENTIAL", session.authorization)
		val sessionBody = JsonParser.parseString(session.body).asJsonObject
		assertEquals("mod", sessionBody["client"].asString)
		assertEquals("1.1.0", sessionBody["clientVersion"].asString)

		awaitOnClient("a second long poll") { pollCount.get() >= 2 }
		val polls = requests.filter { it.path == "/events" }
		assertEquals("after=0&wait=1", polls[0].rawQuery)
		assertEquals("after=1&wait=1", polls[1].rawQuery, "the cursor advances")
		assertTrue(polls.all { it.authorization == "Bearer ${token(1)}" }, "polls use the session token, not the credential")
		assertTrue(net.clock.hasSamples())
		assertEquals(1, sessionCount.get())
	}

	@Test
	fun requestsUseTheSessionAndEncodeTheQuery() {
		val net = connect()
		val result = call<JsonObject> { net.get("/stats", mapOf("player" to "a b&c=d"), it) }
		assertIs<CallResult.Success<JsonObject>>(result)
		val stats = requests.first { it.path == "/stats" }
		assertEquals("player=a+b%26c%3Dd", stats.rawQuery)
		assertEquals("Bearer ${token(1)}", stats.authorization)
	}

	@Test
	fun httpErrorsBecomeSafeFailures() {
		val net = connect()
		val conflict = assertIs<CallResult.Failure>(call<JsonObject> { net.post("/invites", JsonObject().apply { addProperty("target", "Alex") }, it) })
		assertEquals("Alex is not online.", conflict.message)
		assertEquals("target_offline", conflict.code)
		assertEquals(409, conflict.status)
		assertTrue(!conflict.retryable)
		assertEquals("""{"target":"Alex"}""", requests.first { it.path == "/invites" }.body)

		val unavailable = assertIs<CallResult.Failure>(call<JsonObject> { net.post("/lobbies", JsonObject(), it) })
		assertTrue(unavailable.retryable, "5xx may be retried")
		assertEquals(503, unavailable.status)
	}

	@Test
	fun expiredSessionIsReplacedTransparently() {
		statsRejectsFirstToken = true
		val net = connect()
		awaitOnClient("the first session") { recorder.sessions.isNotEmpty() }
		val result = call<JsonObject> { net.get("/stats", emptyMap(), it) }
		assertIs<CallResult.Success<JsonObject>>(result)
		val stats = requests.filter { it.path == "/stats" }.map { it.authorization }
		assertEquals(listOf("Bearer ${token(1)}", "Bearer ${token(2)}"), stats)
		awaitOnClient("the second session callback") { recorder.sessions.size == 2 }
		assertEquals(2, sessionCount.get())
	}

	@Test
	fun rejectedCredentialStopsPolling() {
		sessionStatus = 401
		val net = connect()
		awaitOnClient("the rejection") { recorder.states.any { it.first == MinigameNetwork.State.REJECTED } }
		assertEquals(MinigameNetwork.CREDENTIAL_REJECTED, recorder.states.first { it.first == MinigameNetwork.State.REJECTED }.second)
		Thread.sleep(300)
		assertEquals(1, sessionCount.get(), "no retry loop with a rejected credential")
		assertTrue(requests.none { it.path == "/events" })

		val failure = assertIs<CallResult.Failure>(call<JsonObject> { net.get("/stats", emptyMap(), it) })
		assertEquals(MinigameNetwork.CREDENTIAL_REJECTED, failure.message)

		sessionStatus = 200
		net.reconnectNow()
		awaitOnClient("online after reconnect") { net.state == MinigameNetwork.State.ONLINE }
	}

	@Test
	fun unreachableBackendRetriesWithBackoff() {
		val port = ServerSocket(0).use { it.localPort }
		val net = connect("http://127.0.0.1:$port$BASE")
		awaitOnClient("offline") { recorder.states.any { it.first == MinigameNetwork.State.OFFLINE } }
		assertEquals(MinigameNetwork.UNREACHABLE, recorder.states.first { it.first == MinigameNetwork.State.OFFLINE }.second)
		awaitOnClient("a retry") { recorder.states.count { it.first == MinigameNetwork.State.OFFLINE } >= 2 }
		assertTrue(net.diagnostics().contains("failures="))
		val failure = assertIs<CallResult.Failure>(call<JsonObject> { net.get("/stats", emptyMap(), it) })
		assertTrue(failure.retryable)
	}

	@Test
	fun stoppingDropsWorkAndSaysGoodbye() {
		val net = connect()
		awaitOnClient("online") { net.state == MinigameNetwork.State.ONLINE }
		net.configure(null)
		awaitOnClient("stopped") { net.state == MinigameNetwork.State.STOPPED }
		val failure = assertIs<CallResult.Failure>(call<JsonObject> { net.get("/stats", emptyMap(), it) })
		assertEquals(MinigameNetwork.NOT_CONNECTED, failure.message)
		awaitOnClient("the disconnect request") { requests.any { it.path == "/disconnect" } }
		assertEquals("Bearer ${token(1)}", requests.first { it.path == "/disconnect" }.authorization)
		val polls = pollCount.get()
		Thread.sleep(300)
		assertTrue(pollCount.get() <= polls + 1, "the long poll stops")
	}

	@Test
	fun shutdownIsNonBlockingAndClosesTheSession() {
		val net = connect()
		awaitOnClient("online") { net.state == MinigameNetwork.State.ONLINE }
		val started = System.nanoTime()
		net.shutdown()
		assertTrue(TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started) < 500, "shutdown must not wait for the network")
		awaitOnClient("the disconnect request") { requests.any { it.path == "/disconnect" } }
		val failure = assertIs<CallResult.Failure>(call<JsonObject> { net.get("/stats", emptyMap(), it) })
		assertEquals(MinigameNetwork.NOT_CONNECTED, failure.message)
		assertNotNull(net.diagnostics())
	}

	private companion object {
		const val BASE = "/api/minigames/v2"
		const val CREDENTIAL = "credential0123456789abcdef"
		const val PLAYER_ID = "11111111-1111-4111-8111-111111111111"
		const val SERVER_TIME = 1_700_000_000_000L

		fun token(number: Int) = "session-token-%040d".format(number)
	}
}
