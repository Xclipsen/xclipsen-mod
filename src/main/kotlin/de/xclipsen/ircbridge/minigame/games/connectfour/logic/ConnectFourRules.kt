package de.xclipsen.ircbridge.minigame.games.connectfour.logic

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
 * Board cells (index = row * WIDTH + col, row 0 at the top) hold -1 (empty) or the seat whose disc is there.
 * [lastMove] is the cell of the most recent disc, null before the first move.
 */
data class ConnectFourState(val board: List<Int>, val turn: Int, val startingSeat: Int, val lastMove: Int?)

data class ConnectFourAction(val column: Int)

/** Connect Four rules, mirrored by the backend engine `games/connectfour.js`. */
object ConnectFourRules : GameRules<ConnectFourState, ConnectFourAction> {
	const val WIDTH = 7
	const val HEIGHT = 6
	const val CELLS = WIDTH * HEIGHT

	override val id: String = "connectfour"

	/** Every window of four cells (horizontal, vertical, both diagonals): 69 in total. */
	val LINES: List<IntArray> = buildList {
		for ((rowStep, colStep) in listOf(0 to 1, 1 to 0, 1 to 1, 1 to -1)) {
			for (row in 0 until HEIGHT) {
				for (col in 0 until WIDTH) {
					val lastRow = row + 3 * rowStep
					val lastCol = col + 3 * colStep
					if (lastRow >= HEIGHT || lastCol !in 0 until WIDTH) continue
					add(IntArray(4) { step -> (row + step * rowStep) * WIDTH + col + step * colStep })
				}
			}
		}
	}

	override fun normalizeOptions(raw: JsonObject?): JsonObject? = if (raw == null || raw.size() == 0) JsonObject() else null

	override fun initialState(options: JsonObject, startingSeat: Int, random: Random): ConnectFourState =
		ConnectFourState(List(CELLS) { -1 }, startingSeat, startingSeat, null)

	override fun actors(state: ConnectFourState): List<Int> = if (outcome(state) != null) emptyList() else listOf(state.turn)

	override fun legalActions(state: ConnectFourState, seat: Int): List<ConnectFourAction> {
		if (seat !in actors(state)) return emptyList()
		return (0 until WIDTH).filter { state.board[it] == -1 }.map(::ConnectFourAction)
	}

	override fun validate(state: ConnectFourState, seat: Int, action: ConnectFourAction): String? = when {
		outcome(state) != null -> GameErrors.GAME_OVER
		seat !in actors(state) -> GameErrors.NOT_YOUR_TURN
		action.column !in 0 until WIDTH -> GameErrors.INVALID_ACTION
		landingRow(state.board, action.column) == null -> GameErrors.ILLEGAL_MOVE
		else -> null
	}

	override fun apply(state: ConnectFourState, seat: Int, action: ConnectFourAction): ConnectFourState {
		val row = requireNotNull(landingRow(state.board, action.column)) { "Column ${action.column} is full" }
		val cell = row * WIDTH + action.column
		return state.copy(board = state.board.toMutableList().also { it[cell] = seat }, turn = 1 - seat, lastMove = cell)
	}

	override fun outcome(state: ConnectFourState): GameOutcome? {
		val board = state.board
		var winner: Int? = null
		val winning = sortedSetOf<Int>()
		for (line in LINES) {
			val owner = board[line[0]]
			if (owner != -1 && line.all { board[it] == owner }) {
				winner = owner
				line.forEach { winning += it }
			}
		}
		if (winner != null) return GameOutcome(winner, false, "win", jsonArrayOf(winning))
		if (board.none { it == -1 }) return GameOutcome(null, true, "draw", null)
		return null
	}

	/** Row a disc dropped into [column] lands on, or null when the column is full. */
	fun landingRow(board: List<Int>, column: Int): Int? = (HEIGHT - 1 downTo 0).firstOrNull { board[it * WIDTH + column] == -1 }

	// Perfect information: every seat and spectators see the same view.
	override fun view(state: ConnectFourState, seat: Int?): JsonObject = jsonObjectOf(
		"turn" to if (outcome(state) != null) null else state.turn,
		"width" to WIDTH,
		"height" to HEIGHT,
		"board" to state.board,
		"lastMove" to state.lastMove,
	)

	override fun encode(state: ConnectFourState): String =
		"connectfour;start=${state.startingSeat};turn=${state.turn};last=${state.lastMove ?: "-"};board=" +
			state.board.joinToString("") { if (it == -1) "." else it.toString() }

	override fun decode(encoded: String): ConnectFourState {
		require(encoded.startsWith("connectfour;")) { "Not a Connect Four state: $encoded" }
		val fields = encoded.split(';').drop(1).associate { it.substringBefore('=') to it.substringAfter('=') }
		val board = fields.getValue("board").map { if (it == '.') -1 else it.digitToInt() }
		require(board.size == CELLS && board.all { it in -1..1 }) { "Not a Connect Four board: $encoded" }
		val last = fields.getValue("last").takeUnless { it == "-" }?.toInt()
		return ConnectFourState(board, fields.getValue("turn").toInt(), fields.getValue("start").toInt(), last)
	}

	override fun actionToJson(action: ConnectFourAction): JsonObject = jsonObjectOf("column" to action.column)

	override fun actionFromJson(json: JsonObject): ConnectFourAction? {
		if (!json.hasExactKeys("column")) return null
		val column = json.intOrNull("column") ?: return null
		return if (column in 0 until WIDTH) ConnectFourAction(column) else null
	}
}
