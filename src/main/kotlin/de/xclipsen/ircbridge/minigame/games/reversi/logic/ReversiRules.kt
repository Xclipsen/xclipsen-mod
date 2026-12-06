package de.xclipsen.ircbridge.minigame.games.reversi.logic

import com.google.gson.JsonObject
import de.xclipsen.ircbridge.minigame.core.GameErrors
import de.xclipsen.ircbridge.minigame.core.GameOutcome
import de.xclipsen.ircbridge.minigame.core.GameRules
import de.xclipsen.ircbridge.minigame.core.hasExactKeys
import de.xclipsen.ircbridge.minigame.core.intOrNull
import de.xclipsen.ircbridge.minigame.core.jsonObjectOf
import de.xclipsen.ircbridge.minigame.games.reversi.logic.ReversiBitboards.CELLS
import de.xclipsen.ircbridge.minigame.games.reversi.logic.ReversiBitboards.bit
import de.xclipsen.ircbridge.minigame.games.reversi.logic.ReversiBitboards.cells
import java.lang.Long.bitCount
import kotlin.random.Random

/**
 * Discs of each seat as bitboards (bit i = cell i, index = row * 8 + col, row 0 at the top). Passes are
 * automatic, so the seat in [turn] always has a legal move while the game runs and none once it is over.
 * [flipped] holds the discs the last move (on [lastMove]) turned.
 */
data class ReversiState(
	val discs0: Long,
	val discs1: Long,
	val turn: Int,
	val startingSeat: Int,
	val lastMove: Int?,
	val flipped: Long,
) {
	fun discs(seat: Int): Long = if (seat == 0) discs0 else discs1

	/** -1 for an empty cell, else the seat whose disc is on it. */
	fun cell(index: Int): Int = when {
		discs0 and bit(index) != 0L -> 0
		discs1 and bit(index) != 0L -> 1
		else -> -1
	}
}

data class ReversiAction(val cell: Int)

/** Reversi (Othello rules) on 8x8, mirrored by the backend engine `games/reversi.js`. */
object ReversiRules : GameRules<ReversiState, ReversiAction> {
	override val id: String = "reversi"

	override fun normalizeOptions(raw: JsonObject?): JsonObject? = if (raw == null || raw.size() == 0) JsonObject() else null

	override fun initialState(options: JsonObject, startingSeat: Int, random: Random): ReversiState =
		ReversiState(bit(28) or bit(35), bit(27) or bit(36), startingSeat, startingSeat, null, 0L)

	override fun actors(state: ReversiState): List<Int> = if (outcome(state) != null) emptyList() else listOf(state.turn)

	/** Bitboard of the cells [seat] could play, regardless of whose turn it is. */
	fun legalCells(state: ReversiState, seat: Int): Long = ReversiBitboards.moves(state.discs(seat), state.discs(1 - seat))

	override fun legalActions(state: ReversiState, seat: Int): List<ReversiAction> {
		if (seat !in actors(state)) return emptyList()
		return cells(legalCells(state, seat)).map(::ReversiAction)
	}

	override fun validate(state: ReversiState, seat: Int, action: ReversiAction): String? = when {
		outcome(state) != null -> GameErrors.GAME_OVER
		seat !in actors(state) -> GameErrors.NOT_YOUR_TURN
		action.cell !in 0 until CELLS -> GameErrors.INVALID_ACTION
		ReversiBitboards.flips(state.discs(seat), state.discs(1 - seat), action.cell) == 0L -> GameErrors.ILLEGAL_MOVE
		else -> null
	}

	override fun apply(state: ReversiState, seat: Int, action: ReversiAction): ReversiState {
		val own = state.discs(seat)
		val opponent = state.discs(1 - seat)
		val flipped = ReversiBitboards.flips(own, opponent, action.cell)
		require(flipped != 0L) { "Cell ${action.cell} is not a legal Reversi move" }
		val nextOwn = own or flipped or bit(action.cell)
		val nextOpponent = opponent xor flipped
		// Automatic pass: the mover goes again when only it can move; when nobody can, `turn` has no move and the game is over.
		val opponentStuck = ReversiBitboards.moves(nextOpponent, nextOwn) == 0L
		val turn = if (opponentStuck && ReversiBitboards.moves(nextOwn, nextOpponent) != 0L) seat else 1 - seat
		val (discs0, discs1) = if (seat == 0) nextOwn to nextOpponent else nextOpponent to nextOwn
		return ReversiState(discs0, discs1, turn, state.startingSeat, action.cell, flipped)
	}

	override fun outcome(state: ReversiState): GameOutcome? {
		if (legalCells(state, state.turn) != 0L) return null
		val first = bitCount(state.discs0)
		val second = bitCount(state.discs1)
		return when {
			first == second -> GameOutcome(null, true, "draw", null)
			else -> GameOutcome(if (first > second) 0 else 1, false, "win", null)
		}
	}

	/** The seat that had to pass after the last move (its opponent then moves twice in a row), or null. */
	fun passedSeat(state: ReversiState): Int? {
		val last = state.lastMove ?: return null
		return if (outcome(state) == null && state.cell(last) == state.turn) 1 - state.turn else null
	}

	// Perfect information: every seat and spectators see the same view.
	override fun view(state: ReversiState, seat: Int?): JsonObject {
		val over = outcome(state) != null
		return jsonObjectOf(
			"turn" to if (over) null else state.turn,
			"board" to List(CELLS, state::cell),
			"counts" to listOf(bitCount(state.discs0), bitCount(state.discs1)),
			"legal" to if (over) emptyList() else cells(legalCells(state, state.turn)),
			"lastMove" to state.lastMove,
			"flipped" to cells(state.flipped),
			"passed" to passedSeat(state),
		)
	}

	override fun encode(state: ReversiState): String {
		val flipped = if (state.flipped == 0L) "-" else cells(state.flipped).joinToString(",")
		val board = (0 until CELLS).joinToString("") { state.cell(it).let { owner -> if (owner == -1) "." else owner.toString() } }
		return "reversi;start=${state.startingSeat};turn=${state.turn};last=${state.lastMove ?: "-"};flipped=$flipped;board=$board"
	}

	override fun decode(encoded: String): ReversiState {
		require(encoded.startsWith("reversi;")) { "Not a Reversi state: $encoded" }
		val fields = encoded.split(';').drop(1).associate { it.substringBefore('=') to it.substringAfter('=') }
		val board = fields.getValue("board")
		require(board.length == CELLS && board.all { it in ".01" }) { "Not a Reversi board: $encoded" }
		var discs0 = 0L
		var discs1 = 0L
		board.forEachIndexed { cell, owner ->
			when (owner) {
				'0' -> discs0 = discs0 or bit(cell)
				'1' -> discs1 = discs1 or bit(cell)
			}
		}
		val flipped = fields.getValue("flipped").takeUnless { it == "-" }?.split(',')?.fold(0L) { bits, cell -> bits or bit(cell.toInt()) } ?: 0L
		val last = fields.getValue("last").takeUnless { it == "-" }?.toInt()
		return ReversiState(discs0, discs1, fields.getValue("turn").toInt(), fields.getValue("start").toInt(), last, flipped)
	}

	override fun actionToJson(action: ReversiAction): JsonObject = jsonObjectOf("cell" to action.cell)

	override fun actionFromJson(json: JsonObject): ReversiAction? {
		if (!json.hasExactKeys("cell")) return null
		val cell = json.intOrNull("cell") ?: return null
		return if (cell in 0 until CELLS) ReversiAction(cell) else null
	}
}
