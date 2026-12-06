package de.xclipsen.ircbridge.minigame.games.snake

import de.xclipsen.ircbridge.minigame.games.snake.logic.SnakeBoard
import de.xclipsen.ircbridge.minigame.games.snake.logic.SnakeDirection
import de.xclipsen.ircbridge.minigame.games.snake.logic.SnakeSpeed
import de.xclipsen.ircbridge.minigame.games.snake.logic.SnakeState
import de.xclipsen.ircbridge.minigame.games.snake.logic.SnakeStatus
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * A game from rows of '.' (free), '*' (food) and 'a'..'z' (the snake, 'a' = head, then 'b', 'c', …).
 * Without '*' the food is spawned from [seed]. The game is started unless [start] is false.
 */
internal fun snake(vararg rows: String, heading: SnakeDirection? = null, seed: Long = 0L, start: Boolean = true): SnakeState {
	require(rows.isNotEmpty() && rows.all { it.length == rows[0].length }) { "Ragged layout" }
	val board = SnakeBoard(rows[0].length, rows.size)
	val chars = rows.joinToString("")
	val body = chars.withIndex().filter { it.value in 'a'..'z' }.sortedBy { it.value }.map { it.index }
	require(chars.filter { it in 'a'..'z' }.toSortedSet().toList() == ('a' until 'a' + body.size).toList()) { "Segments must be a, b, c, … without gaps" }
	val food = chars.indexOf('*').takeIf { it >= 0 }
	val game = SnakeState.of(board, body, food, heading, seed)
	return if (start) game.start() else game
}

/** The board as [snake] draws it. */
internal fun SnakeState.picture(): List<String> = (0 until board.height).map { row ->
	(0 until board.width).joinToString("") { col ->
		val cell = board.index(col, row)
		val segment = segmentAt(cell)
		when {
			segment in 0..25 -> ('a' + segment).toString()
			segment >= 0 -> "#"
			cell == food -> "*"
			else -> "."
		}
	}
}

/** Exactly the time until the next step is due. */
internal fun SnakeState.step(): SnakeState = advance(stepIntervalMillis - sinceStepMillis)

internal fun SnakeState.steps(count: Int): SnakeState = (1..count).fold(this) { game, _ -> game.step() }

internal fun SnakeBoard.at(col: Int, row: Int): Int = index(col, row)

/** Structural invariants that must hold after every input. */
internal fun SnakeState.assertConsistent(context: String = "") {
	val body = body
	assertEquals(length, body.size, context)
	assertEquals(head, body.first(), context)
	assertEquals(tail, body.last(), context)
	assertEquals(body.size, body.toSet().size, "body cells are distinct $context")
	assertTrue(body.all(board::contains), "body on the board $context")
	assertNull(body.zipWithNext().firstOrNull { (a, b) -> board.direction(a, b) == null }, "segments touch $context")
	val expected = IntArray(board.cells) { -1 }
	body.forEachIndexed { index, cell -> expected[cell] = index }
	assertContentEquals(expected, IntArray(board.cells) { segmentAt(it) }, "segmentAt $context")
	assertEquals(body, List(length) { segment(it) }, context)

	if (status == SnakeStatus.WON) {
		assertEquals(board.cells, length, "a won game fills the board $context")
		assertEquals(-1, food, context)
	} else {
		assertTrue(board.contains(food), "food on the board $context")
		assertEquals(-1, segmentAt(food), "food never lies on the snake $context")
	}
	assertEquals(level, SnakeSpeed.level(length), context)
	assertTrue(pendingTurns.size <= SnakeState.MAX_QUEUED_TURNS, context)
	(listOf(heading) + pendingTurns).zipWithNext().forEach { (a, b) ->
		assertTrue(b != a && b != a.opposite, "buffered turns never repeat or reverse $context")
	}
	if (status == SnakeStatus.RUNNING) assertTrue(sinceStepMillis in 0 until stepIntervalMillis, "step timer in range $context")
	assertEquals(status == SnakeStatus.LOST, crash != null, context)
	val step = lastStep
	if (step != null && !isLost) {
		assertEquals(head, step.to, context)
		assertEquals(step.ate, step.vacated == -1, context)
	}
}
