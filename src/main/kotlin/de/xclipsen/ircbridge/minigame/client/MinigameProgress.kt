package de.xclipsen.ircbridge.minigame.client

import de.xclipsen.ircbridge.minigame.core.Difficulty
import java.util.Locale

/**
 * Account-scoped minigame progress, persisted as `minigameProgress` in `players/<uuid>.json`. Gson maps the
 * fields directly, like the rest of BridgeConfig. Online stats live on the backend and are not stored here.
 */
class MinigameProgress {
	/** Results against the computer keyed by "<gameId>:<DIFFICULTY>". */
	@JvmField var computer: MutableMap<String, ComputerRecord> = mutableMapOf()

	/** Best solo results keyed by "<gameId>:<variant>"; higher or lower is better depending on the game. */
	@JvmField var soloBest: MutableMap<String, Long> = mutableMapOf()

	/** Names of recent online opponents, newest first, at most [MAX_RECENT_OPPONENTS]. */
	@JvmField var recentOpponents: MutableList<String> = mutableListOf()

	fun copy(): MinigameProgress = MinigameProgress().also {
		it.computer = computer.mapValues { entry -> entry.value.copy() }.toMutableMap()
		it.soloBest = soloBest.toMutableMap()
		it.recentOpponents = recentOpponents.toMutableList()
	}

	fun computerRecord(gameId: String, difficulty: Difficulty): ComputerRecord =
		computer[computerKey(gameId, difficulty)]?.copy() ?: ComputerRecord()

	/** Returns false (and records nothing) when [gameId] is not a valid id. */
	fun recordComputerResult(gameId: String, difficulty: Difficulty, outcome: SeatOutcome, nowMillis: Long): Boolean {
		if (!GAME_ID.matches(gameId)) return false
		val record = computer.getOrPut(computerKey(gameId, difficulty)) { ComputerRecord() }
		when (outcome) {
			SeatOutcome.WON -> {
				record.wins++
				record.streak++
				record.bestStreak = maxOf(record.bestStreak, record.streak)
			}
			SeatOutcome.LOST -> {
				record.losses++
				record.streak = 0
			}
			SeatOutcome.DRAW -> {
				record.draws++
				// Like the online stats (backend store.js): only consecutive wins count.
				record.streak = 0
			}
		}
		record.lastPlayedAt = nowMillis
		trimComputer()
		return true
	}

	fun bestSolo(gameId: String, variant: String): Long? = soloBest[soloKey(gameId, variant)]

	/**
	 * Keeps the better of the stored and the new score ([higherIsBetter] for points, false for times) and
	 * returns true when [score] is a new best.
	 */
	fun recordSoloScore(gameId: String, variant: String, score: Long, higherIsBetter: Boolean): Boolean {
		if (score < 0L || !GAME_ID.matches(gameId) || !VARIANT.matches(variant)) return false
		val key = soloKey(gameId, variant)
		val previous = soloBest[key]
		val better = previous == null || if (higherIsBetter) score > previous else score < previous
		if (!better) return false
		soloBest[key] = score
		while (soloBest.size > MAX_SOLO_ENTRIES) soloBest.remove(soloBest.keys.first { it != key })
		return true
	}

	/** Moves [name] to the front (case-insensitive dedupe); returns false for invalid names. */
	fun addRecentOpponent(name: String): Boolean {
		if (!PLAYER_NAME.matches(name)) return false
		recentOpponents.removeAll { it.equals(name, ignoreCase = true) }
		recentOpponents.add(0, name)
		while (recentOpponents.size > MAX_RECENT_OPPONENTS) recentOpponents.removeAt(recentOpponents.lastIndex)
		return true
	}

	private fun trimComputer() {
		if (computer.size <= MAX_COMPUTER_ENTRIES) return
		computer.entries.sortedBy { it.value.lastPlayedAt }
			.take(computer.size - MAX_COMPUTER_ENTRIES)
			.forEach { computer.remove(it.key) }
	}

	companion object {
		const val MAX_RECENT_OPPONENTS = 8
		private const val MAX_COMPUTER_ENTRIES = 128
		private const val MAX_SOLO_ENTRIES = 64
		private val GAME_ID = Regex("^[a-z0-9]{2,24}$")
		private val VARIANT = Regex("^[A-Za-z0-9_]{1,24}$")
		private val PLAYER_NAME = Regex("^[A-Za-z0-9_]{1,16}$")
		private val COMPUTER_KEY = Regex("^[a-z0-9]{2,24}:(EASY|NORMAL|HARD)$")
		private val SOLO_KEY = Regex("^[a-z0-9]{2,24}:[A-Za-z0-9_]{1,24}$")

		fun computerKey(gameId: String, difficulty: Difficulty): String = "$gameId:${difficulty.name}"

		fun soloKey(gameId: String, variant: String): String = "$gameId:$variant"

		/** Repairs data read from disk: unknown keys, negative counters, invalid names and oversized collections. */
		fun normalize(value: MinigameProgress?): MinigameProgress {
			val result = MinigameProgress()
			if (value == null) return result
			// Gson writes explicit JSON nulls into these non-null fields, so read them as nullable, untyped values.
			val computer: Map<*, *>? = value.computer
			val soloBest: Map<*, *>? = value.soloBest
			val opponents: List<*>? = value.recentOpponents
			computer.orEmpty().entries
				.mapNotNull { (key, record) -> if (key is String && record is ComputerRecord && COMPUTER_KEY.matches(key)) key to record else null }
				.sortedByDescending { it.second.lastPlayedAt }
				.take(MAX_COMPUTER_ENTRIES)
				.forEach { (key, record) -> result.computer[key] = record.normalized() }
			soloBest.orEmpty().entries
				.mapNotNull { (key, score) -> if (key is String && score is Long && score >= 0L && SOLO_KEY.matches(key)) key to score else null }
				.take(MAX_SOLO_ENTRIES)
				.forEach { (key, score) -> result.soloBest[key] = score }
			opponents.orEmpty()
				.filterIsInstance<String>()
				.filter(PLAYER_NAME::matches)
				.distinctBy { it.lowercase(Locale.ROOT) }
				.take(MAX_RECENT_OPPONENTS)
				.forEach(result.recentOpponents::add)
			return result
		}
	}
}

class ComputerRecord {
	@JvmField var wins: Int = 0
	@JvmField var losses: Int = 0
	@JvmField var draws: Int = 0
	/** Current win streak; a draw or a loss resets it, like the online stats. */
	@JvmField var streak: Int = 0
	@JvmField var bestStreak: Int = 0
	@JvmField var lastPlayedAt: Long = 0L

	val played: Int get() = wins + losses + draws

	fun copy(): ComputerRecord = ComputerRecord().also {
		it.wins = wins
		it.losses = losses
		it.draws = draws
		it.streak = streak
		it.bestStreak = bestStreak
		it.lastPlayedAt = lastPlayedAt
	}

	internal fun normalized(): ComputerRecord = copy().also {
		it.wins = wins.coerceAtLeast(0)
		it.losses = losses.coerceAtLeast(0)
		it.draws = draws.coerceAtLeast(0)
		it.streak = streak.coerceIn(0, it.wins)
		it.bestStreak = bestStreak.coerceIn(it.streak, it.wins)
		it.lastPlayedAt = lastPlayedAt.coerceAtLeast(0L)
	}
}
