package de.xclipsen.ircbridge.automation.island

import de.xclipsen.ircbridge.IslandType
import kotlin.random.Random

/**
 * The `/warp` side of a bot's island travel ([IslandTravel]): which warp leads to which island and which island a lobby
 * hop goes through, whether a start works right here, travels first or is refused, how a sent warp stands while the bot
 * waits for it, how long a failed one waits before it is sent again, and which Hypixel replies end the trip at once.
 * Pure decisions; the bot passes the location, its option, its tick counts and the chat line.
 */
internal object IslandWarps {
	/**
	 * A `/warp` destination: the island it leads to, its warp name, how messages name the island, and whether the island
	 * has public lobbies to hop between (a private island or garden is one instance per player).
	 */
	class Destination(val island: IslandType, val warp: String, val name: String, val publicLobbies: Boolean = true) {
		/**
		 * "You haven't unlocked this fast travel destination!" ([reply]). The wording is not confirmed from a recording, so
		 * close variants count too, but only at the start of the line and naming a fast travel, destination, warp, island
		 * or this island.
		 */
		internal val locked = Regex(
			"^You (?:haven't|haven’t|havent|have not)(?: yet)? unlocked\\b.*\\b(?:fast travel|destination|warp|island|${Regex.escape(name)})\\b",
			RegexOption.IGNORE_CASE,
		)

		override fun toString(): String = name
	}

	val HUB = Destination(IslandType.HUB, "hub", "Hub")
	/** `/warp home`: every profile has its private island, without an unlock. */
	val PRIVATE_ISLAND = Destination(IslandType.PRIVATE_ISLAND, "home", "private island", publicLobbies = false)
	val GALATEA = Destination(IslandType.GALATEA, "galatea", "Galatea")

	/**
	 * The warps of Hypixel's fast travel that the reference mods send as well. Islands without one (dungeon runs, Kuudra,
	 * the Rift, mineshafts, guest visits, islands whose warp is not confirmed yet) cannot be travelled to.
	 */
	private val DESTINATIONS: Map<IslandType, Destination> = listOf(
		HUB,
		PRIVATE_ISLAND,
		GALATEA,
		Destination(IslandType.DARK_AUCTION, "da", "Dark Auction"),
		Destination(IslandType.WINTER, "winter", "Jerry's Workshop"),
		Destination(IslandType.THE_FARMING_ISLANDS, "barn", "The Farming Islands"),
		Destination(IslandType.GARDEN, "garden", "Garden", publicLobbies = false),
		Destination(IslandType.GOLD_MINES, "gold", "Gold Mine"),
		Destination(IslandType.DEEP_CAVERNS, "deep", "Deep Caverns"),
		Destination(IslandType.DWARVEN_MINES, "mines", "Dwarven Mines"),
		Destination(IslandType.CRYSTAL_HOLLOWS, "crystals", "Crystal Hollows"),
		Destination(IslandType.THE_PARK, "park", "The Park"),
		Destination(IslandType.SPIDER_DEN, "spider", "Spider's Den"),
		Destination(IslandType.THE_END, "end", "The End"),
		Destination(IslandType.CRIMSON_ISLE, "crimson", "Crimson Isle"),
		Destination(IslandType.DUNGEON_HUB, "dungeon_hub", "Dungeon Hub"),
	).associateBy { it.island }

	/** The warp to [island], or null when there is none (see [DESTINATIONS]). */
	fun destination(island: IslandType): Destination? = DESTINATIONS[island]

	/**
	 * The island a lobby hop on [target] goes through: out there, then back to [target], which lands in another lobby.
	 * The Hub for every island but the Hub itself (the Hideonleaf bot's hop: `/warp hub`, then `/warp galatea`); for the
	 * Hub the private island, which every profile has without an unlock and which is a server of its own, so the way back
	 * lands in a new Hub lobby.
	 */
	fun via(target: Destination): Destination = if (target.island == IslandType.HUB) PRIVATE_ISLAND else HUB

	enum class StartMode {
		/** On the target island: start right away. */
		HERE,
		/** Elsewhere in SkyBlock with auto warp on: `/warp <target>` first. */
		TRAVEL,
		/** Not in SkyBlock (Hypixel lobby, limbo, another server, singleplayer): refused. */
		NOT_SKYBLOCK,
		/** Elsewhere in SkyBlock with auto warp off: refused. */
		ELSEWHERE,
	}

	/**
	 * How a start for [target] goes. [island] and [onSkyBlock] as the location tracker reports them; [devWorld]: the
	 * testmod world, whose location override counts as SkyBlock (its fake warps work from its hub too).
	 */
	fun startMode(target: IslandType, island: IslandType, onSkyBlock: Boolean, devWorld: Boolean, autoWarp: Boolean): StartMode = when {
		island == target -> StartMode.HERE
		!onSkyBlock && !devWorld -> StartMode.NOT_SKYBLOCK
		autoWarp -> StartMode.TRAVEL
		else -> StartMode.ELSEWHERE
	}

	/** How a sent `/warp <target>` stands. */
	enum class Wait {
		/** Not decided yet. */
		WAIT,
		/** On the target: settle in like after a lobby hop. */
		ARRIVED,
		/** No world change since the send: Hypixel ignored or turned the warp down. */
		NO_EFFECT,
		/** A world change to another known island. */
		WRONG_ISLAND,
		/** A world change; still in SkyBlock, but the island stayed unknown. */
		UNKNOWN_ISLAND,
		/** A world change out of SkyBlock (lobby, limbo): `/warp` cannot work from there. */
		LEFT_SKYBLOCK,
	}

	/**
	 * Verdict [ticksSinceSend] ticks after a `/warp` to [target]. [worldChanged]: a world change happened since the send.
	 * [islandTicks]: ticks [island] has been reported unchanged; the location is reset on every world change and read
	 * again within about a second, so another island only counts once it has held for [WRONG_ISLAND_TICKS].
	 */
	fun waitVerdict(target: IslandType, island: IslandType, onSkyBlock: Boolean, worldChanged: Boolean, ticksSinceSend: Int, islandTicks: Int): Wait =
		when {
			island == target -> Wait.ARRIVED
			!worldChanged -> if (ticksSinceSend > NO_EFFECT_TICKS) Wait.NO_EFFECT else Wait.WAIT
			onSkyBlock && island != IslandType.NONE && island != IslandType.UNKNOWN ->
				if (islandTicks >= WRONG_ISLAND_TICKS) Wait.WRONG_ISLAND else Wait.WAIT
			ticksSinceSend <= LOCATION_TIMEOUT_TICKS -> Wait.WAIT
			onSkyBlock -> Wait.UNKNOWN_ISLAND
			else -> Wait.LEFT_SKYBLOCK
		}

	/**
	 * Ticks before the next `/warp` once [failedSends] sends of the trip failed, on top of Hypixel's transfer cooldown
	 * (which the trip waits out as well): doubling from [RETRY_BASE_TICKS] plus a random margin, so retries do not run
	 * into a rate limit on a fixed beat. Null once [MAX_SENDS] sends failed: the trip gives up.
	 */
	fun retryDelayTicks(failedSends: Int, random: Random = Random.Default): Int? {
		if (failedSends >= MAX_SENDS) return null
		val base = RETRY_BASE_TICKS shl (failedSends - 1).coerceIn(0, MAX_SENDS)
		return base + random.nextInt(RETRY_MARGIN_TICKS + 1)
	}

	/** Hypixel replies to a `/warp` that end the trip: sending it again cannot help. */
	enum class Reply { LOCKED, UNKNOWN_DESTINATION }

	/**
	 * A chat line received while a `/warp` to [target] is pending. Only lines that start the way Hypixel's own replies do
	 * match (player, party and guild chat start with a name or a channel), so a quoted line does not count. Other
	 * refusals ("too fast", the transfer cooldown) are not matched: they leave the warp without effect, which is sent
	 * again.
	 */
	fun reply(raw: String, target: Destination): Reply? {
		val text = FORMATTING.replace(raw, "").replace(WHITESPACE, " ").trim()
		return when {
			target.locked.containsMatchIn(text) -> Reply.LOCKED
			UNKNOWN_DESTINATION.containsMatchIn(text) -> Reply.UNKNOWN_DESTINATION
			else -> null
		}
	}

	/** Most `/warp` sends of one trip. */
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

	/** "Unknown destination! Check the Fast Travel menu to view options!" */
	private val UNKNOWN_DESTINATION = Regex("^Unknown destination\\b", RegexOption.IGNORE_CASE)
	private val FORMATTING = Regex("§.")
	private val WHITESPACE = Regex("\\s+")
}
