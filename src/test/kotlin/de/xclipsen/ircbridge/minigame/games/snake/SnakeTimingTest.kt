package de.xclipsen.ircbridge.minigame.games.snake

import de.xclipsen.ircbridge.minigame.games.snake.logic.SnakeDirection.DOWN
import de.xclipsen.ircbridge.minigame.games.snake.logic.SnakeDirection.LEFT
import de.xclipsen.ircbridge.minigame.games.snake.logic.SnakeDirection.UP
import de.xclipsen.ircbridge.minigame.games.snake.logic.SnakeSpeed
import de.xclipsen.ircbridge.minigame.games.snake.logic.SnakeState
import de.xclipsen.ircbridge.minigame.games.snake.logic.SnakeStatus
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

class SnakeTimingTest {
	private fun corridor(start: Boolean = true): SnakeState = snake(
		"........",
		"cba.....",
		"........",
		".......*",
		start = start,
	)

	@Test
	fun speedLevelsFollowTheLength() {
		assertEquals(1, SnakeSpeed.level(SnakeState.START_LENGTH))
		assertEquals(1, SnakeSpeed.level(7))
		assertEquals(2, SnakeSpeed.level(8))
		assertEquals(SnakeSpeed.MAX_LEVEL, SnakeSpeed.level(48))
		assertEquals(SnakeSpeed.MAX_LEVEL, SnakeSpeed.level(300))
		assertEquals(1, SnakeSpeed.level(1), "test boards may start shorter")

		val intervals = (1..SnakeSpeed.MAX_LEVEL).map(SnakeSpeed::stepMillis)
		assertEquals(170, intervals.first())
		assertEquals(85, intervals.last())
		assertTrue(intervals.zipWithNext().all { (a, b) -> b < a }, "every level is faster: $intervals")

		assertEquals(5, SnakeSpeed.growthToNextLevel(3))
		assertEquals(1, SnakeSpeed.growthToNextLevel(7))
		assertEquals(5, SnakeSpeed.growthToNextLevel(8))
		assertNull(SnakeSpeed.growthToNextLevel(48))
	}

	@Test
	fun theFifthAppleLevelsUp() {
		val game = snake("gfedcba*....")
		assertEquals(1, game.applesToNextLevel)
		val fed = game.step()
		assertEquals(2, fed.level)
		assertEquals(155, fed.stepIntervalMillis)
		assertTrue(fed.lastStep!!.levelUp)
		assertEquals(5, fed.applesToNextLevel)
		assertFalse(fed.step().lastStep!!.levelUp)
	}

	@Test
	fun oneStepPerInterval() {
		var game = corridor()
		repeat(3) { game = game.advance(50) }
		assertEquals(0, game.stepCount)
		assertEquals(150L, game.sinceStepMillis)
		game = game.advance(50)
		assertEquals(1, game.stepCount)
		assertEquals(30L, game.sinceStepMillis, "the rest of the delta counts towards the next step")
		assertEquals(200L, game.elapsedMillis)
	}

	@Test
	fun aLongDeltaMovesAtMostOneCell() {
		val game = corridor().advance(10_000)
		assertEquals(1, game.stepCount)
		assertEquals(0L, game.sinceStepMillis)
		assertEquals(170L, game.elapsedMillis, "time beyond one step interval is dropped")
	}

	@Test
	fun leftoverTimeIsKeptBelowAFasterInterval() {
		val game = snake("gfedcba*....").advance(169).advance(170)
		assertEquals(1, game.stepCount)
		assertEquals(155, game.stepIntervalMillis)
		assertEquals(154L, game.sinceStepMillis)
		assertEquals(2, game.advance(1).stepCount)
	}

	@Test
	fun theTimerRunsOnlyWhileRunning() {
		val ready = corridor(start = false)
		assertSame(ready, ready.advance(500))
		var game = ready.start().advance(50).advance(50).advance(50)
		assertEquals(150L, game.elapsedMillis)
		game = game.pause()
		assertSame(game, game.advance(1_000))
		game = game.start().advance(10)
		assertEquals(160L, game.elapsedMillis)

		val lost = snake("....", ".cba", "*...").step()
		assertEquals(SnakeStatus.LOST, lost.status)
		assertEquals(170L, lost.elapsedMillis)
		assertSame(lost, lost.advance(1_000))
	}

	@Test
	fun pauseFreezesTheGameAndAnyKeyResumes() {
		val running = corridor().advance(60)
		val paused = running.pause()
		assertEquals(SnakeStatus.PAUSED, paused.status)
		assertSame(paused, paused.pause())
		assertSame(paused, paused.advance(500))
		assertSame(paused, paused.turn(LEFT), "the reverse key neither turns nor resumes")

		val resumed = paused.turn(UP)
		assertEquals(SnakeStatus.RUNNING, resumed.status)
		assertEquals(listOf(UP), resumed.pendingTurns)
		assertEquals(60L, resumed.sinceStepMillis, "the step timer continues where it stopped")

		assertEquals(SnakeStatus.PAUSED, running.togglePause().status)
		assertEquals(SnakeStatus.RUNNING, running.togglePause().togglePause().status)
		assertEquals(SnakeStatus.RUNNING, paused.start().status)
	}

	@Test
	fun aKeyResumesEvenWhenTheBufferIsFull() {
		val paused = corridor().turn(UP).turn(LEFT).pause()
		val resumed = paused.turn(DOWN)
		assertEquals(SnakeStatus.RUNNING, resumed.status)
		assertEquals(listOf(UP, LEFT), resumed.pendingTurns)
	}

	@Test
	fun stepProgressDrivesTheSlideBetweenCells() {
		val game = corridor()
		assertEquals(1f, game.advance(80).stepProgress(), "nothing to animate before the first step")
		val moved = game.step()
		assertEquals(0f, moved.stepProgress())
		val halfway = moved.advance(85)
		assertEquals(0.5f, halfway.stepProgress())
		assertEquals(0.5f, halfway.pause().stepProgress(), "a paused game does not slide on")
		assertEquals(0f, halfway.advance(85).stepProgress(), "the next step starts the next slide")
		assertEquals(1f, snake("....", ".cba", "*...").step().stepProgress())
	}
}
