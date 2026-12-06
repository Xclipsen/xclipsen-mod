package de.xclipsen.ircbridge.minigame.games.snake

import de.xclipsen.ircbridge.minigame.games.snake.logic.SnakeBoard
import de.xclipsen.ircbridge.minigame.games.snake.logic.SnakeCrash
import de.xclipsen.ircbridge.minigame.games.snake.logic.SnakeDeath
import de.xclipsen.ircbridge.minigame.games.snake.logic.SnakeDirection
import de.xclipsen.ircbridge.minigame.games.snake.logic.SnakeDirection.DOWN
import de.xclipsen.ircbridge.minigame.games.snake.logic.SnakeDirection.LEFT
import de.xclipsen.ircbridge.minigame.games.snake.logic.SnakeDirection.RIGHT
import de.xclipsen.ircbridge.minigame.games.snake.logic.SnakeDirection.UP
import de.xclipsen.ircbridge.minigame.games.snake.logic.SnakeState
import de.xclipsen.ircbridge.minigame.games.snake.logic.SnakeStatus
import de.xclipsen.ircbridge.minigame.games.snake.logic.SnakeStep
import de.xclipsen.ircbridge.minigame.games.snake.logic.SnakeVariant
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

class SnakeRulesTest {
	@Test
	fun startsReadyOnTheClassicBoard() {
		val game = SnakeState.create(SnakeVariant.CLASSIC, Random(7))
		val board = game.board
		assertEquals(SnakeBoard(20, 15), board)
		assertEquals(SnakeStatus.READY, game.status)
		assertEquals(listOf(board.at(6, 7), board.at(5, 7), board.at(4, 7)), game.body)
		assertEquals(RIGHT, game.heading)
		assertEquals(emptyList(), game.pendingTurns)
		assertEquals(0, game.score)
		assertEquals(1, game.level)
		assertEquals(170, game.stepIntervalMillis)
		assertEquals(0L, game.elapsedMillis)
		assertEquals(0, game.stepCount)
		assertNull(game.lastStep)
		assertNull(game.crash)
		game.assertConsistent()
	}

	@Test
	fun theVariantIdIsPermanent() {
		// It keys the stored best scores, so it must never change.
		assertEquals("classic", SnakeVariant.CLASSIC.id)
		assertEquals(SnakeVariant.CLASSIC, SnakeVariant.DEFAULT)
	}

	@Test
	fun nothingMovesBeforeTheFirstKey() {
		val game = SnakeState.create(SnakeVariant.CLASSIC, Random(1))
		assertSame(game, game.advance(10_000))
		assertSame(game, game.advance(50))
		assertSame(game, game.pause())
	}

	@Test
	fun theReverseKeyDoesNotStartTheGame() {
		val game = SnakeState.create(SnakeVariant.CLASSIC, Random(1))
		assertSame(game, game.turn(LEFT))
	}

	@Test
	fun aDirectionKeyStartsAndTurns() {
		val ready = SnakeState.create(SnakeVariant.CLASSIC, Random(1))
		val game = ready.turn(UP)
		assertEquals(SnakeStatus.RUNNING, game.status)
		assertEquals(listOf(UP), game.pendingTurns)
		assertEquals(UP, game.nextDirection)
		val moved = game.step()
		assertEquals(ready.board.neighbour(ready.head, UP), moved.head)
		assertEquals(UP, moved.heading)
		assertEquals(emptyList(), moved.pendingTurns)
	}

	@Test
	fun theHeadingKeyOrStartGoesStraightOn() {
		val ready = SnakeState.create(SnakeVariant.CLASSIC, Random(1))
		for (started in listOf(ready.turn(RIGHT), ready.start())) {
			assertEquals(SnakeStatus.RUNNING, started.status)
			assertEquals(emptyList(), started.pendingTurns)
			assertEquals(ready.board.neighbour(ready.head, RIGHT), started.step().head)
		}
	}

	@Test
	fun movesOneCellPerStep() {
		val game = snake(
			".....",
			"cba..",
			".....",
			"*....",
		)
		val waiting = game.advance(game.stepIntervalMillis - 1L)
		assertEquals(game.body, waiting.body)
		assertEquals(0, waiting.stepCount)

		val moved = waiting.advance(1)
		assertEquals(
			listOf(
				".....",
				".cba.",
				".....",
				"*....",
			),
			moved.picture(),
		)
		assertEquals(1, moved.stepCount)
		assertEquals(SnakeStep(RIGHT, from = game.board.at(2, 1), to = game.board.at(3, 1), vacated = game.board.at(0, 1), ate = false, spawnedFood = -1, levelUp = false), moved.lastStep)
		moved.assertConsistent()
	}

	@Test
	fun bufferedTurnsAreUsedOnePerStep() {
		val game = snake(
			".....",
			".....",
			"cba..",
			"....*",
		).turn(UP).turn(LEFT)
		assertEquals(listOf(UP, LEFT), game.pendingTurns)
		val first = game.step()
		assertEquals(listOf(LEFT), first.pendingTurns)
		val second = first.step()
		// A U-turn over two steps is fine; only reversing into the neck is not.
		assertEquals(
			listOf(
				".....",
				".ab..",
				"..c..",
				"....*",
			),
			second.picture(),
		)
		assertEquals(emptyList(), second.pendingTurns)
		assertEquals(LEFT, second.heading)
	}

	@Test
	fun theBufferHoldsAtMostTwoTurns() {
		val game = snake(
			".....",
			".....",
			"cba..",
			"....*",
		).turn(UP).turn(LEFT)
		assertSame(game, game.turn(DOWN))
		assertSame(game, game.turn(UP))
		assertEquals(listOf(UP, LEFT), game.pendingTurns)
		// One slot frees up per step.
		assertEquals(listOf(LEFT, DOWN), game.step().turn(DOWN).pendingTurns)
	}

	@Test
	fun reversingIsIgnoredAgainstTheLastBufferedDirection() {
		val game = snake(
			".....",
			".....",
			"cba..",
			"....*",
		)
		assertSame(game, game.turn(LEFT), "reverse of the heading")
		assertSame(game, game.turn(RIGHT), "already the heading")
		val up = game.turn(UP)
		assertSame(up, up.turn(DOWN), "reverse of the buffered turn")
		assertSame(up, up.turn(UP), "same as the buffered turn")
		assertEquals(listOf(UP, RIGHT), up.turn(RIGHT).pendingTurns, "back to the heading after a buffered turn")
	}

	@Test
	fun aQuickDoubleTapCannotReverseIntoTheNeck() {
		// Heading right: UP then DOWN within one step must not make the head turn back into the body.
		val game = snake(
			".....",
			".....",
			"cba..",
			"....*",
		)
		val tapped = game.turn(UP).turn(DOWN)
		assertEquals(listOf(UP), tapped.pendingTurns)
		val moved = tapped.step().step()
		assertEquals(SnakeStatus.RUNNING, moved.status)
		assertEquals(UP, moved.heading)
	}

	@Test
	fun wallsKill() {
		val cases = listOf(
			RIGHT to arrayOf("....", ".cba", "...*"),
			LEFT to arrayOf("....", "abc.", "...*"),
			UP to arrayOf(".a..", ".b..", ".c.*"),
			DOWN to arrayOf("*c..", ".b..", ".a.."),
		)
		for ((direction, rows) in cases) {
			val game = snake(*rows)
			val lost = game.step()
			assertEquals(SnakeStatus.LOST, lost.status, "$direction")
			assertEquals(SnakeCrash(SnakeDeath.WALL, direction, -1), lost.crash)
			assertEquals(game.picture(), lost.picture(), "the snake stays where it was")
			assertEquals(direction, lost.heading)
			assertEquals(0, lost.stepCount)
			lost.assertConsistent("$direction")
		}
	}

	@Test
	fun turningIntoAWallKills() {
		val game = snake(
			"cba.",
			"....",
			"...*",
		)
		val lost = game.turn(UP).step()
		assertEquals(SnakeCrash(SnakeDeath.WALL, UP, -1), lost.crash)
		assertEquals(emptyList(), lost.pendingTurns)
	}

	@Test
	fun runningIntoTheBodyKills() {
		val game = snake(
			".....",
			".cb..",
			".da..",
			".e..*",
		)
		assertEquals(DOWN, game.heading)
		val lost = game.turn(LEFT).step()
		assertEquals(SnakeStatus.LOST, lost.status)
		assertEquals(SnakeCrash(SnakeDeath.SELF, LEFT, game.board.at(1, 2)), lost.crash)
		assertEquals(3, lost.segmentAt(lost.crash!!.cell))
		assertEquals(game.body, lost.body)
		lost.assertConsistent()
	}

	@Test
	fun followingTheTailIsAllowed() {
		val game = snake(
			"ab.",
			"dc*",
		)
		assertEquals(LEFT, game.heading)
		val moved = game.turn(DOWN).step()
		assertEquals(SnakeStatus.RUNNING, moved.status)
		assertEquals(
			listOf(
				"bc.",
				"ad*",
			),
			moved.picture(),
		)
		assertEquals(game.tail, moved.lastStep!!.vacated)
		assertEquals(game.tail, moved.head)
		moved.assertConsistent()
	}

	@Test
	fun eatingGrowsScoresAndSpawnsNewFood() {
		// A seed whose next food is not right in front of the head, so the second step shows plain movement.
		val (game, fed) = generateSequence(0L) { it + 1 }
			.map { seed -> snake("......", "cba*..", "......", seed = seed) }
			.map { it to it.step() }
			.first { (start, fed) -> fed.food != start.board.at(4, 1) }
		assertEquals(1, fed.score)
		assertEquals(4, fed.length)
		assertEquals(listOf(game.board.at(3, 1), game.board.at(2, 1), game.board.at(1, 1), game.board.at(0, 1)), fed.body)
		val step = fed.lastStep!!
		assertTrue(step.ate)
		assertEquals(-1, step.vacated, "the tail stays put while growing")
		assertEquals(fed.food, step.spawnedFood)
		assertEquals(-1, fed.segmentAt(fed.food))
		fed.assertConsistent()

		val next = fed.step()
		assertEquals(4, next.length, "growth is one cell per food")
		assertEquals(game.board.at(0, 1), next.lastStep!!.vacated)
	}

	@Test
	fun foodOnlyAppearsOnFreeCells() {
		for (seed in 0L until 60L) {
			val fed = snake(
				"cba*",
				"def.",
				seed = seed,
			).step()
			assertEquals(fed.board.at(3, 1), fed.food, "the only free cell, seed $seed")
		}
		for (seed in 0L until 200L) {
			val game = SnakeState.create(SnakeVariant.CLASSIC, Random(seed))
			assertEquals(-1, game.segmentAt(game.food), "seed $seed")
		}
	}

	@Test
	fun foodIsSpreadOverTheWholeBoard() {
		val board = SnakeVariant.CLASSIC.board
		val seen = (0L until 3_000L).map { SnakeState.create(board, Random(it)).food }.toSet()
		// 297 free cells; 3000 uniform draws miss a given cell with probability ~4e-5.
		assertEquals(board.cells - SnakeState.START_LENGTH, seen.size)
	}

	@Test
	fun fillingTheBoardWins() {
		val game = snake("ba*")
		val won = game.step()
		assertEquals(SnakeStatus.WON, won.status)
		assertEquals(-1, won.food)
		assertEquals(1, won.score)
		assertEquals(SnakeStep(RIGHT, from = 1, to = 2, vacated = -1, ate = true, spawnedFood = -1, levelUp = false), won.lastStep)
		won.assertConsistent()
		assertSame(won, won.advance(50))
		assertSame(won, won.turn(LEFT))
		assertSame(won, won.start())
		assertSame(won, won.togglePause())
	}

	@Test
	fun aLostGameIgnoresEveryInput() {
		val lost = snake(
			"....",
			".cba",
			"*...",
		).step()
		assertEquals(SnakeStatus.LOST, lost.status)
		assertSame(lost, lost.advance(1_000))
		assertSame(lost, lost.turn(UP))
		assertSame(lost, lost.start())
		assertSame(lost, lost.pause())
		assertSame(lost, lost.togglePause())
	}

	@Test
	fun sameSeedReplaysTheSameGame() {
		fun play(seed: Long): List<Int> {
			var game = SnakeState.create(SnakeVariant.CLASSIC, Random(seed)).start()
			val foods = mutableListOf(game.food)
			repeat(200) {
				game = game.advance(50)
				if (game.lastStep?.ate == true) foods += game.food
			}
			return foods + game.body
		}
		assertEquals(play(5), play(5))
		assertTrue((0L until 10L).map(::play).toSet().size > 1)
	}

	@Test
	fun boardGeometry() {
		val board = SnakeBoard(20, 15)
		assertEquals(300, board.cells)
		assertEquals(-1, board.neighbour(board.at(19, 3), RIGHT))
		assertEquals(-1, board.neighbour(board.at(0, 3), LEFT))
		assertEquals(-1, board.neighbour(board.at(4, 0), UP))
		assertEquals(-1, board.neighbour(board.at(4, 14), DOWN))
		assertEquals(board.at(5, 3), board.neighbour(board.at(4, 3), RIGHT))
		assertEquals(UP, board.direction(board.at(4, 3), board.at(4, 2)))
		assertNull(board.direction(board.at(19, 0), board.at(0, 1)), "row ends do not touch")
		assertNull(board.direction(board.at(4, 3), board.at(5, 4)), "diagonals do not touch")
		for (direction in SnakeDirection.entries) assertEquals(direction, direction.opposite.opposite)
	}

	@Test
	fun rejectsBrokenSetups() {
		val board = SnakeBoard(4, 3)
		assertFailsWith<IllegalArgumentException> { SnakeState.of(board, listOf(0, 5)) }
		assertFailsWith<IllegalArgumentException> { SnakeState.of(board, listOf(1, 0), heading = LEFT) }
		assertFailsWith<IllegalArgumentException> { SnakeState.of(board, listOf(1, 0), food = 0) }
		assertFailsWith<IllegalArgumentException> { SnakeState.of(board, listOf(1, 1)) }
		assertFailsWith<IllegalArgumentException> { SnakeState.create(SnakeBoard(3, 3), Random(0)) }
	}
}
