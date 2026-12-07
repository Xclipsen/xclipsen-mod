package de.xclipsen.ircbridge.hideonleaf

import de.xclipsen.ircbridge.IslandType
import kotlin.random.Random

/**
 * The trip to Galatea when the macro is started elsewhere in SkyBlock ([HideonleafMacroOptions.autoWarpToGalatea]):
 * whether a start hunts right here, travels first or is refused, how a sent `/warp galatea` stands while the bot waits
 * for it, how long a failed one waits before it is sent again, and which Hypixel replies end the trip at once. Pure
 * decisions; the bot passes the location, the option, its tick counts and the chat line.
 */
internal object HideonleafGalateaTravel {
	enum class StartMode {
		/** On Galatea: hunt right away. */
		HERE,
		/** Elsewhere in SkyBlock with auto warp on: `/warp galatea` first. */
		TRAVEL,
		/** Not in SkyBlock (Hypixel lobby, limbo, another server, singleplayer): refused. */
		NOT_SKYBLOCK,
		/** Elsewhere in SkyBlock with auto warp off: refused as before. */
		NOT_GALATEA,
	}

	/**
	 * [island] and [onSkyBlock] as the location tracker reports them; [devWorld]: the testmod world, whose location
	 * override counts as SkyBlock (its fake `/warp galatea` works from its hub too).
	 */
	fun startMode(island: IslandType, onSkyBlock: Boolean, devWorld: Boolean, autoWarp: Boolean): StartMode = when {
		island == IslandType.GALATEA -> StartMode.HERE
		!onSkyBlock && !devWorld -> StartMode.NOT_SKYBLOCK
		autoWarp -> StartMode.TRAVEL
		else -> StartMode.NOT_GALATEA
	}

	/** How a sent `/warp galatea` stands. */
	enum class Wait {
		/** Not decided yet. */
		WAIT,
		/** On Galatea: settle in like after a lobby hop. */
		ARRIVED,
		/** No world change since the send: Hypixel ignored or turned the warp down. */
		NO_EFFECT,
		/** A world change to another known island. */
		WRONG_ISLAND,
		/** A world change; still in SkyBlock, but the island stayed unknown. */
		UNKNOWN_ISLAND,
		/** A world change out of SkyBlock (lobby, limbo): `/warp galatea` cannot work from there. */
		LEFT_SKYBLOCK,
	}

	/**
	 * Verdict [ticksSinceSend] ticks after a `/warp galatea`. [worldChanged]: a world change happened since the send.
	 * [islandTicks]: ticks [island] has been reported unchanged; the location is reset on every world change and read
	 * again within about a second, so another island only counts once it has held for [WRONG_ISLAND_TICKS].
	 */
	fun waitVerdict(island: IslandType, onSkyBlock: Boolean, worldChanged: Boolean, ticksSinceSend: Int, islandTicks: Int): Wait = when {
		island == IslandType.GALATEA -> Wait.ARRIVED
		!worldChanged -> if (ticksSinceSend > NO_EFFECT_TICKS) Wait.NO_EFFECT else Wait.WAIT
		onSkyBlock && island != IslandType.NONE && island != IslandType.UNKNOWN ->
			if (islandTicks >= WRONG_ISLAND_TICKS) Wait.WRONG_ISLAND else Wait.WAIT
		ticksSinceSend <= LOCATION_TIMEOUT_TICKS -> Wait.WAIT
		onSkyBlock -> Wait.UNKNOWN_ISLAND
		else -> Wait.LEFT_SKYBLOCK
	}

	/**
	 * Ticks before the next `/warp galatea` once [failedSends] sends of the trip failed, on top of Hypixel's transfer
	 * cooldown (which the bot waits out as well): doubling from [RETRY_BASE_TICKS] plus a random margin, so retries do
	 * not run into a rate limit on a fixed beat. Null once [MAX_SENDS] sends failed: the trip gives up.
	 */
	fun retryDelayTicks(failedSends: Int, random: Random = Random.Default): Int? {
		if (failedSends >= MAX_SENDS) return null
		val base = RETRY_BASE_TICKS shl (failedSends - 1).coerceIn(0, MAX_SENDS)
		return base + random.nextInt(RETRY_MARGIN_TICKS + 1)
	}

	/** Hypixel replies to `/warp galatea` that end the trip: sending it again cannot help. */
	enum class Reply { LOCKED, UNKNOWN_DESTINATION }

	/**
	 * A chat line received while a `/warp galatea` is pending. Only lines that start the way Hypixel's own replies do
	 * match (player, party and guild chat start with a name or a channel), so a quoted line does not count. Other
	 * refusals ("too fast", the transfer cooldown) are not matched: they leave the warp without effect, which is sent
	 * again.
	 */
	fun reply(raw: String): Reply? {
		val text = FORMATTING.replace(raw, "").replace(WHITESPACE, " ").trim()
		return when {
			LOCKED.containsMatchIn(text) -> Reply.LOCKED
			UNKNOWN_DESTINATION.containsMatchIn(text) -> Reply.UNKNOWN_DESTINATION
			else -> null
		}
	}

	/** Most `/warp galatea` sends of one trip. */
	const val MAX_SENDS = 4
	/** A sent warp without any world change this long counts as ignored (as the lobby hop's warp retry). */
	const val NO_EFFECT_TICKS = 8 * 20
	/** Another island counts as the landing once it has been reported this long. */
	const val WRONG_ISLAND_TICKS = 30
	/** After a world change the island must be known this long after the send; out of SkyBlock this long ends the trip. */
	const val LOCATION_TIMEOUT_TICKS = 20 * 20
	/** The first retry waits this long, each further one twice as long, plus up to [RETRY_MARGIN_TICKS]. */
	const val RETRY_BASE_TICKS = 2 * 20
	const val RETRY_MARGIN_TICKS = 20

	/**
	 * "You haven't unlocked this fast travel destination!" The wording is not confirmed from a recording, so close
	 * variants count too, but only at the start of the line and naming a fast travel, destination, warp or island.
	 */
	private val LOCKED = Regex(
		"^You (?:haven't|haven’t|havent|have not)(?: yet)? unlocked\\b.*\\b(?:fast travel|destination|warp|island|Galatea)\\b",
		RegexOption.IGNORE_CASE,
	)
	/** "Unknown destination! Check the Fast Travel menu to view options!" */
	private val UNKNOWN_DESTINATION = Regex("^Unknown destination\\b", RegexOption.IGNORE_CASE)
	private val FORMATTING = Regex("§.")
	private val WHITESPACE = Regex("\\s+")
}
