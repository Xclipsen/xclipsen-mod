package de.xclipsen.ircbridge.minigame.games.tictactoe.logic

import com.google.gson.JsonObject
import de.xclipsen.ircbridge.minigame.core.GameErrors
import de.xclipsen.ircbridge.minigame.core.GameOutcome
import de.xclipsen.ircbridge.minigame.core.GameRules
import de.xclipsen.ircbridge.minigame.core.hasExactKeys
import de.xclipsen.ircbridge.minigame.core.intOrNull
import de.xclipsen.ircbridge.minigame.core.jsonArrayOf
import de.xclipsen.ircbridge.minigame.core.jsonObjectOf
import kotlin.random.Random

/** Board cells hold -1 (empty) or the seat that marked them. The starting seat plays X. */
data class TicTacToeState(val board: List<Int>, val turn: Int, val startingSeat: Int)

data class TicTacToeAction(val cell: Int)

/** Reference rules, mirrored by the backend engine `games/tictactoe.js`. */
object TicTacToeRules : GameRules<TicTacToeState, TicTacToeAction> {
	override val id: String = "tictactoe"

	val LINES: List<List<Int>> = listOf(
		listOf(0, 1, 2), listOf(3, 4, 5), listOf(6, 7, 8),
		listOf(0, 3, 6), listOf(1, 4, 7), listOf(2, 5, 8),
		listOf(0, 4, 8), listOf(2, 4, 6),
	)

	override fun normalizeOptions(raw: JsonObject?): JsonObject? = if (raw == null || raw.size() == 0) JsonObject() else null

	override fun initialState(options: JsonObject, startingSeat: Int, random: Random): TicTacToeState =
		TicTacToeState(List(9) { -1 }, startingSeat, startingSeat)

	override fun actors(state: TicTacToeState): List<Int> = if (outcome(state) != null) emptyList() else listOf(state.turn)

	override fun legalActions(state: TicTacToeState, seat: Int): List<TicTacToeAction> {
		if (seat !in actors(state)) return emptyList()
		return state.board.indices.filter { state.board[it] == -1 }.map(::TicTacToeAction)
	}

	override fun validate(state: TicTacToeState, seat: Int, action: TicTacToeAction): String? = when {
		outcome(state) != null -> GameErrors.GAME_OVER
		seat !in actors(state) -> GameErrors.NOT_YOUR_TURN
		action.cell !in 0..8 -> GameErrors.INVALID_ACTION
		state.board[action.cell] != -1 -> GameErrors.ILLEGAL_MOVE
		else -> null
	}

	override fun apply(state: TicTacToeState, seat: Int, action: TicTacToeAction): TicTacToeState =
		state.copy(board = state.board.toMutableList().also { it[action.cell] = seat }, turn = 1 - seat)

	override fun outcome(state: TicTacToeState): GameOutcome? {
		val line = winningLine(state.board)
		if (line != null) return GameOutcome(state.board[line[0]], false, "win", jsonArrayOf(line))
		if (state.board.none { it == -1 }) return GameOutcome(null, true, "draw", null)
		return null
	}

	fun winningLine(board: List<Int>): List<Int>? =
		LINES.firstOrNull { (a, b, c) -> board[a] != -1 && board[a] == board[b] && board[a] == board[c] }

	fun marks(state: TicTacToeState): List<String> = if (state.startingSeat == 0) listOf("X", "O") else listOf("O", "X")

	override fun view(state: TicTacToeState, seat: Int?): JsonObject {
		val marks = marks(state)
		return jsonObjectOf(
			"turn" to if (outcome(state) != null) null else state.turn,
			"board" to state.board.map { if (it == -1) "" else marks[it] },
			"marks" to marks,
		)
	}

	override fun encode(state: TicTacToeState): String =
		"tictactoe;start=${state.startingSeat};turn=${state.turn};board=" +
			state.board.joinToString("") { if (it == -1) "." else it.toString() }

	override fun decode(encoded: String): TicTacToeState {
		val fields = encoded.split(';').drop(1).associate { it.substringBefore('=') to it.substringAfter('=') }
		val board = fields.getValue("board").map { if (it == '.') -1 else it.digitToInt() }
		require(encoded.startsWith("tictactoe;") && board.size == 9) { "Not a Tic-Tac-Toe state: $encoded" }
		return TicTacToeState(board, fields.getValue("turn").toInt(), fields.getValue("start").toInt())
	}

	override fun actionToJson(action: TicTacToeAction): JsonObject = jsonObjectOf("cell" to action.cell)

	override fun actionFromJson(json: JsonObject): TicTacToeAction? {
		if (!json.hasExactKeys("cell")) return null
		val cell = json.intOrNull("cell") ?: return null
		return if (cell in 0..8) TicTacToeAction(cell) else null
	}
}
