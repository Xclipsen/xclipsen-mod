package de.xclipsen.ircbridge.minigame.games.memory

import com.google.gson.JsonObject
import de.xclipsen.ircbridge.minigame.client.MatchSnapshot
import de.xclipsen.ircbridge.minigame.games.memory.logic.MemoryLayout
import de.xclipsen.ircbridge.minigame.ui.ViewCache
import de.xclipsen.ircbridge.minigame.ui.ViewJson

/**
 * The parsed Memory view (docs/minigames.md, section 5). Every seat sees the same table: [cards] holds the value of
 * each face-up card (matched or revealed) and -1 for face-down ones, [matchedBy] the seat that took each card.
 * Malformed input never throws; missing values fall back to an empty default table.
 */
internal class MemoryView(
	val cols: Int,
	val rows: Int,
	val cards: IntArray,
	val matchedBy: IntArray,
	/** Face-up unmatched cards in flip order: none, the first card of the running turn, or a mismatch on display. */
	val revealed: IntArray,
	/** The seat flipping next, -1 once the game is over. */
	val turn: Int,
	/** The most recent completed two-card turn; it stays until the next one completes. */
	val lastPair: FlipPair?,
	/** The card of an optimistic online flip awaiting confirmation, -1 without one. */
	val pendingCard: Int,
	/** The winner's cards once the game is decided on the table. */
	val highlighted: BooleanArray,
) {
	class FlipPair(val seat: Int, val first: Int, val second: Int, val matched: Boolean) {
		fun sameAs(other: FlipPair?): Boolean =
			other != null && other.seat == seat && other.first == first && other.second == second && other.matched == matched

		operator fun contains(card: Int): Boolean = card == first || card == second
	}

	val count: Int get() = cards.size

	/** The first card of the running turn, or -1 when the next flip starts a turn. */
	val firstCard: Int get() = if (revealed.size == 1) revealed[0] else -1

	/** A mismatched pair is still face-up; it turns face-down with the next flip. */
	val showsMismatch: Boolean get() = revealed.size == 2

	/** True when [card] may be flipped now: still in play and not the first card of the running turn. */
	fun isLegal(card: Int): Boolean = card in 0 until count && matchedBy[card] < 0 && card != firstCard

	companion object {
		/** Sides beyond the engine's 6×6 are accepted so a newer server's larger table still renders. */
		const val MAX_SIDE = 8

		private val cache = ViewCache(::parse)

		fun of(snapshot: MatchSnapshot): MemoryView = cache.get(snapshot)

		fun parse(snapshot: MatchSnapshot): MemoryView {
			val view = snapshot.view
			val cols = ViewJson.int(view, "cols")?.takeIf { it in 1..MAX_SIDE } ?: MemoryLayout.DEFAULT.cols
			val rows = ViewJson.int(view, "rows")?.takeIf { it in 1..MAX_SIDE } ?: MemoryLayout.DEFAULT.rows
			val count = cols * rows
			val rawCards = ViewJson.ints(view, "cards")
			val cards = IntArray(count) { card -> rawCards?.getOrNull(card)?.takeIf { it >= 0 } ?: -1 }
			val rawMatched = ViewJson.ints(view, "matchedBy")
			val matchedBy = IntArray(count) { card -> rawMatched?.getOrNull(card)?.takeIf { it == 0 || it == 1 } ?: -1 }
			val revealed = ViewJson.ints(view, "revealed")
				?.filter { it in 0 until count && matchedBy[it] < 0 }
				?.distinct()
				?.take(2)
				?.toIntArray()
				?: IntArray(0)
			val highlighted = BooleanArray(count)
			ViewJson.ints(snapshot.result?.highlight)?.forEach { if (it in 0 until count) highlighted[it] = true }
			return MemoryView(
				cols = cols,
				rows = rows,
				cards = cards,
				matchedBy = matchedBy,
				revealed = revealed,
				turn = ViewJson.int(view, "turn")?.takeIf { it == 0 || it == 1 } ?: -1,
				lastPair = parsePair(ViewJson.obj(view, "lastPair"), count),
				pendingCard = snapshot.pendingAction?.let { ViewJson.int(it, "card") }?.takeIf { it in 0 until count } ?: -1,
				highlighted = highlighted,
			)
		}

		private fun parsePair(json: JsonObject?, count: Int): FlipPair? {
			if (json == null) return null
			val seat = ViewJson.int(json, "seat")?.takeIf { it == 0 || it == 1 } ?: return null
			val cards = ViewJson.ints(json, "cards")?.takeIf { it.size == 2 && it.all { card -> card in 0 until count } } ?: return null
			return FlipPair(seat, cards[0], cards[1], ViewJson.bool(json, "matched") == true)
		}
	}
}
