package de.xclipsen.ircbridge.minigame.games.snake

import de.xclipsen.ircbridge.minigame.games.snake.logic.SnakeBoard
import de.xclipsen.ircbridge.minigame.games.snake.logic.SnakeDeath
import de.xclipsen.ircbridge.minigame.games.snake.logic.SnakeDirection
import de.xclipsen.ircbridge.minigame.games.snake.logic.SnakeSpeed
import de.xclipsen.ircbridge.minigame.games.snake.logic.SnakeState
import de.xclipsen.ircbridge.minigame.games.snake.logic.SnakeStatus
import de.xclipsen.ircbridge.minigame.games.snake.logic.SnakeVariant
import kotlin.math.abs
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class SnakePlayoutTest {
	/** A closed path through every cell of a board with an even width: column lanes down and up, back along row 0. */
	private fun hamiltonianCycle(board: SnakeBoard): List<Int> {
		require(board.width % 2 == 0 && board.height >= 2)
		val lanes = (0 until board.width).flatMap { col ->
			val rows = if (col % 2 == 0) 1 until board.height else (board.height - 1 downTo 1)
			rows.map { board.index(col, it) }
		}
		return lanes + (board.width - 1 downTo 0).map { board.index(it, 0) }
	}

	@Test
	fun followingAHamiltonianCycleFillsTheClassicBoard() {
		val board = SnakeVariant.CLASSIC.board
		val cycle = hamiltonianCycle(board)
		assertEquals(board.cells, cycle.toSet().size)
		val next = IntArray(board.cells).also { next -> cycle.forEachIndexed { i, cell -> next[cell] = cycle[(i + 1) % cycle.size] } }

		var game = SnakeState.create(SnakeVariant.CLASSIC, Random(2026)).start()
		var levelUps = 0
		while (!game.isOver && game.stepCount < 200_000) {
			val turned = game.turn(assertNotNull(board.direction(game.head, next[game.head])))
			game = turned.step()
			assertTransition(turned, game, "step ${game.stepCount}")
			if (game.lastStep?.levelUp == true) levelUps++
		}

		assertEquals(SnakeStatus.WON, game.status)
		assertEquals(board.cells, game.length)
		assertEquals(board.cells - SnakeState.START_LENGTH, game.score)
		assertEquals(-1, game.food)
		assertEquals(SnakeSpeed.MAX_LEVEL, game.level)
		assertEquals(SnakeSpeed.MAX_LEVEL - 1, levelUps)
		assertTrue(game.lastStep!!.ate)
		game.assertConsistent("won")
	}

	@Test
	fun randomPlayoutsKeepEveryInvariant() {
		var longest = 0
		var ate = 0
		val deaths = mutableSetOf<SnakeDeath>()
		for (seed in 0L until 40L) {
			val random = Random(seed * 31 + 7)
			var game = SnakeState.create(SnakeVariant.CLASSIC, Random(seed))
			var inputs = 0
			while (!game.isOver && inputs < 20_000) {
				val previous = game
				game = when (random.nextInt(200)) {
					0 -> game.turn(SnakeDirection.entries.random(random))
					1 -> game.togglePause()
					in 2..9 -> game.start()
					in 10..19 -> game.advance(random.nextLong(200, 5_000))
					in 20..99 -> if (game.pendingTurns.isEmpty()) game.turn(botDirection(game, random)) else game
					else -> game.advance(random.nextLong(0, 120))
				}
				inputs++
				assertTransition(previous, game, "seed $seed input $inputs")
				if (game.lastStep?.ate == true && game.stepCount != previous.stepCount) ate++
			}
			longest = maxOf(longest, game.length)
			game.crash?.let { deaths += it.cause }
		}
		// The playouts must really exercise growth, several speed levels and both ways to die.
		assertTrue(ate > 100, "apples eaten: $ate")
		assertTrue(SnakeSpeed.level(longest) >= 3, "longest snake: $longest")
		assertEquals(SnakeDeath.entries.toSet(), deaths)
	}

	/** Greedy towards the food, preferring moves that keep enough room to survive; random among equals. */
	private fun botDirection(game: SnakeState, random: Random): SnakeDirection {
		val board = game.board
		val foodCol = board.col(game.food)
		val foodRow = board.row(game.food)
		return SnakeDirection.entries
			.filter { it != game.heading.opposite }
			.shuffled(random)
			.sortedWith(
				compareByDescending<SnakeDirection> { room(game, board.neighbour(game.head, it)).coerceAtMost(game.length + 1) }
					.thenBy { direction ->
						val target = board.neighbour(game.head, direction)
						if (target < 0) Int.MAX_VALUE else abs(board.col(target) - foodCol) + abs(board.row(target) - foodRow)
					},
			)
			.first()
	}

	/** Free cells reachable from [start] (the tail counts as free), 0 when [start] itself kills. */
	private fun room(game: SnakeState, start: Int): Int {
		fun open(cell: Int) = cell >= 0 && (!game.isSnake(cell) || cell == game.tail)
		if (!open(start)) return 0
		val seen = BooleanArray(game.board.cells).also { it[start] = true }
		val queue = ArrayDeque(listOf(start))
		var count = 0
		while (queue.isNotEmpty()) {
			val cell = queue.removeFirst()
			count++
			for (direction in SnakeDirection.entries) {
				val neighbour = game.board.neighbour(cell, direction)
				if (open(neighbour) && !seen[neighbour]) {
					seen[neighbour] = true
					queue.addLast(neighbour)
				}
			}
		}
		return count
	}

	/** Everything one input may change, checked against the state before it. */
	private fun assertTransition(previous: SnakeState, next: SnakeState, context: String) {
		next.assertConsistent(context)
		assertTrue(next.elapsedMillis >= previous.elapsedMillis, context)
		assertTrue(next.score >= previous.score, context)
		assertTrue(next.stepCount - previous.stepCount in 0..1, "at most one step per input $context")

		if (next.isLost && !previous.isLost) {
			val crash = assertNotNull(next.crash)
			assertEquals(previous.body, next.body, "a crash does not move the snake $context")
			assertEquals(previous.stepCount, next.stepCount, context)
			val target = previous.board.neighbour(previous.head, crash.direction)
			when (crash.cause) {
				SnakeDeath.WALL -> assertEquals(-1, target, context)
				SnakeDeath.SELF -> {
					assertEquals(target, crash.cell, context)
					assertTrue(previous.segmentAt(target) >= 1 && target != previous.tail, context)
				}
			}
		} else if (next.stepCount != previous.stepCount) {
			val step = assertNotNull(next.lastStep)
			assertEquals(previous.head, step.from, context)
			assertEquals(previous.board.neighbour(previous.head, step.direction), step.to, context)
			assertEquals(previous.nextDirection, step.direction, "the first buffered turn is used $context")
			assertEquals(step.to == previous.food, step.ate, context)
			if (step.ate) {
				assertEquals(previous.length + 1, next.length, context)
				assertEquals(previous.score + 1, next.score, context)
				assertEquals(next.food, step.spawnedFood, context)
			} else {
				assertEquals(previous.length, next.length, context)
				assertEquals(previous.tail, step.vacated, context)
				assertEquals(previous.food, next.food, context)
			}
			assertEquals(next.level > previous.level, step.levelUp, context)
			assertEquals(previous.body.take(next.length - 1), next.body.drop(1), "the body follows the head $context")
		} else {
			assertEquals(previous.body, next.body, context)
			assertEquals(previous.food, next.food, context)
		}
	}
}
