package de.xclipsen.ircbridge

import com.mojang.authlib.exceptions.AuthenticationUnavailableException
import com.mojang.authlib.exceptions.InvalidCredentialsException
import de.xclipsen.ircbridge.ModBackendSessionLogin.HttpReply
import de.xclipsen.ircbridge.ModBackendSessionLogin.Result
import java.io.IOException
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ModBackendSessionLoginTest {
	private val profileId = UUID.fromString("0f1e2d3c-4b5a-4968-8776-a5b4c3d2e1f0")
	private val serverId = "0123456789abcdef0123456789abcdef01234567"
	private val nonce = "00112233445566778899aabbccddeeff"
	private val credential = "A".repeat(43)
	private val now = 1_000_000L

	private fun successBody(uuid: String = profileId.toString(), expiresAt: Long = now + 60_000L, name: String = "SessionTest") =
		"""{"credential":"$credential","expiresAt":$expiresAt,"account":{"uuid":"$uuid","name":"$name"},"discordLinked":true}"""

	private class FakeBackend(val replies: Map<String, HttpReply>) {
		val requests = mutableListOf<Pair<String, String>>()

		fun post(path: String, body: String): HttpReply {
			requests += path to body
			return replies.getValue(path)
		}
	}

	private fun backend(verify: HttpReply = HttpReply(200, successBody()), challenge: HttpReply = HttpReply(200, """{"serverId":"$serverId","expiresAt":1}""")) =
		FakeBackend(mapOf(ModBackendSessionLogin.CHALLENGE_PATH to challenge, ModBackendSessionLogin.VERIFY_PATH to verify))

	private fun login(
		fake: FakeBackend,
		join: (String) -> Unit = {},
		username: String = "SessionTest",
		revokeOthers: Boolean = false,
	): Result = ModBackendSessionLogin.login(profileId, username, fake::post, join, revokeOthers = revokeOthers, now = { now }, nonce = { nonce })

	@Test
	fun `join ids match the shared contract vectors`() {
		val vectors = listOf(
			Triple("0123456789abcdef0123456789abcdef01234567", "00112233445566778899aabbccddeeff", "5ba98a650f7dd8c17fa35b95f3e3a6dd7af7586e"),
			Triple("ffffffffffffffffffffffffffffffffffffffff", "0123456789abcdef0123456789abcdef", "665c4e6af9af274cef7a1f44f214af92381a35b8"),
			Triple("0000000000000000000000000000000000000000", "00000000000000000000000000000001", "-664c2a36d065686023fe43c100217ebc190605b8"),
			Triple("0000000000000000000000000000000000000006", "0000000000000000000000000000002b", "680da4901b6ef700b0f095aab43a174a07a5d4e"),
		)
		for ((challenge, clientNonce, joinId) in vectors) {
			assertEquals(joinId, ModBackendSessionLogin.joinIdFor(challenge, clientNonce))
		}
	}

	@Test
	fun `joins the derived id at Mojang, never the server id, and returns the verified credential`() {
		val fake = backend()
		val joined = mutableListOf<String>()
		val result = login(fake, join = { joined += it })

		val success = assertIs<Result.Success>(result)
		assertEquals(credential, success.credential)
		assertEquals("SessionTest", success.account.name)
		assertTrue(success.discordLinked)
		assertEquals(listOf("5ba98a650f7dd8c17fa35b95f3e3a6dd7af7586e"), joined)
		assertFalse(serverId in joined)
		assertEquals(listOf(ModBackendSessionLogin.CHALLENGE_PATH, ModBackendSessionLogin.VERIFY_PATH), fake.requests.map { it.first })
	}

	@Test
	fun `sends only the server id, the nonce and the username to the backend`() {
		val fake = backend()
		login(fake)
		assertEquals("{}", fake.requests[0].second)
		assertEquals("""{"serverId":"$serverId","nonce":"$nonce","username":"SessionTest"}""", fake.requests[1].second)
		assertFalse(fake.requests.any { "token" in it.second.lowercase() })
	}

	@Test
	fun `asks the backend to revoke other credentials only when told to`() {
		val manual = backend()
		assertIs<Result.Success>(login(manual, revokeOthers = true))
		assertEquals(
			"""{"serverId":"$serverId","nonce":"$nonce","username":"SessionTest","revokeOthers":true}""",
			manual.requests[1].second,
		)

		val automatic = backend()
		assertIs<Result.Success>(login(automatic, revokeOthers = false))
		assertFalse("revokeOthers" in automatic.requests[1].second)
	}

	@Test
	fun `uses a fresh 32 character hex nonce by default`() {
		val first = ModBackendSessionLogin.randomNonce()
		assertTrue(Regex("[0-9a-f]{32}").matches(first))
		assertNotEquals(first, ModBackendSessionLogin.randomNonce())

		val fake = backend()
		val joined = mutableListOf<String>()
		ModBackendSessionLogin.login(profileId, "SessionTest", fake::post, { joined += it }, now = { now })
		val sentNonce = Regex("\"nonce\":\"([0-9a-f]{32})\"").find(fake.requests[1].second)!!.groupValues[1]
		assertEquals(listOf(ModBackendSessionLogin.joinIdFor(serverId, sentNonce)), joined)
	}

	@Test
	fun `refuses names the backend cannot store before any request, without retrying`() {
		for (name in listOf("ab", "", "Name-With-Dash", "abcdefghijklmnopq")) {
			val fake = backend()
			val failure = assertIs<Result.Failure>(login(fake, join = { error("must not join") }, username = name))
			assertFalse(failure.retryable)
			assertEquals(ModBackendSessionLogin.UNSUPPORTED_NAME_MESSAGE, failure.message)
			assertTrue(fake.requests.isEmpty())
		}
		assertIs<Result.Success>(login(backend(verify = HttpReply(200, successBody(name = "abc"))), username = "abc"))
	}

	@Test
	fun `stops before verifying when Mojang refuses the join`() {
		val fake = backend()
		val invalid = login(fake, join = { throw InvalidCredentialsException("bad") })
		assertEquals(false, assertIs<Result.Failure>(invalid).retryable)
		assertEquals(1, fake.requests.size)

		val unavailable = login(backend(), join = { throw AuthenticationUnavailableException("down") })
		assertEquals(true, assertIs<Result.Failure>(unavailable).retryable)
	}

	@Test
	fun `a cancelled join skips verify and is a retryable, cancelled failure`() {
		val fake = backend()
		val result = login(fake, join = { throw ModBackendSessionLogin.JoinCancelledException() })
		val failure = assertIs<Result.Failure>(result)
		assertTrue(failure.cancelled)
		assertTrue(failure.retryable)
		assertEquals(listOf(ModBackendSessionLogin.CHALLENGE_PATH), fake.requests.map { it.first })
	}

	@Test
	fun `rejects invalid challenges, unconfirmed sessions and credentials for another account`() {
		val badChallenge = backend(challenge = HttpReply(200, """{"serverId":"not-hex"}"""))
		assertIs<Result.Failure>(login(badChallenge, join = { error("must not join") }))

		val notConfirmed = login(backend(verify = HttpReply(401, """{"error":"x","code":"not_verified"}""")))
		assertEquals("Mojang did not confirm your Minecraft session.", assertIs<Result.Failure>(notConfirmed).message)

		val otherAccount = backend(verify = HttpReply(200, successBody(uuid = UUID.randomUUID().toString())))
		assertIs<Result.Failure>(login(otherAccount))

		val otherName = backend(verify = HttpReply(200, successBody(name = "SomeoneElse")))
		assertIs<Result.Failure>(login(otherName))

		val expired = backend(verify = HttpReply(200, successBody(expiresAt = now - 1)))
		assertIs<Result.Failure>(login(expired))

		val garbage = backend(verify = HttpReply(200, "<html>"))
		assertIs<Result.Failure>(login(garbage))
	}

	@Test
	fun `a busy backend is never blamed on Mojang`() {
		val challengeBusy = assertIs<Result.Failure>(login(backend(challenge = HttpReply(503, """{"error":"x","code":"busy"}"""))))
		assertEquals(ModBackendSessionLogin.BUSY_MESSAGE, challengeBusy.message)
		assertTrue(challengeBusy.retryable)

		// Even a challenge 503 that claims a Mojang problem: the challenge step never contacts Mojang.
		val challengeOdd = assertIs<Result.Failure>(login(backend(challenge = HttpReply(503, """{"error":"x","code":"session_unavailable"}"""))))
		assertEquals(ModBackendSessionLogin.BUSY_MESSAGE, challengeOdd.message)

		val verifyBusy = assertIs<Result.Failure>(login(backend(verify = HttpReply(503, """{"error":"x","code":"busy"}"""))))
		assertEquals(ModBackendSessionLogin.BUSY_MESSAGE, verifyBusy.message)

		val verifyNoCode = assertIs<Result.Failure>(login(backend(verify = HttpReply(503, ""))))
		assertEquals(ModBackendSessionLogin.BUSY_MESSAGE, verifyNoCode.message)

		val mojangDown = assertIs<Result.Failure>(login(backend(verify = HttpReply(503, """{"error":"x","code":"session_unavailable"}"""))))
		assertEquals(ModBackendSessionLogin.SESSION_UNAVAILABLE_MESSAGE, mojangDown.message)
		assertTrue(mojangDown.retryable)
	}

	@Test
	fun `maps verify 400 codes`() {
		val expired = assertIs<Result.Failure>(login(backend(verify = HttpReply(400, """{"error":"x","code":"invalid_challenge"}"""))))
		assertTrue(expired.retryable)

		val unsupported = assertIs<Result.Failure>(login(backend(verify = HttpReply(400, """{"error":"x","code":"unsupported_account"}"""))))
		assertFalse(unsupported.retryable)
		assertEquals(ModBackendSessionLogin.UNSUPPORTED_NAME_MESSAGE, unsupported.message)
	}

	@Test
	fun `a backend without session login waits 30 minutes and points to the Discord link code`() {
		val result = assertIs<Result.Failure>(login(backend(challenge = HttpReply(404, """{"error":"not found"}"""))))
		assertTrue(result.retryable)
		assertEquals(30 * 60_000L, result.retryAfterMillis)
		assertFalse(result.manualRetryHelps)
		assertTrue("/link username:<ign>" in result.message)
		assertTrue("/xclipsen link <code>" in result.message)
	}

	@Test
	fun `maps other backend errors and unreachable backends to retryable failures`() {
		for (status in listOf(429, 500)) {
			val failure = assertIs<Result.Failure>(login(backend(challenge = HttpReply(status, ""))))
			assertTrue(failure.retryable)
			assertTrue(failure.manualRetryHelps)
			assertNull(failure.retryAfterMillis)
		}
		val offline = ModBackendSessionLogin.login(profileId, "SessionTest", { _, _ -> throw IOException("refused") }, {}, now = { now }, nonce = { nonce })
		assertEquals("The mod backend is unreachable.", assertIs<Result.Failure>(offline).message)
	}

	@Test
	fun `backs off from one minute to thirty minutes`() {
		assertEquals(60_000L, ModBackendSessionLogin.retryDelayMillis(1))
		assertEquals(300_000L, ModBackendSessionLogin.retryDelayMillis(2))
		assertEquals(1_800_000L, ModBackendSessionLogin.retryDelayMillis(3))
		assertEquals(1_800_000L, ModBackendSessionLogin.retryDelayMillis(9))
	}
}
