package de.xclipsen.ircbridge.minigame.games.ultimatettt.logic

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
 * Nine 3x3 boards laid out as a 3x3 grid; boards and the cells inside a board are numbered row-major.
 * [cells] (index = board * 9 + cell) hold -1 (empty) or the seat that marked them, [boards] hold -1 (open),
 * the seat that won the small board, or 2 (drawn). [activeBoard] is the board the side to move must play in,
 * null for a free choice; [lastMove] is the cell index of the latest mark.
 */
data class UltimateTicTacToeState(
	val cells: List<Int>,
	val boards: List<Int>,
	val turn: Int,
	val startingSeat: Int,
	val activeBoard: Int?,
	val lastMove: Int?,
)

data class UltimateTicTacToeAction(val board: Int, val cell: Int) {
	val index: Int get() = board * 9 + cell
}

/** Ultimate Tic-Tac-Toe rules, mirrored by the backend engine `games/ultimatettt.js`. */
object UltimateTicTacToeRules : GameRules<UltimateTicTacToeState, UltimateTicTacToeAction> {
	const val CELLS = 81
	const val EMPTY = -1
	const val OPEN = -1
	const val DRAWN = 2

	override val id: String = "ultimatettt"

	val LINES: List<IntArray> = listOf(
		intArrayOf(0, 1, 2), intArrayOf(3, 4, 5), intArrayOf(6, 7, 8),
		intArrayOf(0, 3, 6), intArrayOf(1, 4, 7), intArrayOf(2, 5, 8),
		intArrayOf(0, 4, 8), intArrayOf(2, 4, 6),
	)

	override fun normalizeOptions(raw: JsonObject?): JsonObject? = if (raw == null || raw.size() == 0) JsonObject() else null

	override fun initialState(options: JsonObject, startingSeat: Int, random: Random): UltimateTicTacToeState =
		UltimateTicTacToeState(List(CELLS) { EMPTY }, List(9) { OPEN }, startingSeat, startingSeat, null, null)

	override fun actors(state: UltimateTicTacToeState): List<Int> = if (outcome(state) != null) emptyList() else listOf(state.turn)

	override fun legalActions(state: UltimateTicTacToeState, seat: Int): List<UltimateTicTacToeAction> {
		if (seat !in actors(state)) return emptyList()
		val boards = state.activeBoard?.let { listOf(it) } ?: (0 until 9)
		return boards.filter { state.boards[it] == OPEN }.flatMap { board ->
			(0 until 9).filter { state.cells[board * 9 + it] == EMPTY }.map { UltimateTicTacToeAction(board, it) }
		}
	}

	override fun validate(state: UltimateTicTacToeState, seat: Int, action: UltimateTicTacToeAction): String? = when {
		outcome(state) != null -> GameErrors.GAME_OVER
		seat !in actors(state) -> GameErrors.NOT_YOUR_TURN
		action.board !in 0..8 || action.cell !in 0..8 -> GameErrors.INVALID_ACTION
		state.activeBoard != null && action.board != state.activeBoard -> GameErrors.ILLEGAL_MOVE
		state.boards[action.board] != OPEN -> GameErrors.ILLEGAL_MOVE
		state.cells[action.index] != EMPTY -> GameErrors.ILLEGAL_MOVE
		else -> null
	}

	override fun apply(state: UltimateTicTacToeState, seat: Int, action: UltimateTicTacToeAction): UltimateTicTacToeState {
		val cells = state.cells.toMutableList().also { it[action.index] = seat }
		val boards = state.boards.toMutableList()
		val local = cells.subList(action.board * 9, action.board * 9 + 9)
		if (winningLine(local) != null) boards[action.board] = seat
		else if (local.none { it == EMPTY }) boards[action.board] = DRAWN
		val activeBoard = action.cell.takeIf { boards[it] == OPEN }
		return state.copy(cells = cells, boards = boards, turn = 1 - seat, activeBoard = activeBoard, lastMove = action.index)
	}

	override fun outcome(state: UltimateTicTacToeState): GameOutcome? {
		val line = winningLine(state.boards)
		if (line != null) return GameOutcome(state.boards[line[0]], false, "win", jsonArrayOf(line.asIterable()))
		if (state.boards.none { it == OPEN }) return GameOutcome(null, true, "draw", null)
		return null
	}

	/** First line (in [LINES] order) owned entirely by seat 0 or 1; drawn boards and empty cells never count. */
	fun winningLine(values: List<Int>): IntArray? = LINES.firstOrNull { (a, b, c) ->
		(values[a] == 0 || values[a] == 1) && values[a] == values[b] && values[a] == values[c]
	}

	fun marks(state: UltimateTicTacToeState): List<String> = if (state.startingSeat == 0) listOf("X", "O") else listOf("O", "X")

	// Perfect information: every seat and spectators see the same view.
	override fun view(state: UltimateTicTacToeState, seat: Int?): JsonObject {
		val finished = outcome(state) != null
		return jsonObjectOf(
			"turn" to if (finished) null else state.turn,
			"cells" to state.cells,
			"boards" to state.boards,
			"activeBoard" to if (finished) null else state.activeBoard,
			"lastMove" to state.lastMove,
			"marks" to marks(state),
		)
	}

	override fun encode(state: UltimateTicTacToeState): String =
		"ultimatettt;start=${state.startingSeat};turn=${state.turn};active=${state.activeBoard ?: "-"};last=${state.lastMove ?: "-"}" +
			";boards=${symbols(state.boards)};cells=${symbols(state.cells)}"

	private fun symbols(values: List<Int>): String = values.joinToString("") { if (it == -1) "." else it.toString() }

	override fun decode(encoded: String): UltimateTicTacToeState {
		require(encoded.startsWith("ultimatettt;")) { "Not an Ultimate Tic-Tac-Toe state: $encoded" }
		val fields = encoded.split(';').drop(1).associate { it.substringBefore('=') to it.substringAfter('=') }
		val cells = fields.getValue("cells").map { if (it == '.') EMPTY else it.digitToInt() }
		val boards = fields.getValue("boards").map { if (it == '.') OPEN else it.digitToInt() }
		require(cells.size == CELLS && cells.all { it in -1..1 } && boards.size == 9 && boards.all { it in -1..2 }) {
			"Not an Ultimate Tic-Tac-Toe board: $encoded"
		}
		return UltimateTicTacToeState(
			cells = cells,
			boards = boards,
			turn = fields.getValue("turn").toInt(),
			startingSeat = fields.getValue("start").toInt(),
			activeBoard = fields.getValue("active").takeUnless { it == "-" }?.toInt(),
			lastMove = fields.getValue("last").takeUnless { it == "-" }?.toInt(),
		)
	}

	override fun actionToJson(action: UltimateTicTacToeAction): JsonObject = jsonObjectOf("board" to action.board, "cell" to action.cell)

	override fun actionFromJson(json: JsonObject): UltimateTicTacToeAction? {
		if (!json.hasExactKeys("board", "cell")) return null
		val board = json.intOrNull("board") ?: return null
		val cell = json.intOrNull("cell") ?: return null
		return if (board in 0..8 && cell in 0..8) UltimateTicTacToeAction(board, cell) else null
	}
}
