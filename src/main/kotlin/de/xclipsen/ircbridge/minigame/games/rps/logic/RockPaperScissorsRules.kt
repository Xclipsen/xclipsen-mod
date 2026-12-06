package de.xclipsen.ircbridge.minigame.games.rps.logic

import com.google.gson.JsonObject
import de.xclipsen.ircbridge.minigame.core.GameErrors
import de.xclipsen.ircbridge.minigame.core.GameOutcome
import de.xclipsen.ircbridge.minigame.core.GameRules
import de.xclipsen.ircbridge.minigame.core.hasExactKeys
import de.xclipsen.ircbridge.minigame.core.intOrNull
import de.xclipsen.ircbridge.minigame.core.jsonObjectOf
import de.xclipsen.ircbridge.minigame.core.stringOrNull
import kotlin.random.Random

/** Each choice beats the one declared before it: paper beats rock, scissors beat paper, rock beats scissors. */
enum class RpsChoice(val id: String, val code: Char) {
	ROCK("rock", 'r'),
	PAPER("paper", 'p'),
	SCISSORS("scissors", 's');

	/** The choice that beats this one. */
	val counter: RpsChoice get() = entries[(ordinal + 1) % 3]

	fun beats(other: RpsChoice): Boolean = (ordinal - other.ordinal + 3) % 3 == 1

	companion object {
		fun fromId(id: String): RpsChoice? = entries.firstOrNull { it.id == id }

		fun fromCode(code: Char): RpsChoice = requireNotNull(entries.firstOrNull { it.code == code }) { "Unknown choice code $code" }
	}
}

/** A resolved round; [winner] is null for a tie. */
data class RpsRound(val seat0: RpsChoice, val seat1: RpsChoice) {
	operator fun get(seat: Int): RpsChoice = if (seat == 0) seat0 else seat1

	val winner: Int?
		get() = when {
			seat0.beats(seat1) -> 0
			seat1.beats(seat0) -> 1
			else -> null
		}
}

data class RockPaperScissorsState(
	val winsNeeded: Int,
	/** Resolved rounds so far, ties included. */
	val round: Int,
	val scores: List<Int>,
	/** Locked-in choices of the running round; hidden from the other seat until both chose. */
	val choices: List<RpsChoice?>,
	/** The last [RockPaperScissorsRules.HISTORY_LIMIT] resolved rounds, oldest first. */
	val history: List<RpsRound>,
)

data class RockPaperScissorsAction(val choice: RpsChoice)

/**
 * Rock Paper Scissors, first to `winsNeeded` points, mirrored by the backend engine `games/rps.js`. Both
 * seats choose simultaneously; the round resolves once both chose and a tie scores nobody.
 */
object RockPaperScissorsRules : GameRules<RockPaperScissorsState, RockPaperScissorsAction> {
	override val id: String = "rps"

	const val DEFAULT_WINS_NEEDED = 3
	val WINS_NEEDED_CHOICES: List<Int> = listOf(2, 3, 4)

	/** Ties can repeat without end; keeping only recent rounds bounds the state and the view. */
	const val HISTORY_LIMIT = 50

	/** A seat tried to choose twice in one round. */
	const val ALREADY_CHOSEN = "already_chosen"

	private const val NO_CHOICE = '-'

	override fun normalizeOptions(raw: JsonObject?): JsonObject? {
		if (raw == null || raw.size() == 0) return options(DEFAULT_WINS_NEEDED)
		if (!raw.hasExactKeys("winsNeeded")) return null
		return raw.intOrNull("winsNeeded")?.takeIf { it in WINS_NEEDED_CHOICES }?.let(::options)
	}

	fun options(winsNeeded: Int): JsonObject = jsonObjectOf("winsNeeded" to winsNeeded)

	// The starting seat has no meaning here: both seats always choose at the same time.
	override fun initialState(options: JsonObject, startingSeat: Int, random: Random): RockPaperScissorsState =
		RockPaperScissorsState(
			winsNeeded = options.intOrNull("winsNeeded")?.takeIf { it in WINS_NEEDED_CHOICES } ?: DEFAULT_WINS_NEEDED,
			round = 0,
			scores = listOf(0, 0),
			choices = listOf(null, null),
			history = emptyList(),
		)

	override fun actors(state: RockPaperScissorsState): List<Int> =
		if (isFinished(state)) emptyList() else (0..1).filter { state.choices[it] == null }

	override fun legalActions(state: RockPaperScissorsState, seat: Int): List<RockPaperScissorsAction> =
		if (seat in actors(state)) RpsChoice.entries.map(::RockPaperScissorsAction) else emptyList()

	// Mirrors the backend: a seat that already chose gets `already_chosen` instead of the generic `not_your_turn`,
	// before the action is even parsed (rps.js checks it first, so `{"bogus":1}` gets it too).
	override fun inactiveSeatError(state: RockPaperScissorsState, seat: Int): String =
		if (seat in 0..1 && state.choices[seat] != null) ALREADY_CHOSEN else GameErrors.NOT_YOUR_TURN

	override fun validate(state: RockPaperScissorsState, seat: Int, action: RockPaperScissorsAction): String? = when {
		isFinished(state) -> GameErrors.GAME_OVER
		seat !in actors(state) -> inactiveSeatError(state, seat)
		else -> null
	}

	override fun apply(state: RockPaperScissorsState, seat: Int, action: RockPaperScissorsAction): RockPaperScissorsState {
		val choices = state.choices.toMutableList().also { it[seat] = action.choice }
		val first = choices[0]
		val second = choices[1]
		if (first == null || second == null) return state.copy(choices = choices)
		val played = RpsRound(first, second)
		val scores = state.scores.toMutableList()
		played.winner?.let { scores[it]++ }
		return state.copy(
			round = state.round + 1,
			scores = scores,
			choices = listOf(null, null),
			history = (state.history + played).takeLast(HISTORY_LIMIT),
		)
	}

	private fun winnerOf(state: RockPaperScissorsState): Int? = (0..1).firstOrNull { state.scores[it] >= state.winsNeeded }

	private fun isFinished(state: RockPaperScissorsState): Boolean = winnerOf(state) != null

	override fun outcome(state: RockPaperScissorsState): GameOutcome? =
		winnerOf(state)?.let { GameOutcome(it, false, "win", null) }

	/** `chosen` only says whether a seat has locked in; `yourChoice` is the viewer's own pending choice. */
	override fun view(state: RockPaperScissorsState, seat: Int?): JsonObject = jsonObjectOf(
		"turn" to null,
		"round" to state.round + if (isFinished(state)) 0 else 1,
		"scores" to state.scores,
		"chosen" to state.choices.map { it != null },
		"yourChoice" to seat?.let { state.choices.getOrNull(it)?.id },
		"history" to state.history.map { jsonObjectOf("choices" to listOf(it.seat0.id, it.seat1.id), "winner" to it.winner) },
		"winsNeeded" to state.winsNeeded,
	)

	override fun encode(state: RockPaperScissorsState): String = listOf(
		"rps",
		"wins=${state.winsNeeded}",
		"round=${state.round}",
		"scores=${state.scores.joinToString(",")}",
		"choices=${state.choices.joinToString("") { (it?.code ?: NO_CHOICE).toString() }}",
		"history=${if (state.history.isEmpty()) "-" else state.history.joinToString(",") { "${it.seat0.code}${it.seat1.code}" }}",
	).joinToString(";")

	override fun decode(encoded: String): RockPaperScissorsState {
		require(encoded.startsWith("rps;")) { "Not a Rock Paper Scissors state: $encoded" }
		val fields = encoded.split(';').drop(1).associate { it.substringBefore('=') to it.substringAfter('=') }
		val scores = fields.getValue("scores").split(',').map(String::toInt)
		val choices = fields.getValue("choices").map { if (it == NO_CHOICE) null else RpsChoice.fromCode(it) }
		val history = fields.getValue("history").takeUnless { it == "-" }?.split(',')?.map { pair ->
			require(pair.length == 2) { "Corrupt Rock Paper Scissors round: $pair" }
			RpsRound(RpsChoice.fromCode(pair[0]), RpsChoice.fromCode(pair[1]))
		}.orEmpty()
		require(scores.size == 2 && choices.size == 2 && history.size <= HISTORY_LIMIT) { "Corrupt Rock Paper Scissors state: $encoded" }
		return RockPaperScissorsState(fields.getValue("wins").toInt(), fields.getValue("round").toInt(), scores, choices, history)
	}

	override fun actionToJson(action: RockPaperScissorsAction): JsonObject = jsonObjectOf("choice" to action.choice.id)

	override fun actionFromJson(json: JsonObject): RockPaperScissorsAction? {
		if (!json.hasExactKeys("choice")) return null
		return json.stringOrNull("choice")?.let(RpsChoice::fromId)?.let(::RockPaperScissorsAction)
	}
}
