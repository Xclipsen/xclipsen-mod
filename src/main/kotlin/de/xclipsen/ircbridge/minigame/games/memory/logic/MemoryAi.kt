package de.xclipsen.ircbridge.minigame.games.memory.logic

import de.xclipsen.ircbridge.minigame.core.AiBudget
import de.xclipsen.ircbridge.minigame.core.Difficulty
import de.xclipsen.ircbridge.minigame.core.GameAi
import kotlin.math.exp
import kotlin.random.Random

/**
 * Computer opponent with a modelled memory: it recalls a face-down card it has seen with the chance
 * `exp(-flipsAgo / span)`. Easy keeps little more than the last few flips, Normal most of the last thirty, Hard
 * remembers everything and, after a new first card, weighs gambling on a second unseen card against the safe
 * play with the exact odds of [MemoryStrategy] (worth about 60 % wins against perfect memory without it).
 * Every level takes a pair it recalls.
 *
 * It only reads values of cards that have been face-up ([MemoryState.seenAt]), never the hidden deck.
 */
object MemoryAi : GameAi<MemoryState, MemoryAction> {
	private const val UNKNOWN = -1
	private const val EASY_MEMORY_SPAN = 6.0
	private const val NORMAL_MEMORY_SPAN = 30.0

	override fun chooseAction(state: MemoryState, seat: Int, difficulty: Difficulty, random: Random, budget: AiBudget): MemoryAction {
		require(seat in MemoryRules.actors(state)) { "Seat $seat cannot flip a card in this Memory state" }
		val recalled = recall(state, difficulty, random)
		val first = state.pendingCard
		val card = (if (first == null) firstFlip(state, recalled, random) else secondFlip(state, first, recalled, difficulty, random))
			?: MemoryRules.legalActions(state, seat).random(random).card
		return MemoryAction(card)
	}

	/** The value a card showed while it was face-up; refuses cards nobody has seen. */
	private fun shownValue(state: MemoryState, card: Int): Int {
		check(state.seenAt[card] >= 0) { "Card $card has never been face-up" }
		return state.deck[card]
	}

	/** Recalled value per card in play, [UNKNOWN] for unseen or forgotten ones. Face-up cards are always known. */
	private fun recall(state: MemoryState, difficulty: Difficulty, random: Random): IntArray {
		val lastFlip = state.flips - 1
		return IntArray(state.deck.size) { card ->
			val seen = state.seenAt[card]
			when {
				seen < 0 || !inPlay(state, card) -> UNKNOWN
				card in state.revealed || remembers(difficulty, lastFlip - seen, random) -> shownValue(state, card)
				else -> UNKNOWN
			}
		}
	}

	private fun remembers(difficulty: Difficulty, flipsAgo: Int, random: Random): Boolean = when (difficulty) {
		Difficulty.EASY -> random.nextDouble() < exp(-flipsAgo / EASY_MEMORY_SPAN)
		Difficulty.NORMAL -> random.nextDouble() < exp(-flipsAgo / NORMAL_MEMORY_SPAN)
		Difficulty.HARD -> true
	}

	private fun inPlay(state: MemoryState, card: Int): Boolean = state.matchedBy[card] == -1

	private fun firstFlip(state: MemoryState, recalled: IntArray, random: Random): Int? {
		val firstOfValue = IntArray(state.layout.pairs) { UNKNOWN }
		val pairStarts = ArrayList<Int>()
		for (card in recalled.indices) {
			val value = recalled[card]
			if (value == UNKNOWN) continue
			if (firstOfValue[value] == UNKNOWN) firstOfValue[value] = card else pairStarts += firstOfValue[value]
		}
		return pairStarts.randomOrNull(random) ?: unknownCards(state, recalled, except = UNKNOWN).randomOrNull(random)
	}

	private fun secondFlip(state: MemoryState, first: Int, recalled: IntArray, difficulty: Difficulty, random: Random): Int? {
		val value = shownValue(state, first)
		recalled.indices.firstOrNull { it != first && recalled[it] == value }?.let { return it }
		val unknown = unknownCards(state, recalled, except = first)
		if (difficulty == Difficulty.HARD) {
			val singles = recalled.indices.filter { it != first && recalled[it] != UNKNOWN }
			if (MemoryStrategy.prefersSafeSecondFlip(state.pairsLeft(), singles.size, unknown.size)) return singles.random(random)
		}
		return unknown.randomOrNull(random)
	}

	private fun unknownCards(state: MemoryState, recalled: IntArray, except: Int): List<Int> =
		recalled.indices.filter { it != except && recalled[it] == UNKNOWN && inPlay(state, it) }
}
