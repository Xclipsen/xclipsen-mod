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
import java.util.UUID

/**
 * Signs in to the mod backend without Discord, with the handshake a vanilla server runs at login: the backend hands
 * out a one-time server id, [login]'s `join` reports joining it to Mojang's session server (the access token only
 * goes to Mojang, never to the backend), and the backend asks Mojang about that join and returns a mod credential.
 */
object ModBackendSessionLogin {
	const val CHALLENGE_PATH = "/api/auth/minecraft/challenge"
	const val VERIFY_PATH = "/api/auth/minecraft/verify"

	/** Automatic retries after retryable failures: 1 min, 5 min, then every 30 min. */
	private val RETRY_DELAYS_MILLIS = longArrayOf(60_000L, 5 * 60_000L, 30 * 60_000L)

	data class HttpReply(val status: Int, val body: String)

	sealed interface Result {
		data class Success(val credential: String, val expiresAt: Long, val account: BackendMinecraftAccount, val discordLinked: Boolean) : Result

		/** [retryable] false: retrying cannot help until the player changes something (account, launcher login). */
		data class Failure(val message: String, val retryable: Boolean) : Result
	}

	/**
	 * Runs the whole login. [post] sends a JSON body to a backend path and may throw [IOException]; [join] reports
	 * joining the given server id to Mojang (`SessionService.joinServer`). Blocks, so never call it on the client thread.
	 */
	fun login(
		profileId: UUID,
		username: String,
		post: (path: String, body: String) -> HttpReply,
		join: (serverId: String) -> Unit,
		now: () -> Long = System::currentTimeMillis,
	): Result {
		return try {
			val challenge = post(CHALLENGE_PATH, "{}")
			if (challenge.status != 200) return backendFailure(challenge.status)
			val serverId = parseObject(challenge.body)?.stringField("serverId")
				?.takeIf { SERVER_ID_PATTERN.matches(it) }
				?: return Result.Failure("The mod backend sent an invalid login challenge.", retryable = true)

			try {
				join(serverId)
			} catch (exception: AuthenticationException) {
				return joinFailure(exception)
			}

			val body = JsonObject().apply {
				addProperty("serverId", serverId)
				addProperty("username", username)
			}
			val verify = post(VERIFY_PATH, GSON.toJson(body))
			if (verify.status == 401) return Result.Failure("Mojang did not confirm your Minecraft session.", retryable = true)
			if (verify.status != 200) return backendFailure(verify.status)
			parseSuccess(verify.body, profileId, now())
				?: Result.Failure("The mod backend sent an invalid login response.", retryable = true)
		} catch (_: IOException) {
			Result.Failure("The mod backend is unreachable.", retryable = true)
		}
	}

	/** When to try again automatically after the [failures]-th failure in a row (1-based). */
	fun retryDelayMillis(failures: Int): Long = RETRY_DELAYS_MILLIS[(failures - 1).coerceIn(0, RETRY_DELAYS_MILLIS.size - 1)]

	private fun parseSuccess(body: String, profileId: UUID, now: Long): Result.Success? {
		val json = parseObject(body) ?: return null
		val credential = json.stringField("credential")?.takeIf { CREDENTIAL_PATTERN.matches(it) } ?: return null
		val expiresAt = json.get("expiresAt")?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isNumber }?.asLong ?: return null
		val accountJson = json.get("account")?.takeIf { it.isJsonObject }?.asJsonObject ?: return null
		val account = BackendMinecraftAccount().apply {
			uuid = accountJson.stringField("uuid").orEmpty()
			name = accountJson.stringField("name").orEmpty()
		}
		// The backend verified whoever joined the challenge; it must be the account playing right now.
		if (!account.uuid.equals(profileId.toString(), ignoreCase = true) || !USERNAME_PATTERN.matches(account.name) || expiresAt <= now) {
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

	private fun backendFailure(status: Int): Result.Failure = when (status) {
		429 -> Result.Failure("Too many login attempts. Try again in a minute.", retryable = true)
		503 -> Result.Failure("Mojang's session server is unavailable right now.", retryable = true)
		404 -> Result.Failure("The mod backend does not support Minecraft logins yet.", retryable = true)
		else -> Result.Failure("Login returned HTTP $status.", retryable = true)
	}

	private fun parseObject(body: String): JsonObject? = try {
		GSON.fromJson(body, JsonObject::class.java)
	} catch (_: RuntimeException) {
		null
	}

	private fun JsonObject.stringField(name: String): String? =
		get(name)?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }?.asString

	private val GSON = Gson()
	private val SERVER_ID_PATTERN = Regex("[0-9a-f]{40}")
	private val CREDENTIAL_PATTERN = Regex("[A-Za-z0-9_-]{43}")
	private val USERNAME_PATTERN = Regex("[A-Za-z0-9_]{1,16}")
}
