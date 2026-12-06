package de.xclipsen.ircbridge.minigame.games.reversi

import de.xclipsen.ircbridge.minigame.client.MatchSnapshot
import de.xclipsen.ircbridge.minigame.games.reversi.logic.ReversiBitboards
import de.xclipsen.ircbridge.minigame.ui.ViewCache
import de.xclipsen.ircbridge.minigame.ui.ViewJson

/**
 * The parsed Reversi view (docs/minigames.md, section 5). [board] holds the seat owning each cell (-1 empty),
 * [legal] the cells the seat in [turn] may play as a bitboard, and [flips] for every legal cell the discs that
 * move would turn, so the board can preview a move without running the rules per frame. Missing values are -1.
 */
internal class ReversiView(
	val board: IntArray,
	val counts: IntArray,
	val turn: Int,
	val legal: Long,
	val flips: LongArray,
	val lastMove: Int,
	val flipped: Long,
	/** The seat that had no move after the last one, so its opponent moves again. */
	val passed: Int,
	val pendingCell: Int,
	val emptyCells: Int,
) {
	fun isLegal(cell: Int): Boolean = cell in 0 until CELLS && legal and ReversiBitboards.bit(cell) != 0L

	companion object {
		const val SIZE = ReversiBitboards.SIZE
		const val CELLS = ReversiBitboards.CELLS

		private val cache = ViewCache(::parse)

		fun of(snapshot: MatchSnapshot): ReversiView = cache.get(snapshot)

		fun parse(snapshot: MatchSnapshot): ReversiView {
			val view = snapshot.view
			val raw = ViewJson.ints(view, "board")?.takeIf { it.size == CELLS }
			val board = IntArray(CELLS) { cell -> raw?.get(cell)?.takeIf { it == 0 || it == 1 } ?: -1 }
			var discs0 = 0L
			var discs1 = 0L
			for (cell in 0 until CELLS) {
				when (board[cell]) {
					0 -> discs0 = discs0 or ReversiBitboards.bit(cell)
					1 -> discs1 = discs1 or ReversiBitboards.bit(cell)
				}
			}
			val counts = ViewJson.ints(view, "counts")?.takeIf { it.size == 2 && it.all { count -> count >= 0 } }
				?: intArrayOf(discs0.countOneBits(), discs1.countOneBits())
			val turn = seatOrNone(ViewJson.int(view, "turn"))
			val legal = mask(ViewJson.ints(view, "legal")) and (discs0 or discs1).inv()
			val flips = LongArray(CELLS)
			if (turn >= 0) {
				val own = if (turn == 0) discs0 else discs1
				val opponent = if (turn == 0) discs1 else discs0
				for (cell in ReversiBitboards.cells(legal)) flips[cell] = ReversiBitboards.flips(own, opponent, cell)
			}
			return ReversiView(
				board = board,
				counts = counts,
				turn = turn,
				legal = legal,
				flips = flips,
				lastMove = cellOrNone(ViewJson.int(view, "lastMove")),
				flipped = mask(ViewJson.ints(view, "flipped")),
				passed = seatOrNone(ViewJson.int(view, "passed")),
				pendingCell = cellOrNone(snapshot.pendingAction?.let { ViewJson.int(it, "cell") }),
				emptyCells = board.count { it < 0 },
			)
		}

		private fun mask(cells: IntArray?): Long {
			var bits = 0L
			cells?.forEach { cell -> if (cell in 0 until CELLS) bits = bits or ReversiBitboards.bit(cell) }
			return bits
		}

		private fun seatOrNone(value: Int?): Int = value?.takeIf { it == 0 || it == 1 } ?: -1

		private fun cellOrNone(value: Int?): Int = value?.takeIf { it in 0 until CELLS } ?: -1
	}
}
