package de.xclipsen.ircbridge.minigame.games.memory.logic

/**
 * Exact Memory odds when both players remember every card (after Zwick and Paterson, "The Memory Game", 1993).
 * Between turns, a perfect-memory position is fully described by the pairs left (n) and the known singles (k):
 * cards seen once whose partner is still unseen. Known pairs are always taken at once, so they never remain.
 *
 * Passing (flipping two known cards) is left out on purpose: two careful players could pass forever, and a
 * turn that starts with an unseen card always makes progress.
 */
internal object MemoryStrategy {
	private val maxPairs = MemoryLayout.entries.maxOf { it.pairs }

	/** values[n][k]: expected pairs the mover will collect minus the opponent's, from the start of a turn. */
	private val values: Array<DoubleArray> by lazy(::computeValues)

	fun turnValue(pairs: Int, knownSingles: Int): Double = values[pairs][knownSingles]

	/**
	 * The first card was new and its partner is unseen. True when the safe second flip (a known single: no
	 * chance, but only one new card for the opponent) beats gambling on another unseen card.
	 */
	fun prefersSafeSecondFlip(pairs: Int, knownSingles: Int, unseenCards: Int): Boolean {
		if (knownSingles < 1 || knownSingles + 1 > pairs || unseenCards < 1) return false
		return safeValue(values, pairs, knownSingles) > gambleValue(values, pairs, knownSingles, unseenCards) + EPSILON
	}

	private fun computeValues(): Array<DoubleArray> {
		val table = Array(maxPairs + 1) { DoubleArray(maxPairs + 1) }
		for (pairs in 1..maxPairs) {
			for (known in pairs downTo 0) {
				val unseen = 2 * pairs - known
				val unseenPairs = pairs - known
				var value = 0.0
				// The first unseen card is the partner of a known single: take the pair and continue.
				if (known > 0) value += known.toDouble() / unseen * (1 + table[pairs - 1][known - 1])
				if (unseenPairs > 0) {
					var second = gambleValue(table, pairs, known, unseen - 1)
					if (known > 0) second = maxOf(second, safeValue(table, pairs, known))
					value += 2.0 * unseenPairs / unseen * second
				}
				table[pairs][known] = value
			}
		}
		return table
	}

	/** Second flip on another of [unseen] cards, after a new first card while [known] other singles are known. */
	private fun gambleValue(table: Array<DoubleArray>, pairs: Int, known: Int, unseen: Int): Double {
		val afterPair = 1 + table[pairs - 1][known]
		// Lucky partner: score and continue. Partner of a known single: the opponent takes that pair instead.
		var value = (1.0 - known) / unseen * afterPair
		val bothNew = unseen - 1 - known
		if (bothNew > 0) value -= bothNew.toDouble() / unseen * table[pairs][known + 2]
		return value
	}

	/** Second flip on a known single: the turn passes and the opponent learns only the first card. */
	private fun safeValue(table: Array<DoubleArray>, pairs: Int, known: Int): Double = -table[pairs][known + 1]

	private const val EPSILON = 1e-9
}
