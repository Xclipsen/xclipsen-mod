package de.xclipsen.ircbridge.minigame.games.checkers.logic

import com.google.gson.JsonElement
import com.google.gson.JsonObject
import de.xclipsen.ircbridge.minigame.core.GameErrors
import de.xclipsen.ircbridge.minigame.core.GameOutcome
import de.xclipsen.ircbridge.minigame.core.GameRules
import de.xclipsen.ircbridge.minigame.core.hasExactKeys
import de.xclipsen.ircbridge.minigame.core.jsonObjectOf
import java.math.BigDecimal
import kotlin.math.abs
import kotlin.random.Random

/**
 * English draughts position. [board] cells (index = row * 8 + col, row 0 at the top; only dark squares with
 * odd row + col are used) hold -1 (empty), 0/1 (man of seat 0/1) or 2/3 (king of seat 0/1). Seat 0 starts on
 * rows 5-7 and moves up. [quietPlies] counts plies since the last capture or crowning, [lastPath] is the
 * previous move (null before the first one).
 */
data class CheckersState(
	val board: List<Int>,
	val turn: Int,
	val startingSeat: Int,
	val quietPlies: Int,
	val lastPath: List<Int>?,
) {
	/** Sorted legal paths of [turn], ignoring the quiet-ply draw; cached because actors, outcome and views all need them. */
	val paths: List<List<Int>> by lazy(LazyThreadSafetyMode.PUBLICATION) { CheckersRules.legalPaths(board, turn) }
}

/** The squares one piece visits: `[from, to]` for a step, `[from, landing1, landing2, ...]` for jumps. */
data class CheckersAction(val path: List<Int>)

/** English draughts rules, mirrored by the backend engine `games/checkers.js`. */
object CheckersRules : GameRules<CheckersState, CheckersAction> {
	const val SIZE = 8
	const val CELLS = SIZE * SIZE
	const val EMPTY = -1
	const val QUIET_PLY_LIMIT = 40

	/** A move captures at most the opponent's 12 pieces, so a path never has more than 13 squares. */
	const val MAX_PATH_LENGTH = 13

	private val UP = listOf(-1 to -1, -1 to 1)
	private val DOWN = listOf(1 to -1, 1 to 1)
	private val ALL_DIRECTIONS = UP + DOWN

	/** Numeric lexicographic order (a prefix sorts first), identical to the JS engine's `legal` order. */
	val PATH_ORDER: Comparator<List<Int>> = Comparator { left, right ->
		for (index in 0 until minOf(left.size, right.size)) {
			if (left[index] != right[index]) return@Comparator left[index].compareTo(right[index])
		}
		left.size.compareTo(right.size)
	}

	override val id: String = "checkers"

	fun ownerOf(piece: Int): Int = piece % 2

	fun isKing(piece: Int): Boolean = piece >= 2

	fun crownRow(seat: Int): Int = if (seat == 0) 0 else SIZE - 1

	/** Squares of the pieces jumped along [path] (empty for a step); handy for capture animations. */
	fun jumpedSquares(path: List<Int>): List<Int> = path.zipWithNext()
		.filter { (from, to) -> abs(to / SIZE - from / SIZE) == 2 }
		.map { (from, to) -> (from + to) / 2 }

	override fun normalizeOptions(raw: JsonObject?): JsonObject? = if (raw == null || raw.size() == 0) JsonObject() else null

	override fun initialState(options: JsonObject, startingSeat: Int, random: Random): CheckersState {
		val board = List(CELLS) { index ->
			val row = index / SIZE
			when {
				(row + index % SIZE) % 2 == 0 -> EMPTY
				row <= 2 -> 1
				row >= SIZE - 3 -> 0
				else -> EMPTY
			}
		}
		return CheckersState(board, startingSeat, startingSeat, 0, null)
	}

	override fun actors(state: CheckersState): List<Int> = if (outcome(state) != null) emptyList() else listOf(state.turn)

	override fun legalActions(state: CheckersState, seat: Int): List<CheckersAction> {
		if (seat !in actors(state)) return emptyList()
		return state.paths.map(::CheckersAction)
	}

	override fun validate(state: CheckersState, seat: Int, action: CheckersAction): String? = when {
		outcome(state) != null -> GameErrors.GAME_OVER
		seat !in actors(state) -> GameErrors.NOT_YOUR_TURN
		action.path.size !in 2..MAX_PATH_LENGTH || action.path.any { it !in 0 until CELLS } -> GameErrors.INVALID_ACTION
		action.path !in state.paths -> GameErrors.ILLEGAL_MOVE
		else -> null
	}

	override fun apply(state: CheckersState, seat: Int, action: CheckersAction): CheckersState {
		val path = action.path
		val board = state.board.toMutableList()
		var piece = board[path.first()]
		board[path.first()] = EMPTY
		val jumped = jumpedSquares(path)
		jumped.forEach { board[it] = EMPTY }
		val target = path.last()
		val crowned = !isKing(piece) && target / SIZE == crownRow(seat)
		if (crowned) piece += 2
		board[target] = piece
		val quietPlies = if (jumped.isNotEmpty() || crowned) 0 else state.quietPlies + 1
		return CheckersState(board, 1 - seat, state.startingSeat, quietPlies, path.toList())
	}

	// A side without a legal move loses; that is checked before the quiet-ply draw.
	override fun outcome(state: CheckersState): GameOutcome? = when {
		state.paths.isEmpty() -> GameOutcome(1 - state.turn, false, "win", null)
		state.quietPlies >= QUIET_PLY_LIMIT -> GameOutcome(null, true, "draw", null)
		else -> null
	}

	// Checkers has no hidden information: every seat and spectators see the same view.
	override fun view(state: CheckersState, seat: Int?): JsonObject {
		val finished = outcome(state) != null
		return jsonObjectOf(
			"turn" to if (finished) null else state.turn,
			"board" to state.board,
			"legal" to if (finished) emptyList() else state.paths,
			"lastPath" to state.lastPath,
			"quietPlies" to state.quietPlies,
		)
	}

	override fun encode(state: CheckersState): String =
		"checkers;start=${state.startingSeat};turn=${state.turn};quiet=${state.quietPlies};" +
			"last=${state.lastPath?.joinToString(",") ?: "-"};board=" +
			state.board.joinToString("") { if (it == EMPTY) "." else it.toString() }

	override fun decode(encoded: String): CheckersState {
		require(encoded.startsWith("checkers;")) { "Not a Checkers state: $encoded" }
		val fields = encoded.split(';').drop(1).associate { it.substringBefore('=') to it.substringAfter('=') }
		val board = fields.getValue("board").map { if (it == '.') EMPTY else it.digitToInt() }
		require(board.size == CELLS) { "Not a Checkers state: $encoded" }
		val last = fields.getValue("last").takeUnless { it == "-" }?.split(',')?.map(String::toInt)
		return CheckersState(board, fields.getValue("turn").toInt(), fields.getValue("start").toInt(), fields.getValue("quiet").toInt(), last)
	}

	override fun actionToJson(action: CheckersAction): JsonObject = jsonObjectOf("path" to action.path)

	override fun actionFromJson(json: JsonObject): CheckersAction? {
		if (!json.hasExactKeys("path")) return null
		val array = json.get("path")?.takeIf { it.isJsonArray }?.asJsonArray ?: return null
		if (array.size() !in 2..MAX_PATH_LENGTH) return null
		return CheckersAction(array.map { cellOrNull(it) ?: return null })
	}

	/** Every legal path of [seat], sorted; captures are mandatory, so steps only count when no jump exists. */
	fun legalPaths(board: List<Int>, seat: Int): List<List<Int>> {
		val scratch = board.toIntArray()
		val jumps = ArrayList<List<Int>>()
		val steps = ArrayList<List<Int>>()
		for (from in 0 until CELLS) {
			val piece = board[from]
			if (piece == EMPTY || ownerOf(piece) != seat) continue
			scratch[from] = EMPTY
			collectJumps(scratch, from, piece, listOf(from), jumps)
			scratch[from] = piece
			if (jumps.isNotEmpty()) continue
			for ((dRow, dCol) in directions(piece)) {
				val to = squareAt(from / SIZE + dRow, from % SIZE + dCol)
				if (to != -1 && board[to] == EMPTY) steps += listOf(from, to)
			}
		}
		return jumps.ifEmpty { steps }.sortedWith(PATH_ORDER)
	}

	/**
	 * Depth-first search for every maximal jump sequence. [board] is a scratch copy without the moving piece
	 * (so a king may land on its own origin); jumped pieces are removed while their branch is explored so
	 * none is captured twice. A man that reaches the crown row stops there.
	 */
	private fun collectJumps(board: IntArray, at: Int, piece: Int, path: List<Int>, out: MutableList<List<Int>>) {
		var extended = false
		val row = at / SIZE
		val col = at % SIZE
		for ((dRow, dCol) in directions(piece)) {
			val land = squareAt(row + 2 * dRow, col + 2 * dCol)
			if (land == -1 || board[land] != EMPTY) continue
			val over = squareAt(row + dRow, col + dCol)
			val victim = board[over]
			if (victim == EMPTY || ownerOf(victim) == ownerOf(piece)) continue
			extended = true
			val next = path + land
			if (!isKing(piece) && land / SIZE == crownRow(ownerOf(piece))) {
				out += next
				continue
			}
			board[over] = EMPTY
			collectJumps(board, land, piece, next, out)
			board[over] = victim
		}
		if (!extended && path.size > 1) out += path
	}

	private fun directions(piece: Int): List<Pair<Int, Int>> = when {
		isKing(piece) -> ALL_DIRECTIONS
		ownerOf(piece) == 0 -> UP
		else -> DOWN
	}

	private fun squareAt(row: Int, col: Int): Int = if (row in 0 until SIZE && col in 0 until SIZE) row * SIZE + col else -1

	/** A JSON integer in board range, else null (mirrors the JS `isIntInRange` check). */
	private fun cellOrNull(element: JsonElement): Int? {
		if (!element.isJsonPrimitive || !element.asJsonPrimitive.isNumber) return null
		val decimal = runCatching { BigDecimal(element.asString) }.getOrNull() ?: return null
		if (decimal.stripTrailingZeros().scale() > 0) return null
		return runCatching { decimal.intValueExact() }.getOrNull()?.takeIf { it in 0 until CELLS }
	}
}
