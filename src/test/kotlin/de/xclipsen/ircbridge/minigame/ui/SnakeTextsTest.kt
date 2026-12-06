package de.xclipsen.ircbridge.minigame.ui

import de.xclipsen.ircbridge.minigame.games.snake.SnakeTexts
import de.xclipsen.ircbridge.minigame.games.snake.logic.SnakeBoard
import de.xclipsen.ircbridge.minigame.games.snake.logic.SnakeDeath
import de.xclipsen.ircbridge.minigame.games.snake.logic.SnakeDirection
import de.xclipsen.ircbridge.minigame.games.snake.logic.SnakeState
import de.xclipsen.ircbridge.minigame.games.snake.logic.SnakeStatus
import de.xclipsen.ircbridge.minigame.games.snake.logic.SnakeVariant
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SnakeTextsTest {
	@Test
	fun `time, apples and speed formats`() {
		assertEquals("0:00", SnakeTexts.time(-5))
		assertEquals("0:07", SnakeTexts.time(7_900))
		assertEquals("12:34", SnakeTexts.time(754_000))
		assertEquals("1:02:03", SnakeTexts.time(3_723_000))
		assertEquals("1 apple", SnakeTexts.apples(1))
		assertEquals("0 apples", SnakeTexts.apples(0))
		assertEquals("5.8/s", SnakeTexts.speed(170))
		assertEquals("11.7/s", SnakeTexts.speed(85))
	}

	@Test
	fun `status follows the game from ready to running and paused`() {
		val ready = SnakeState.create(SnakeVariant.CLASSIC, Random(7))
		assertEquals("20×15 field · Level 1", SnakeTexts.subtitle(ready))
		assertTrue(SnakeTexts.status(ready, newBest = false, previousBest = null).startsWith(SnakeTexts.READY_HINT))
		val running = ready.start()
		assertEquals("Level 1 · 5 apples to the next speed-up · Space pauses", SnakeTexts.status(running, newBest = false, previousBest = null))
		assertTrue(SnakeTexts.status(running.pause(), newBest = false, previousBest = null).startsWith("Paused"))
	}

	@Test
	fun `a wall crash without apples names the wall and keeps the old best`() {
		// Head at column 2 of a 5-wide strip, facing right: two moves, then the wall.
		var game = SnakeState.of(SnakeBoard(5, 2), listOf(2, 1, 0), food = 5).start()
		repeat(3) { game = game.advance(game.stepIntervalMillis.toLong()) }
		assertEquals(SnakeStatus.LOST, game.status)
		assertEquals(SnakeDeath.WALL, game.crash?.cause)
		assertEquals("Ran into the wall with 0 apples · Best 12 · Enter or N for a new game", SnakeTexts.status(game, newBest = false, previousBest = 12))
		assertEquals("Game over", SnakeTexts.overlayTitle(game))
		assertEquals("No apples this time · Best 12", SnakeTexts.overlaySubtitle(game, newBest = false, previousBest = 12))
	}

	@Test
	fun `biting the body is named as such`() {
		// A hook on a 4×4 board: turning down from the head runs into the fourth segment.
		val body = listOf(1, 2, 6, 5, 4)
		var game = SnakeState.of(SnakeBoard(4, 4), body, food = 15).turn(SnakeDirection.DOWN)
		game = game.advance(game.stepIntervalMillis.toLong())
		assertEquals(SnakeDeath.SELF, game.crash?.cause)
		assertTrue(SnakeTexts.status(game, newBest = false, previousBest = null).startsWith("Bit your own tail with 0 apples"))
	}

	@Test
	fun `best texts`() {
		assertNull(SnakeTexts.bestSummary(null))
		assertEquals("Best: 42 apples", SnakeTexts.bestSummary(42))
		assertEquals("Faster! Level 4", SnakeTexts.levelUp(4))
	}
}
