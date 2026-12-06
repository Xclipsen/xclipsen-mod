package de.xclipsen.ircbridge.minigame.games.memory.logic

import com.google.gson.JsonObject
import de.xclipsen.ircbridge.minigame.core.GameErrors
import de.xclipsen.ircbridge.minigame.core.GameOutcome
import de.xclipsen.ircbridge.minigame.core.GameRules
import de.xclipsen.ircbridge.minigame.core.hasExactKeys
import de.xclipsen.ircbridge.minigame.core.intOrNull
import de.xclipsen.ircbridge.minigame.core.jsonArrayOf
import de.xclipsen.ircbridge.minigame.core.jsonObjectOf
import kotlin.random.Random

/**
 * Memory with a hidden deck, mirrored by the backend engine `games/memory.js`. A turn flips two cards, one
 * action each. A pair stays face-up, scores and the same seat continues; a mismatch stays visible until the
 * other seat flips its next card.
 */
object MemoryRules : GameRules<MemoryState, MemoryAction> {
	override val id: String = "memory"

	override fun normalizeOptions(raw: JsonObject?): JsonObject? {
		if (raw == null || raw.size() == 0) return options(MemoryLayout.DEFAULT)
		if (!raw.hasExactKeys("pairs")) return null
		return raw.intOrNull("pairs")?.let(MemoryLayout::of)?.let(::options)
	}

	fun options(layout: MemoryLayout): JsonObject = jsonObjectOf("pairs" to layout.pairs)

	override fun initialState(options: JsonObject, startingSeat: Int, random: Random): MemoryState {
		val layout = options.intOrNull("pairs")?.let(MemoryLayout::of) ?: MemoryLayout.DEFAULT
		val deck = MutableList(layout.cards) { it / 2 }
		// Same Fisher-Yates walk as the backend's `shuffled`.
		for (index in deck.lastIndex downTo 1) {
			val other = random.nextInt(index + 1)
			deck[index] = deck[other].also { deck[other] = deck[index] }
		}
		return MemoryState(
			layout = layout,
			startingSeat = startingSeat,
			turn = startingSeat,
			deck = deck,
			matchedBy = List(layout.cards) { -1 },
			revealed = emptyList(),
			flips = 0,
			seenAt = List(layout.cards) { -1 },
			lastPair = null,
		)
	}

	override fun actors(state: MemoryState): List<Int> = if (isFinished(state)) emptyList() else listOf(state.turn)

	override fun legalActions(state: MemoryState, seat: Int): List<MemoryAction> {
		if (seat !in actors(state)) return emptyList()
		val pending = state.pendingCard
		return state.deck.indices.filter { state.matchedBy[it] == -1 && it != pending }.map(::MemoryAction)
	}

	override fun validate(state: MemoryState, seat: Int, action: MemoryAction): String? = when {
		isFinished(state) -> GameErrors.GAME_OVER
		seat !in actors(state) -> GameErrors.NOT_YOUR_TURN
		action.card !in state.deck.indices -> GameErrors.INVALID_ACTION
		state.matchedBy[action.card] != -1 || action.card == state.pendingCard -> GameErrors.ILLEGAL_MOVE
		else -> null
	}

	override fun apply(state: MemoryState, seat: Int, action: MemoryAction): MemoryState {
		val card = action.card
		val seenAt = state.seenAt.toMutableList().also { it[card] = state.flips }
		val flipped = state.copy(seenAt = seenAt, flips = state.flips + 1)
		// First card of the turn: a mismatched pair still on display turns face-down now.
		val first = state.pendingCard ?: return flipped.copy(revealed = listOf(card))
		val matched = state.deck[first] == state.deck[card]
		val pair = MemoryPair(seat, first, card, matched)
		if (!matched) return flipped.copy(revealed = listOf(first, card), turn = 1 - seat, lastPair = pair)
		val matchedBy = state.matchedBy.toMutableList().also {
			it[first] = seat
			it[card] = seat
		}
		return flipped.copy(matchedBy = matchedBy, revealed = emptyList(), lastPair = pair)
	}

	private fun isFinished(state: MemoryState): Boolean = state.matchedBy.none { it == -1 }

	override fun outcome(state: MemoryState): GameOutcome? {
		if (!isFinished(state)) return null
		val (first, second) = state.scores()
		if (first == second) return GameOutcome(null, true, "draw", null)
		val winner = if (first > second) 0 else 1
		return GameOutcome(winner, false, "win", jsonArrayOf(state.matchedBy.indices.filter { state.matchedBy[it] == winner }))
	}

	/** Everything on the table is public, so every seat and spectators get the same view; face-down cards are -1. */
	override fun view(state: MemoryState, seat: Int?): JsonObject = jsonObjectOf(
		"turn" to if (isFinished(state)) null else state.turn,
		"cols" to state.layout.cols,
		"rows" to state.layout.rows,
		"cards" to state.deck.indices.map { if (state.isFaceUp(it)) state.deck[it] else -1 },
		"matchedBy" to state.matchedBy,
		"revealed" to state.revealed,
		"scores" to state.scores(),
		"lastPair" to state.lastPair?.let {
			jsonObjectOf("seat" to it.seat, "cards" to listOf(it.first, it.second), "matched" to it.matched)
		},
	)

	override fun encode(state: MemoryState): String = listOf(
		"memory",
		"pairs=${state.layout.pairs}",
		"start=${state.startingSeat}",
		"turn=${state.turn}",
		"deck=${state.deck.joinToString("") { it.toString(36) }}",
		"matched=${state.matchedBy.joinToString("") { if (it == -1) "." else it.toString() }}",
		"revealed=${if (state.revealed.isEmpty()) "-" else state.revealed.joinToString(",")}",
		"flips=${state.flips}",
		"seen=${state.seenAt.joinToString(",")}",
		"last=${state.lastPair?.let { "${it.seat}:${it.first},${it.second}:${if (it.matched) 'y' else 'n'}" } ?: "-"}",
	).joinToString(";")

	override fun decode(encoded: String): MemoryState {
		require(encoded.startsWith("memory;")) { "Not a Memory state: $encoded" }
		val fields = encoded.split(';').drop(1).associate { it.substringBefore('=') to it.substringAfter('=') }
		val layout = requireNotNull(MemoryLayout.of(fields.getValue("pairs").toInt())) { "Unsupported Memory size: $encoded" }
		val revealed = fields.getValue("revealed")
		val state = MemoryState(
			layout = layout,
			startingSeat = fields.getValue("start").toInt(),
			turn = fields.getValue("turn").toInt(),
			deck = fields.getValue("deck").map { it.digitToInt(36) },
			matchedBy = fields.getValue("matched").map { if (it == '.') -1 else it.digitToInt() },
			revealed = if (revealed == "-") emptyList() else revealed.split(',').map(String::toInt),
			flips = fields.getValue("flips").toInt(),
			seenAt = fields.getValue("seen").split(',').map(String::toInt),
			lastPair = decodeLastPair(fields.getValue("last")),
		)
		require(listOf(state.deck, state.matchedBy, state.seenAt).all { it.size == layout.cards }) { "Corrupt Memory state: $encoded" }
		return state
	}

	private fun decodeLastPair(text: String): MemoryPair? {
		if (text == "-") return null
		val (seat, cards, matched) = text.split(':')
		val (first, second) = cards.split(',').map(String::toInt)
		return MemoryPair(seat.toInt(), first, second, matched == "y")
	}

	override fun actionToJson(action: MemoryAction): JsonObject = jsonObjectOf("card" to action.card)

	override fun actionFromJson(json: JsonObject): MemoryAction? {
		if (!json.hasExactKeys("card")) return null
		val card = json.intOrNull("card") ?: return null
		return if (card in 0 until MemoryLayout.MAX_CARDS) MemoryAction(card) else null
	}
}
