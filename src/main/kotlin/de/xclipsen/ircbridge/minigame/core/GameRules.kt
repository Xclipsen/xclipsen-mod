package de.xclipsen.ircbridge.minigame.core

import com.google.gson.JsonElement
import com.google.gson.JsonObject
import kotlin.random.Random

/*
 * Pure game contracts shared by every versus minigame. Nothing in `minigame.core` or `games.*.logic`
 * may import Minecraft, Mojang or Fabric classes: these files are unit tested without the game and
 * mirror the backend's JS engines (docs/minigames.md, section 3). Seats are 0 and 1.
 */

/** Result of a finished game. [highlight] is game specific (for example the winning line) and JSON compatible. */
data class GameOutcome(
	val winnerSeat: Int?,
	val draw: Boolean,
	val reason: String,
	val highlight: JsonElement? = null,
)

enum class Difficulty(val label: String, val budgetMillis: Long) {
	EASY("Easy", 150L),
	NORMAL("Normal", 400L),
	HARD("Hard", 1_200L),
}

/**
 * Wall-clock budget for one AI decision; search loops poll [expired] and return their best result so far.
 * A budget made with [cancelledWhen] also expires as soon as its check returns true, so a search whose game was
 * resigned, restarted or closed stops at its next poll instead of using the whole budget.
 */
class AiBudget private constructor(private val deadlineNanos: Long, private val cancelCheck: (() -> Boolean)? = null) {
	/** True once [cancelledWhen]'s check returned true; the deadline does not matter then. */
	val cancelled: Boolean get() = cancelCheck?.invoke() == true

	fun expired(): Boolean = System.nanoTime() >= deadlineNanos || cancelled

	fun remainingMillis(): Long = if (cancelled) 0L else ((deadlineNanos - System.nanoTime()) / 1_000_000L).coerceAtLeast(0L)

	/** The same deadline, additionally cut short when [check] returns true (it is polled from the search thread). */
	fun cancelledWhen(check: () -> Boolean): AiBudget {
		val previous = cancelCheck ?: return AiBudget(deadlineNanos, check)
		return AiBudget(deadlineNanos) { previous() || check() }
	}

	companion object {
		fun millis(millis: Long): AiBudget = AiBudget(System.nanoTime() + millis.coerceAtLeast(1L) * 1_000_000L)
		fun of(difficulty: Difficulty): AiBudget = millis(difficulty.budgetMillis)
		fun unlimited(): AiBudget = AiBudget(Long.MAX_VALUE)
	}
}

/**
 * Rules of one versus game. Implementations are stateless objects; states are immutable values.
 * Every method must behave exactly like the JS engine with the same id (checked by conformance fixtures).
 */
interface GameRules<S : Any, A : Any> {
	val id: String

	/** Normalised options or null when [raw] is invalid; null/empty [raw] means defaults. */
	fun normalizeOptions(raw: JsonObject?): JsonObject?

	fun initialState(options: JsonObject, startingSeat: Int, random: Random): S

	/** Seats allowed to act now in ascending order; empty once the game is over. */
	fun actors(state: S): List<Int>

	/** Every legal action of [seat], or null when the set is not enumerable (then [randomAction] must be overridden). */
	fun legalActions(state: S, seat: Int): List<A>?

	fun randomAction(state: S, seat: Int, random: Random): A? = legalActions(state, seat)?.randomOrNull(random)

	/** Null when [action] is legal for [seat], else an error code (docs/minigames.md, section 3.4). */
	fun validate(state: S, seat: Int, action: A): String?

	/** Applies a validated action and returns the next state. */
	fun apply(state: S, seat: Int, action: A): S

	fun outcome(state: S): GameOutcome?

	/** The JSON view [seat] (or a spectator for null) may see; must hide everything else. */
	fun view(state: S, seat: Int?): JsonObject

	/** Deterministic, lossless encoding of the full state, identical to the JS engine's `encode`. */
	fun encode(state: S): String

	fun decode(encoded: String): S

	fun actionToJson(action: A): JsonObject

	/** Parses an action, or returns null when it is malformed (wrong keys, types or ranges). */
	fun actionFromJson(json: JsonObject): A?

	/**
	 * Error code for a [seat] that is not among the actors of a running game; [check] returns it before the action
	 * is parsed. Games whose JS engine reports a more specific code here (Rock Paper Scissors: `already_chosen`)
	 * override it, so both sides answer the same action with the same code.
	 */
	fun inactiveSeatError(state: S, seat: Int): String = GameErrors.NOT_YOUR_TURN
}

/**
 * Validates a JSON action in the documented order: game_over, not_your_turn (or the game's
 * [GameRules.inactiveSeatError]), invalid_action, then the game's own checks.
 */
fun <S : Any, A : Any> GameRules<S, A>.check(state: S, seat: Int, json: JsonObject): String? {
	if (outcome(state) != null) return GameErrors.GAME_OVER
	if (seat !in actors(state)) return inactiveSeatError(state, seat)
	val action = actionFromJson(json) ?: return GameErrors.INVALID_ACTION
	return validate(state, seat, action)
}

object GameErrors {
	const val GAME_OVER = "game_over"
	const val NOT_YOUR_TURN = "not_your_turn"
	const val INVALID_ACTION = "invalid_action"
	const val ILLEGAL_MOVE = "illegal_move"

	fun describe(code: String): String = when (code) {
		GAME_OVER -> "The game is already over."
		NOT_YOUR_TURN -> "It is not your turn."
		INVALID_ACTION -> "That action is not valid."
		ILLEGAL_MOVE -> "That move is not allowed."
		else -> code.replace('_', ' ').replaceFirstChar(Char::uppercaseChar) + "."
	}
}

/** Chooses actions for the computer opponent. */
interface GameAi<S : Any, A : Any> {
	/**
	 * Returns a legal action for [seat]. Runs on the AI worker thread, so it may compute, but must
	 * respect [budget]. It must only use information [seat] could see (no peeking at hidden cards or ships).
	 */
	fun chooseAction(state: S, seat: Int, difficulty: Difficulty, random: Random, budget: AiBudget): A
}
