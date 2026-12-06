package de.xclipsen.ircbridge

import com.google.gson.Gson
import com.google.gson.JsonObject
import com.mojang.authlib.exceptions.AuthenticationException
import com.mojang.authlib.exceptions.AuthenticationUnavailableException
import com.mojang.authlib.exceptions.ForcedUsernameChangeException
import com.mojang.authlib.exceptions.InsufficientPrivilegesException
import com.mojang.authlib.exceptions.InvalidCredentialsException
import com.mojang.authlib.exceptions.UserBannedException
import java.io.IOException
import java.math.BigInteger
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.HexFormat
import java.util.UUID

/**
 * Signs in to the mod backend without Discord, with the handshake a vanilla server runs at login: the backend hands
 * out a one-time server id, [login]'s `join` reports joining a hash of it and a client nonce ([joinIdFor]) to Mojang's
 * session server (the access token only goes to Mojang, never to the backend), and the backend asks Mojang about
 * that join and returns a mod credential. Like a vanilla client, the mod never joins a value the backend picked on
 * its own, so whoever controls the backend cannot use the join for a login to another server.
 */
object ModBackendSessionLogin {
	const val CHALLENGE_PATH = "/api/auth/minecraft/challenge"
	const val VERIFY_PATH = "/api/auth/minecraft/verify"

	/** Domain prefix of the joined id; the backend computes the same [joinIdFor]. */
	const val JOIN_ID_DOMAIN = "xclipsen-mod-backend/session-login/v1:"

	/** How long to wait before the next automatic try against a backend without session login (HTTP 404). */
	const val UNSUPPORTED_BACKEND_RETRY_MILLIS = 30 * 60_000L

	const val BUSY_MESSAGE = "The mod backend is busy right now."
	const val UNSUPPORTED_BACKEND_MESSAGE =
		"This mod backend does not support Minecraft sign-in yet. Link through Discord instead: /link username:<ign> on Discord, then /xclipsen link <code>."
	const val UNSUPPORTED_NAME_MESSAGE = "This Minecraft name is not supported by the mod backend."
	const val SESSION_UNAVAILABLE_MESSAGE = "Mojang's session server is unavailable right now."

	/** Automatic retries after retryable failures: 1 min, 5 min, then every 30 min. */
	private val RETRY_DELAYS_MILLIS = longArrayOf(60_000L, 5 * 60_000L, 30 * 60_000L)

	data class HttpReply(val status: Int, val body: String)

	/** Thrown by `join` when the connection changed since the login started, so no Mojang join may happen any more. */
	class JoinCancelledException : RuntimeException("The connection changed during sign-in.")

	sealed interface Result {
		data class Success(val credential: String, val expiresAt: Long, val account: BackendMinecraftAccount, val discordLinked: Boolean) : Result

		/**
		 * [retryable] false: retrying cannot help until the player changes something (account, launcher login).
		 * [retryAfterMillis] replaces the normal backoff before the next automatic try. [cancelled]: the connection
		 * changed before the Mojang join, nothing failed and the login simply runs again in the next world.
		 */
		data class Failure(
			val message: String,
			val retryable: Boolean,
			val retryAfterMillis: Long? = null,
			val cancelled: Boolean = false,
		) : Result {
			/** Whether trying again by hand right away (`/xclipsen login`) can help. */
			val manualRetryHelps: Boolean get() = retryable && retryAfterMillis == null
		}
	}

	/**
	 * Runs the whole login. [post] sends a JSON body to a backend path and may throw [IOException]; [join] reports
	 * joining the given id to Mojang (`SessionService.joinServer`) and may throw [JoinCancelledException] to stop the
	 * login before it joins. [revokeOthers] asks the backend to revoke every other credential of this account.
	 * Blocks, so never call it on the client thread.
	 */
	fun login(
		profileId: UUID,
		username: String,
		post: (path: String, body: String) -> HttpReply,
		join: (joinId: String) -> Unit,
		revokeOthers: Boolean = false,
		now: () -> Long = System::currentTimeMillis,
		nonce: () -> String = ::randomNonce,
	): Result {
		// The backend can only store 3-16 character names; checking first saves a Mojang round trip that cannot work.
		if (!USERNAME_PATTERN.matches(username)) return Result.Failure(UNSUPPORTED_NAME_MESSAGE, retryable = false)
		return try {
			val challenge = post(CHALLENGE_PATH, "{}")
			if (challenge.status != 200) return challengeFailure(challenge.status)
			val serverId = parseObject(challenge.body)?.stringField("serverId")
				?.takeIf { SERVER_ID_PATTERN.matches(it) }
				?: return Result.Failure("The mod backend sent an invalid login challenge.", retryable = true)
			val clientNonce = nonce()
			check(NONCE_PATTERN.matches(clientNonce)) { "Login nonce must be 32 lowercase hex characters." }

			try {
				join(joinIdFor(serverId, clientNonce))
			} catch (_: JoinCancelledException) {
				return Result.Failure("Sign-in stopped because the connection changed; it runs again in the next world.", retryable = true, cancelled = true)
			} catch (exception: AuthenticationException) {
				return joinFailure(exception)
			}

			val body = JsonObject().apply {
				addProperty("serverId", serverId)
				addProperty("nonce", clientNonce)
				addProperty("username", username)
				if (revokeOthers) addProperty("revokeOthers", true)
			}
			val verify = post(VERIFY_PATH, GSON.toJson(body))
			if (verify.status != 200) return verifyFailure(verify.status, errorCode(verify.body))
			parseSuccess(verify.body, profileId, username, now())
				?: Result.Failure("The mod backend sent an invalid login response.", retryable = true)
		} catch (_: IOException) {
			Result.Failure("The mod backend is unreachable.", retryable = true)
		}
	}

	/**
	 * The id the mod joins at Mojang and the backend asks `hasJoined` about: SHA-1 of the domain prefix, the backend's
	 * [serverId] and the client's [nonce], as a vanilla-style hex digest (`BigInteger(bytes).toString(16)`, signed,
	 * so it may start with '-' and has no leading zeros).
	 */
	fun joinIdFor(serverId: String, nonce: String): String {
		val digest = MessageDigest.getInstance("SHA-1").digest("$JOIN_ID_DOMAIN$serverId:$nonce".toByteArray(Charsets.UTF_8))
		return BigInteger(digest).toString(16)
	}

	/** 16 random bytes as 32 lowercase hex characters. */
	fun randomNonce(): String = HexFormat.of().formatHex(ByteArray(16).also(RANDOM::nextBytes))

	/** When to try again automatically after the [failures]-th failure in a row (1-based). */
	fun retryDelayMillis(failures: Int): Long = RETRY_DELAYS_MILLIS[(failures - 1).coerceIn(0, RETRY_DELAYS_MILLIS.size - 1)]

	private fun parseSuccess(body: String, profileId: UUID, username: String, now: Long): Result.Success? {
		val json = parseObject(body) ?: return null
		val credential = json.stringField("credential")?.takeIf { CREDENTIAL_PATTERN.matches(it) } ?: return null
		val expiresAt = json.get("expiresAt")?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isNumber }?.asLong ?: return null
		val accountJson = json.get("account")?.takeIf { it.isJsonObject }?.asJsonObject ?: return null
		val account = BackendMinecraftAccount().apply {
			uuid = accountJson.stringField("uuid").orEmpty()
			name = accountJson.stringField("name").orEmpty()
		}
		// The backend verified whoever joined the challenge; it must be the account playing right now. A different name
		// would also make the client sign in again at once (it compares the stored name with its own).
		if (!account.uuid.equals(profileId.toString(), ignoreCase = true) || !USERNAME_PATTERN.matches(account.name) ||
			!account.name.equals(username, ignoreCase = true) || expiresAt <= now
		) {
			return null
		}
		val discordLinked = json.get("discordLinked")?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isBoolean }?.asBoolean ?: false
		return Result.Success(credential, expiresAt, account, discordLinked)
	}

	private fun joinFailure(exception: AuthenticationException): Result.Failure = when (exception) {
		is AuthenticationUnavailableException -> Result.Failure("Mojang's session server is unreachable right now.", retryable = true)
		is InsufficientPrivilegesException ->
			Result.Failure("Your Microsoft account is not allowed to play online (check its Xbox privacy settings).", retryable = false)
		is UserBannedException -> Result.Failure("This Minecraft account is banned from online play.", retryable = false)
		is ForcedUsernameChangeException -> Result.Failure("Mojang requires you to change your username first.", retryable = false)
		is InvalidCredentialsException ->
			Result.Failure("Your Minecraft login is not valid (offline account or expired session). Restart the launcher, then use /xclipsen login.", retryable = false)
		else -> Result.Failure("Mojang refused the login.", retryable = true)
	}

	/** The challenge step never reaches Mojang, so none of its errors are Mojang's. */
	private fun challengeFailure(status: Int): Result.Failure = when (status) {
		404, 405 -> Result.Failure(UNSUPPORTED_BACKEND_MESSAGE, retryable = true, retryAfterMillis = UNSUPPORTED_BACKEND_RETRY_MILLIS)
		429 -> Result.Failure("Too many login attempts. Try again in a minute.", retryable = true)
		503 -> Result.Failure(BUSY_MESSAGE, retryable = true)
		else -> Result.Failure("Login returned HTTP $status.", retryable = true)
	}

	private fun verifyFailure(status: Int, code: String?): Result.Failure = when {
		status == 400 && code == "invalid_challenge" -> Result.Failure("The login challenge expired before it was confirmed.", retryable = true)
		status == 400 && code == "unsupported_account" -> Result.Failure(UNSUPPORTED_NAME_MESSAGE, retryable = false)
		status == 401 -> Result.Failure("Mojang did not confirm your Minecraft session.", retryable = true)
		status == 429 -> Result.Failure("Too many login attempts. Try again in a minute.", retryable = true)
		status == 503 && code == "session_unavailable" -> Result.Failure(SESSION_UNAVAILABLE_MESSAGE, retryable = true)
		status == 503 -> Result.Failure(BUSY_MESSAGE, retryable = true)
		else -> Result.Failure("Login returned HTTP $status.", retryable = true)
	}

	private fun errorCode(body: String): String? = parseObject(body)?.stringField("code")?.takeIf { ERROR_CODE_PATTERN.matches(it) }

	private fun parseObject(body: String): JsonObject? = try {
		GSON.fromJson(body, JsonObject::class.java)
	} catch (_: RuntimeException) {
		null
	}

	private fun JsonObject.stringField(name: String): String? =
		get(name)?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }?.asString

	private val GSON = Gson()
	private val RANDOM = SecureRandom()
	private val SERVER_ID_PATTERN = Regex("[0-9a-f]{40}")
	private val NONCE_PATTERN = Regex("[0-9a-f]{32}")
	private val CREDENTIAL_PATTERN = Regex("[A-Za-z0-9_-]{43}")
	private val USERNAME_PATTERN = Regex("[A-Za-z0-9_]{3,16}")
	private val ERROR_CODE_PATTERN = Regex("[a-z_]{1,64}")
}
