package de.xclipsen.ircbridge.minigame.games.dotsandboxes.logic

import com.google.gson.JsonObject
import de.xclipsen.ircbridge.minigame.core.GameErrors
import de.xclipsen.ircbridge.minigame.core.GameOutcome
import de.xclipsen.ircbridge.minigame.core.GameRules
import de.xclipsen.ircbridge.minigame.core.hasExactKeys
import de.xclipsen.ircbridge.minigame.core.intOrNull
import de.xclipsen.ircbridge.minigame.core.jsonArrayOf
import de.xclipsen.ircbridge.minigame.core.jsonObjectOf
import kotlin.random.Random

/** [lines] and [boxes] hold -1 (not drawn / not completed) or the seat that drew or completed them. */
data class DotsAndBoxesState(
	val size: Int,
	val startingSeat: Int,
	val turn: Int,
	val lines: List<Int>,
	val boxes: List<Int>,
	val lastLine: Int?,
) {
	val geometry: DotsAndBoxesGeometry
		get() = requireNotNull(DotsAndBoxesGeometry.of(size)) { "Unsupported Dots and Boxes size $size" }

	fun scores(): List<Int> = listOf(boxes.count { it == 0 }, boxes.count { it == 1 })

	/** Drawn lines as a bit mask (bit i = line i), the AI's compact board. */
	fun lineMask(): Long = lines.foldIndexed(0L) { line, mask, owner -> if (owner == -1) mask else mask or (1L shl line) }
}

data class DotsAndBoxesAction(val line: Int)

/** Dots and Boxes, mirrored by the backend engine `games/dotsandboxes.js`. Completing a box grants another turn. */
object DotsAndBoxesRules : GameRules<DotsAndBoxesState, DotsAndBoxesAction> {
	override val id: String = "dotsandboxes"

	override fun normalizeOptions(raw: JsonObject?): JsonObject? {
		if (raw == null || raw.size() == 0) return options(DotsAndBoxesGeometry.DEFAULT_SIZE)
		if (!raw.hasExactKeys("size")) return null
		return raw.intOrNull("size")?.takeIf { it in DotsAndBoxesGeometry.SIZES }?.let(::options)
	}

	fun options(size: Int): JsonObject = jsonObjectOf("size" to size)

	override fun initialState(options: JsonObject, startingSeat: Int, random: Random): DotsAndBoxesState {
		val size = options.intOrNull("size")?.takeIf { it in DotsAndBoxesGeometry.SIZES } ?: DotsAndBoxesGeometry.DEFAULT_SIZE
		val geometry = requireNotNull(DotsAndBoxesGeometry.of(size))
		return DotsAndBoxesState(size, startingSeat, startingSeat, List(geometry.lineCount) { -1 }, List(geometry.boxCount) { -1 }, null)
	}

	override fun actors(state: DotsAndBoxesState): List<Int> = if (isFinished(state)) emptyList() else listOf(state.turn)

	override fun legalActions(state: DotsAndBoxesState, seat: Int): List<DotsAndBoxesAction> {
		if (seat !in actors(state)) return emptyList()
		return state.lines.indices.filter { state.lines[it] == -1 }.map(::DotsAndBoxesAction)
	}

	override fun validate(state: DotsAndBoxesState, seat: Int, action: DotsAndBoxesAction): String? = when {
		isFinished(state) -> GameErrors.GAME_OVER
		seat !in actors(state) -> GameErrors.NOT_YOUR_TURN
		action.line !in state.lines.indices -> GameErrors.INVALID_ACTION
		state.lines[action.line] != -1 -> GameErrors.ILLEGAL_MOVE
		else -> null
	}

	override fun apply(state: DotsAndBoxesState, seat: Int, action: DotsAndBoxesAction): DotsAndBoxesState {
		val geometry = state.geometry
		val lines = state.lines.toMutableList().also { it[action.line] = seat }
		val boxes = state.boxes.toMutableList()
		var completed = 0
		for (box in geometry.lineBoxes[action.line]) {
			if (geometry.boxLines[box].all { lines[it] != -1 }) {
				boxes[box] = seat
				completed++
			}
		}
		return state.copy(lines = lines, boxes = boxes, turn = if (completed > 0) seat else 1 - seat, lastLine = action.line)
	}

	/** Every line drawn is the same as every box completed: each line borders at least one box. */
	private fun isFinished(state: DotsAndBoxesState): Boolean = state.boxes.none { it == -1 }

	override fun outcome(state: DotsAndBoxesState): GameOutcome? {
		if (!isFinished(state)) return null
		val (first, second) = state.scores()
		if (first == second) return GameOutcome(null, true, "draw", null)
		val winner = if (first > second) 0 else 1
		return GameOutcome(winner, false, "win", jsonArrayOf(state.boxes.indices.filter { state.boxes[it] == winner }))
	}

	/** Perfect information: every seat and spectators get the same view. */
	override fun view(state: DotsAndBoxesState, seat: Int?): JsonObject = jsonObjectOf(
		"turn" to if (isFinished(state)) null else state.turn,
		"size" to state.size,
		"lines" to state.lines,
		"boxes" to state.boxes,
		"scores" to state.scores(),
		"lastLine" to state.lastLine,
	)

	override fun encode(state: DotsAndBoxesState): String = listOf(
		"dotsandboxes",
		"size=${state.size}",
		"start=${state.startingSeat}",
		"turn=${state.turn}",
		"lines=${encodeOwners(state.lines)}",
		"boxes=${encodeOwners(state.boxes)}",
		"last=${state.lastLine ?: "-"}",
	).joinToString(";")

	private fun encodeOwners(owners: List<Int>): String = owners.joinToString("") { if (it == -1) "." else it.toString() }

	override fun decode(encoded: String): DotsAndBoxesState {
		require(encoded.startsWith("dotsandboxes;")) { "Not a Dots and Boxes state: $encoded" }
		val fields = encoded.split(';').drop(1).associate { it.substringBefore('=') to it.substringAfter('=') }
		val geometry = requireNotNull(DotsAndBoxesGeometry.of(fields.getValue("size").toInt())) { "Unsupported Dots and Boxes size: $encoded" }
		val last = fields.getValue("last")
		val state = DotsAndBoxesState(
			size = geometry.size,
			startingSeat = fields.getValue("start").toInt(),
			turn = fields.getValue("turn").toInt(),
			lines = decodeOwners(fields.getValue("lines")),
			boxes = decodeOwners(fields.getValue("boxes")),
			lastLine = if (last == "-") null else last.toInt(),
		)
		require(state.lines.size == geometry.lineCount && state.boxes.size == geometry.boxCount) { "Corrupt Dots and Boxes state: $encoded" }
		return state
	}

	private fun decodeOwners(text: String): List<Int> = text.map { if (it == '.') -1 else it.digitToInt() }

	override fun actionToJson(action: DotsAndBoxesAction): JsonObject = jsonObjectOf("line" to action.line)

	override fun actionFromJson(json: JsonObject): DotsAndBoxesAction? {
		if (!json.hasExactKeys("line")) return null
		val line = json.intOrNull("line") ?: return null
		return if (line in 0 until DotsAndBoxesGeometry.MAX_LINES) DotsAndBoxesAction(line) else null
	}
}
