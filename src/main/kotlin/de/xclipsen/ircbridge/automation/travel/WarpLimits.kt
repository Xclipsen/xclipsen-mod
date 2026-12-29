package de.xclipsen.ircbridge.automation.travel

/**
 * When a bot may send a `/warp`, one for the whole client: a new trip or another bot starts with what the last one left.
 * The clock is `System.currentTimeMillis`. Pure.
 */
internal class WarpLimits {
	enum class Kind {
		/** The shortcut of a trip. */
		TRIP,

		/** The way out of being stuck for good: it does not wait for the last trip warp. */
		STUCK,

		/** The same command once more after no answer: the first one is no warp to keep a distance to. */
		RETRY,

		/** The way to another island ([IslandTrip]): no quota, a bot has to get there. */
		ISLAND,
	}

	/** What the player is doing right now. Times are of the last one, [NEVER] without one. */
	class Situation(
		val screenOpen: Boolean = false,
		val itemOnCursor: Boolean = false,
		val riding: Boolean = false,
		val hostileNear: Boolean = false,
		val lastFightMs: Long = NEVER,
		val lastCommandMs: Long = NEVER,
	)

	/** The last warp command of anyone: a bot, the player, another mod. Earlier after [onNoWarp]. */
	var lastWarpMs = NEVER
		private set
	/** The last warp of a trip Hypixel accepted. */
	var lastTripWarpMs = NEVER
		private set
	var lastStuckMs = NEVER
		private set
	var pausedUntilMs = NEVER
		private set
	/** The bots' last [PER_HOUR] warp commands, newest last. */
	private val sent = ArrayDeque<Long>()

	fun onWarpCommand(now: Long) {
		lastWarpMs = now
	}

	/** A bot sent a warp command. */
	fun onBotSent(now: Long) {
		lastWarpMs = now
		sent += now
		if (sent.size > PER_HOUR) sent.removeFirst()
	}

	/** Hypixel's answer to the last one: there is no such warp for the player, so nothing moved and the next destination can follow soon. */
	fun onNoWarp(now: Long) {
		lastWarpMs = minOf(lastWarpMs, now - WARP_GAP_MS + NO_WARP_GAP_MS)
	}

	fun onTripWarp(now: Long) {
		lastTripWarpMs = now
	}

	fun onStuckWarp(now: Long) {
		lastStuckMs = now
	}

	/** Hypixel turned a warp down for a reason of its own: none for [PAUSE_MS]. */
	fun pause(now: Long) {
		pausedUntilMs = now + PAUSE_MS
	}

	/**
	 * Why no warp may be sent at [now], or null. The [situation] is only read when the last warps allow one. [heldMs]: so long it
	 * has held an [Kind.ISLAND] warp back; a mob that only stands there does so for [NEAR_MS] at most.
	 */
	fun blocker(now: Long, kind: Kind, heldMs: Long = 0L, situation: () -> Situation): String? =
		times(now, kind).firstOrNull { now < it.second }?.first ?: situation().let {
			when {
				it.screenOpen -> "an open screen"
				it.itemOnCursor -> "an item on the cursor"
				it.riding -> "riding"
				it.hostileNear && (kind != Kind.ISLAND || heldMs < NEAR_MS) -> "a hostile mob within ${HOSTILE_RANGE.toInt()} blocks"
				now < it.lastFightMs + FIGHT_MS -> "a fight"
				now < it.lastCommandMs + COMMAND_GAP_MS -> "the gap after the last command"
				else -> null
			}
		}

	/** Milliseconds until the warps already sent allow another one of [kind]. */
	fun waitMs(now: Long, kind: Kind): Long = times(now, kind).maxOf { it.second - now }.coerceAtLeast(0L)

	fun sentWithin(now: Long, ms: Long): Int = sent.count { now - it < ms }

	/** What the last warps block, each with the time it ends. */
	private fun times(now: Long, kind: Kind): List<Pair<String, Long>> = listOf(
		"the gap after the last warp" to if (kind == Kind.RETRY) now else lastWarpMs + WARP_GAP_MS,
		"the gap after the last trip warp" to if (kind == Kind.TRIP) lastTripWarpMs + TRIP_GAP_MS else now,
		"the pause after a refusal" to pausedUntilMs,
		"$PER_FEW warps in ${FEW_MS / 60_000} minutes" to if (kind == Kind.ISLAND) now else quotaEnds(PER_FEW, FEW_MS),
		"$PER_HOUR warps in an hour" to if (kind == Kind.ISLAND) now else quotaEnds(PER_HOUR, HOUR_MS),
	)

	/** When the [count]-th newest warp is [ms] old, so that there are fewer than [count] in that time. */
	private fun quotaEnds(count: Int, ms: Long): Long = if (sent.size < count) NEVER else sent[sent.size - count] + ms

	companion object {
		/** Long past, but safe to add to. */
		const val NEVER = Long.MIN_VALUE / 2
		const val HOSTILE_RANGE = 8.0

		/** A mob's name tag ("[Lv50] Goblin 200/200❤"); the tags of NPCs, players and pets show no health. */
		fun isMobTag(name: String?): Boolean = name != null && '❤' in name

		const val FIGHT_MS = 8_000L
		const val NEAR_MS = 10_000L
		const val COMMAND_GAP_MS = 1_000L
		const val WARP_GAP_MS = 5_000L
		const val NO_WARP_GAP_MS = 1_500L
		const val TRIP_GAP_MS = 30_000L
		const val PAUSE_MS = 60_000L
		const val PER_FEW = 4
		const val FEW_MS = 5 * 60_000L
		const val PER_HOUR = 20
		const val HOUR_MS = 60 * 60_000L
	}
}
