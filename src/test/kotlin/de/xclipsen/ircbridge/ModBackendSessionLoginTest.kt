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
import kotlin.test.assertTrue

class ModBackendSessionLoginTest {
	private val profileId = UUID.fromString("0f1e2d3c-4b5a-4968-8776-a5b4c3d2e1f0")
	private val serverId = "0123456789abcdef0123456789abcdef01234567"
	private val credential = "A".repeat(43)
	private val now = 1_000_000L

	private fun successBody(uuid: String = profileId.toString(), expiresAt: Long = now + 60_000L) =
		"""{"credential":"$credential","expiresAt":$expiresAt,"account":{"uuid":"$uuid","name":"SessionTest"},"discordLinked":true}"""

	private class FakeBackend(val replies: Map<String, HttpReply>) {
		val requests = mutableListOf<Pair<String, String>>()

		fun post(path: String, body: String): HttpReply {
			requests += path to body
			return replies.getValue(path)
		}
	}

	private fun backend(verify: HttpReply = HttpReply(200, successBody()), challenge: HttpReply = HttpReply(200, """{"serverId":"$serverId","expiresAt":1}""")) =
		FakeBackend(mapOf(ModBackendSessionLogin.CHALLENGE_PATH to challenge, ModBackendSessionLogin.VERIFY_PATH to verify))

	@Test
	fun `joins the challenge at Mojang and returns the verified credential`() {
		val fake = backend()
		val joined = mutableListOf<String>()
		val result = ModBackendSessionLogin.login(profileId, "SessionTest", fake::post, { joined += it }, now = { now })

		val success = assertIs<Result.Success>(result)
		assertEquals(credential, success.credential)
		assertEquals("SessionTest", success.account.name)
		assertTrue(success.discordLinked)
		assertEquals(listOf(serverId), joined)
		assertEquals(listOf(ModBackendSessionLogin.CHALLENGE_PATH, ModBackendSessionLogin.VERIFY_PATH), fake.requests.map { it.first })
		assertEquals("""{"serverId":"$serverId","username":"SessionTest"}""", fake.requests[1].second)
	}

	@Test
	fun `never sends anything but the server id and the username to the backend`() {
		val fake = backend()
		ModBackendSessionLogin.login(profileId, "SessionTest", fake::post, {}, now = { now })
		assertEquals("{}", fake.requests[0].second)
		assertFalse(fake.requests.any { "token" in it.second.lowercase() })
	}

	@Test
	fun `stops before verifying when Mojang refuses the join`() {
		val fake = backend()
		val invalid = ModBackendSessionLogin.login(profileId, "SessionTest", fake::post, { throw InvalidCredentialsException("bad") }, now = { now })
		assertEquals(false, assertIs<Result.Failure>(invalid).retryable)
		assertEquals(1, fake.requests.size)

		val unavailable = ModBackendSessionLogin.login(profileId, "SessionTest", backend()::post, { throw AuthenticationUnavailableException("down") }, now = { now })
		assertEquals(true, assertIs<Result.Failure>(unavailable).retryable)
	}

	@Test
	fun `rejects invalid challenges, unconfirmed sessions and credentials for another account`() {
		val badChallenge = backend(challenge = HttpReply(200, """{"serverId":"not-hex"}"""))
		assertIs<Result.Failure>(ModBackendSessionLogin.login(profileId, "SessionTest", badChallenge::post, { error("must not join") }, now = { now }))

		val notConfirmed = ModBackendSessionLogin.login(profileId, "SessionTest", backend(verify = HttpReply(401, """{"error":"x"}"""))::post, {}, now = { now })
		assertEquals("Mojang did not confirm your Minecraft session.", assertIs<Result.Failure>(notConfirmed).message)

		val otherAccount = backend(verify = HttpReply(200, successBody(uuid = UUID.randomUUID().toString())))
		assertIs<Result.Failure>(ModBackendSessionLogin.login(profileId, "SessionTest", otherAccount::post, {}, now = { now }))

		val expired = backend(verify = HttpReply(200, successBody(expiresAt = now - 1)))
		assertIs<Result.Failure>(ModBackendSessionLogin.login(profileId, "SessionTest", expired::post, {}, now = { now }))

		val garbage = backend(verify = HttpReply(200, "<html>"))
		assertIs<Result.Failure>(ModBackendSessionLogin.login(profileId, "SessionTest", garbage::post, {}, now = { now }))
	}

	@Test
	fun `maps backend errors and unreachable backends to retryable failures`() {
		for (status in listOf(404, 429, 500, 503)) {
			val result = ModBackendSessionLogin.login(profileId, "SessionTest", backend(challenge = HttpReply(status, ""))::post, {}, now = { now })
			assertTrue(assertIs<Result.Failure>(result).retryable)
		}
		val offline = ModBackendSessionLogin.login(profileId, "SessionTest", { _, _ -> throw IOException("refused") }, {}, now = { now })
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
