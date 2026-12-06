package de.xclipsen.ircbridge.minigame.games.game2048

import de.xclipsen.ircbridge.minigame.games.game2048.logic.Game2048Event
import de.xclipsen.ircbridge.minigame.games.game2048.logic.Game2048State
import de.xclipsen.ircbridge.minigame.games.game2048.logic.Game2048Variant

/** Boards are written as rows like `"2 . 4 ."`, `.` for an empty cell. */
internal fun board(vararg rows: String): IntArray =
	rows.flatMap { row -> row.trim().split(Regex("\\s+")).map { if (it == ".") 0 else it.toInt() } }.toIntArray()

internal fun rows(values: IntArray, size: Int = 4): List<String> =
	(0 until size).map { row -> (0 until size).joinToString(" ") { col -> values[row * size + col].let { if (it == 0) "." else "$it" } } }

internal fun rows(vararg lines: String): List<String> = rows(board(*lines), lines.size)

internal fun game(vararg rows: String, score: Int = 0, seed: Long = 0L): Game2048State =
	Game2048State.of(Game2048Variant.CLASSIC, board(*rows), score, seed)

internal fun Game2048State.cells(): IntArray = IntArray(cellCount) { value(it) }

internal fun Game2048State.ids(): IntArray = IntArray(cellCount) { tileId(it) }

internal val Game2048State.moved: Game2048Event.Moved
	get() = lastEvent as? Game2048Event.Moved ?: error("Last event is not a move: $lastEvent")

/** The board right after the slide of the last move, i.e. without the tile it spawned. */
internal fun Game2048State.withoutSpawn(): List<String> = rows(cells().also { it[moved.spawn.index] = 0 }, size)
