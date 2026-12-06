package de.xclipsen.ircbridge.minigame.games.connectfour

import de.xclipsen.ircbridge.minigame.client.MatchSnapshot
import de.xclipsen.ircbridge.minigame.games.connectfour.logic.ConnectFourRules
import de.xclipsen.ircbridge.minigame.ui.ViewCache
import de.xclipsen.ircbridge.minigame.ui.ViewJson

/**
 * The parsed Connect Four view (docs/minigames.md, section 5) plus what the board derives from it once per snapshot.
 * [board] holds the seat owning each cell (-1 empty), index = row * [COLS] + col with row 0 at the top.
 */
internal class ConnectFourView(
	val board: IntArray,
	/** Cell of the most recent disc, -1 before the first move. */
	val lastMove: Int,
	/** Per column the cell a dropped disc lands in, -1 when the column is full. */
	val landing: IntArray,
	/** Where the pending online move lands, -1 without one. */
	val pendingCell: Int,
	/** Per cell its position along a winning line (0 = first cell), -1 off the line; null while nobody has won. */
	val winRank: IntArray?,
) {
	fun isPlayable(column: Int): Boolean = column in 0 until COLS && landing[column] >= 0

	companion object {
		const val COLS = ConnectFourRules.WIDTH
		const val ROWS = ConnectFourRules.HEIGHT
		const val CELLS = ConnectFourRules.CELLS

		private val cache = ViewCache(::parse)

		fun of(snapshot: MatchSnapshot): ConnectFourView = cache.get(snapshot)

		fun parse(snapshot: MatchSnapshot): ConnectFourView {
			val cells = ViewJson.ints(snapshot.view, "board")
			val board = IntArray(CELLS) { index -> cells?.getOrNull(index)?.takeIf { it == 0 || it == 1 } ?: -1 }
			val landing = IntArray(COLS) { column -> landingCell(board, column) }
			val lastMove = ViewJson.int(snapshot.view, "lastMove")?.takeIf { it in 0 until CELLS && board[it] >= 0 } ?: -1
			val pendingColumn = snapshot.pendingAction?.let { ViewJson.int(it, "column") }
			val pendingCell = pendingColumn?.takeIf { it in 0 until COLS }?.let { landing[it] } ?: -1
			val highlight = ViewJson.ints(snapshot.result?.highlight)?.filter { it in 0 until CELLS }
			val winRank = if (highlight.isNullOrEmpty()) null else winRanks(board, highlight)
			return ConnectFourView(board, lastMove, landing, pendingCell, winRank)
		}

		private fun landingCell(board: IntArray, column: Int): Int {
			for (row in ROWS - 1 downTo 0) {
				val cell = row * COLS + column
				if (board[cell] < 0) return cell
			}
			return -1
		}

		/**
		 * Orders the highlighted cells along their winning lines so the board can light them up one after another.
		 * Overlapping windows of one line (five or more in a row) are merged first, so ranks run along the whole line.
		 */
		private fun winRanks(board: IntArray, highlight: List<Int>): IntArray {
			val ranks = IntArray(CELLS) { -1 }
			highlight.forEach { ranks[it] = Int.MAX_VALUE }
			var first = -1
			var last = -1
			var step = 0
			for (line in ConnectFourRules.LINES) {
				val owner = board[line[0]]
				if (owner < 0 || line.any { ranks[it] < 0 || board[it] != owner }) continue
				val lineStep = line[1] - line[0]
				if (lineStep == step && line[0] in first..last && (line[0] - first) % step == 0) {
					last = line[3]
					continue
				}
				rankSegment(ranks, first, last, step)
				first = line[0]
				last = line[3]
				step = lineStep
			}
			rankSegment(ranks, first, last, step)
			// Highlighted cells outside any complete line (a server quirk) still light up, together with the first.
			for (cell in ranks.indices) if (ranks[cell] == Int.MAX_VALUE) ranks[cell] = 0
			return ranks
		}

		private fun rankSegment(ranks: IntArray, first: Int, last: Int, step: Int) {
			if (first < 0 || step <= 0) return
			var cell = first
			var rank = 0
			while (cell <= last) {
				ranks[cell] = minOf(ranks[cell], rank)
				cell += step
				rank++
			}
		}
	}
}
