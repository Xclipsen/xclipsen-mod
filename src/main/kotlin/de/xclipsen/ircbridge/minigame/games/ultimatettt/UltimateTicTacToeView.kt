package de.xclipsen.ircbridge.minigame.games.ultimatettt

import de.xclipsen.ircbridge.minigame.client.MatchSnapshot
import de.xclipsen.ircbridge.minigame.games.ultimatettt.logic.UltimateTicTacToeRules
import de.xclipsen.ircbridge.minigame.ui.ViewCache
import de.xclipsen.ircbridge.minigame.ui.ViewJson

/**
 * The parsed Ultimate Tic-Tac-Toe view (docs/minigames.md, section 5) plus everything the board derives from it once
 * per snapshot. Cell indices are engine indices (`board * 9 + cell`); [cells] hold -1 or the owning seat, [boards]
 * hold [OPEN], the seat that won the board or [DRAWN]. Missing values are -1.
 */
internal class UltimateTicTacToeView(
	val cells: IntArray,
	val boards: IntArray,
	/** The seat to move, -1 once the game is over. */
	val turn: Int,
	/** The board the seat to move must play in, -1 for a free choice. */
	val activeBoard: Int,
	val lastMove: Int,
	val marks: Array<String>,
	/** ARGB colour of each seat's mark. */
	val colors: IntArray,
	/** Per board: part of the winning line of three boards. */
	val winningBoards: BooleanArray,
	/** The winning line's first and last board, -1 without a win. */
	val lineStart: Int,
	val lineEnd: Int,
	val winnerSeat: Int,
	/** Where the pending online move goes, -1 without one. */
	val pendingIndex: Int,
	/**
	 * Per legal cell of [turn]: the boards the opponent may play in after that move, as a 9-bit mask (one bit for the
	 * board it sends them to, every open board for a free choice); 0 for other cells.
	 */
	val sendMasks: IntArray,
	/** Small boards won per seat, the player bar's score. */
	val wonCounts: IntArray,
) {
	fun isPlayable(board: Int): Boolean =
		turn >= 0 && board in 0 until BOARDS && boards[board] == OPEN && (activeBoard < 0 || activeBoard == board)

	fun isLegal(index: Int): Boolean = index in 0 until CELLS && cells[index] == EMPTY && isPlayable(index / 9)

	fun markOf(seat: Int): String = marks[seat.coerceIn(0, 1)]

	fun colorOf(seat: Int): Int = colors[seat.coerceIn(0, 1)]

	companion object {
		const val CELLS = UltimateTicTacToeRules.CELLS
		const val BOARDS = 9
		const val EMPTY = UltimateTicTacToeRules.EMPTY
		const val OPEN = UltimateTicTacToeRules.OPEN
		const val DRAWN = UltimateTicTacToeRules.DRAWN

		private val DEFAULT_MARKS = arrayOf("X", "O")
		private val cache = ViewCache(::parse)

		fun of(snapshot: MatchSnapshot): UltimateTicTacToeView = cache.get(snapshot)

		fun parse(snapshot: MatchSnapshot): UltimateTicTacToeView {
			val view = snapshot.view
			val rawCells = ViewJson.ints(view, "cells")?.takeIf { it.size == CELLS }
			val cells = IntArray(CELLS) { index -> seatOrNone(rawCells?.get(index)) }
			val rawBoards = ViewJson.ints(view, "boards")?.takeIf { it.size == BOARDS }
			val boards = IntArray(BOARDS) { board -> rawBoards?.get(board)?.takeIf { it in OPEN..DRAWN } ?: OPEN }
			val turn = seatOrNone(ViewJson.int(view, "turn"))
			val activeBoard = ViewJson.int(view, "activeBoard")?.takeIf { it in 0 until BOARDS && boards[it] == OPEN } ?: -1
			val marks = ViewJson.strings(view, "marks")?.takeIf { it.size == 2 && it.toSet() == DEFAULT_MARKS.toSet() } ?: DEFAULT_MARKS
			val result = snapshot.result
			val line = ViewJson.ints(result?.highlight)?.filter { it in 0 until BOARDS }?.takeIf { it.size == 3 }
			val pending = snapshot.pendingAction?.let { action ->
				val board = ViewJson.int(action, "board")
				val cell = ViewJson.int(action, "cell")
				if (board != null && cell != null && board in 0 until BOARDS && cell in 0 until BOARDS) board * 9 + cell else -1
			} ?: -1
			val parsed = UltimateTicTacToeView(
				cells = cells,
				boards = boards,
				turn = turn,
				activeBoard = activeBoard,
				lastMove = ViewJson.int(view, "lastMove")?.takeIf { it in 0 until CELLS && cells[it] != EMPTY } ?: -1,
				marks = marks,
				colors = IntArray(2) { seat -> UltimateTicTacToeGame.markColor(marks[seat]) },
				winningBoards = BooleanArray(BOARDS) { line != null && it in line },
				lineStart = line?.min() ?: -1,
				lineEnd = line?.max() ?: -1,
				winnerSeat = seatOrNone(result?.winnerSeat),
				pendingIndex = pending,
				sendMasks = IntArray(CELLS),
				wonCounts = IntArray(2) { seat -> boards.count { it == seat } },
			)
			if (turn >= 0) {
				for (index in 0 until CELLS) {
					if (parsed.isLegal(index)) parsed.sendMasks[index] = sendMask(cells, boards, index, turn)
				}
			}
			return parsed
		}

		/**
		 * The boards open to the opponent after [seat] marks [index]: the board matching the cell, or every open board
		 * when that one is decided (possibly by this very move). A move that wins the game still shows where it would
		 * send, so the preview never gives away a winning move.
		 */
		private fun sendMask(cells: IntArray, boards: IntArray, index: Int, seat: Int): Int {
			val board = index / 9
			val decidesOwnBoard = winsBoard(cells, index, seat) || fillsBoard(cells, index)
			fun isOpenAfter(target: Int): Boolean = boards[target] == OPEN && !(target == board && decidesOwnBoard)
			val target = index % 9
			if (isOpenAfter(target)) return 1 shl target
			var mask = 0
			for (open in 0 until BOARDS) if (isOpenAfter(open)) mask = mask or (1 shl open)
			return mask
		}

		private fun winsBoard(cells: IntArray, index: Int, seat: Int): Boolean {
			val base = index / 9 * 9
			val cell = index % 9
			return UltimateTicTacToeRules.LINES.any { line -> cell in line && line.all { it == cell || cells[base + it] == seat } }
		}

		private fun fillsBoard(cells: IntArray, index: Int): Boolean {
			val base = index / 9 * 9
			return (base until base + 9).all { it == index || cells[it] != EMPTY }
		}

		private fun seatOrNone(value: Int?): Int = value?.takeIf { it == 0 || it == 1 } ?: -1
	}
}
