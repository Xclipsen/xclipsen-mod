package de.xclipsen.ircbridge.minigame.games.memory.logic

/** Supported table sizes (option `pairs`); cards are `row * cols + col`, row 0 at the top. */
enum class MemoryLayout(val pairs: Int, val cols: Int, val rows: Int) {
	SMALL(8, 4, 4),
	MEDIUM(12, 6, 4),
	LARGE(18, 6, 6);

	val cards: Int get() = pairs * 2

	companion object {
		val DEFAULT: MemoryLayout = MEDIUM
		val MAX_CARDS: Int = entries.maxOf { it.cards }

		fun of(pairs: Int): MemoryLayout? = entries.firstOrNull { it.pairs == pairs }
	}
}

/** One completed two-card turn of [seat], cards in flip order. */
data class MemoryPair(val seat: Int, val first: Int, val second: Int, val matched: Boolean)

data class MemoryState(
	val layout: MemoryLayout,
	val startingSeat: Int,
	val turn: Int,
	/** Value of every card; hidden information except for face-up cards. */
	val deck: List<Int>,
	/** Seat that matched each card, -1 while it is still in play. */
	val matchedBy: List<Int>,
	/** Face-up unmatched cards: none, the first card of the running turn, or a mismatched pair on display until the next flip. */
	val revealed: List<Int>,
	/** Cards flipped so far. */
	val flips: Int,
	/** Flip number at which each card was last face-up, -1 if never: public history, not part of any view. */
	val seenAt: List<Int>,
	val lastPair: MemoryPair?,
) {
	/** The first card of the running turn, or null when the seat to move flips its first card next. */
	val pendingCard: Int? get() = revealed.singleOrNull()

	fun isFaceUp(card: Int): Boolean = matchedBy[card] != -1 || card in revealed

	fun scores(): List<Int> = listOf(matchedBy.count { it == 0 } / 2, matchedBy.count { it == 1 } / 2)

	fun pairsLeft(): Int = matchedBy.count { it == -1 } / 2
}

data class MemoryAction(val card: Int)
