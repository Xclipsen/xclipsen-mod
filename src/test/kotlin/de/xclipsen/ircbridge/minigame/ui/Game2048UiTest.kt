package de.xclipsen.ircbridge.minigame.ui

import de.xclipsen.ircbridge.XclipsenMotion
import de.xclipsen.ircbridge.minigame.games.game2048.Game2048Motion
import de.xclipsen.ircbridge.minigame.games.game2048.Game2048Preview
import de.xclipsen.ircbridge.minigame.games.game2048.Game2048Texts
import de.xclipsen.ircbridge.minigame.games.game2048.logic.Game2048Direction
import de.xclipsen.ircbridge.minigame.games.game2048.logic.Game2048Event
import de.xclipsen.ircbridge.minigame.games.game2048.logic.Game2048State
import de.xclipsen.ircbridge.minigame.games.game2048.logic.Game2048Variant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The 2048 screen's texts, animation timeline and pointer preview (UI test, not core harness). */
class Game2048UiTest {
	private val now = 10_000L
	private val landed = now + Game2048Motion.SLIDE_MILLIS

	private fun board(vararg values: Int) = Game2048State.of(Game2048Variant.CLASSIC, values)

	// ── Texts ────────────────────────────────────────────────────────────────

	@Test
	fun `numbers are grouped and times read like a clock`() {
		assertEquals("0", Game2048Texts.number(0))
		assertEquals("1,234,567", Game2048Texts.number(1_234_567))
		assertEquals("0:00", Game2048Texts.time(0))
		assertEquals("1:05", Game2048Texts.time(65_999))
		assertEquals("1:02:03", Game2048Texts.time(3_723_000))
	}

	@Test
	fun `hub summary shows the best score and the biggest tile`() {
		assertNull(Game2048Texts.bestSummary(null, null))
		assertEquals("Best: 312", Game2048Texts.bestSummary(312, null))
		assertEquals("Best: 20,480 · top tile 2048", Game2048Texts.bestSummary(20_480, 2_048))
	}

	@Test
	fun `status follows the game from the first hint to game over`() {
		val fresh = board(2, 2, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0)
		assertTrue("WASD" in Game2048Texts.status(fresh, confirming = false, newBest = false))
		assertTrue(Game2048Texts.status(fresh, confirming = true, newBest = false).startsWith("Start over?"))
		val played = fresh.move(Game2048Direction.LEFT)
		assertEquals("Move 1 · biggest tile 4 · U undoes", Game2048Texts.status(played, confirming = false, newBest = false))
		assertTrue(Game2048Texts.status(played, confirming = false, newBest = true).endsWith("New best!"))
		val stuck = board(2, 4, 2, 4, 4, 2, 4, 2, 2, 4, 2, 4, 4, 2, 4, 2)
		assertEquals("No moves left · N starts a new game", Game2048Texts.status(stuck, confirming = false, newBest = false))
		assertEquals("Classic 4×4 · reach 2048", Game2048Texts.subtitle(fresh))
	}

	@Test
	fun `game over subtitle compares with the best before the game`() {
		assertEquals("Score 1,234 · New best!", Game2048Texts.overSubtitle(1_234, newBest = true, previousBest = 1_000))
		assertEquals("Score 1,234 · best 5,000", Game2048Texts.overSubtitle(1_234, newBest = false, previousBest = 5_000))
		assertEquals("Score 1,234", Game2048Texts.overSubtitle(1_234, newBest = false, previousBest = null))
	}

	// ── Motion ───────────────────────────────────────────────────────────────

	@Test
	fun `a move slides first, then pops the merge and grows the spawn`() {
		val after = board(2, 2, 0, 0, 0, 4, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0).move(Game2048Direction.LEFT)
		val moved = assertIs<Game2048Event.Moved>(after.lastEvent)
		val motion = Game2048Motion(16).apply { onChange(after, now) }
		assertEquals(0f, motion.slideProgress(now))
		assertEquals(1f, motion.slideProgress(landed))
		assertEquals(0f, motion.tileScale(moved.spawn.index, landed))
		assertEquals(1f, motion.tileScale(moved.spawn.index, landed + XclipsenMotion.STANDARD_MILLIS))
		assertTrue(motion.tileScale(0, landed + Game2048Motion.POP_MILLIS / 2) > 1.05f)
		assertEquals(1f, motion.tileScale(0, landed + Game2048Motion.POP_MILLIS))
		assertEquals(1f, motion.tileScale(4, landed), "tiles that only slid do not pop")
		assertTrue(motion.hasUpperSlides)
		assertEquals(1, moved.slides.indices.count { motion.isUpperSlide(it) }, "only the second tile of the pair is drawn on top")
		assertEquals(0f, motion.goalAlpha(landed + XclipsenMotion.STANDARD_MILLIS))
		assertEquals(0L, motion.overAt)
	}

	@Test
	fun `the first 2048 shows a banner that fades out by itself`() {
		val after = board(1024, 1024, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0).move(Game2048Direction.LEFT)
		assertTrue(assertIs<Game2048Event.Moved>(after.lastEvent).reachedGoal)
		val motion = Game2048Motion(16).apply { onChange(after, now) }
		assertEquals(0f, motion.goalAlpha(landed - 1))
		assertEquals(1f, motion.goalAlpha(landed + XclipsenMotion.STANDARD_MILLIS))
		assertEquals(0f, motion.goalAlpha(landed + Game2048Motion.GOAL_BANNER_MILLIS))
		motion.onChange(after.move(Game2048Direction.RIGHT), landed + 50)
		assertEquals(0f, motion.goalAlpha(landed + 500), "the banner belongs to the move that built the tile")
	}

	@Test
	fun `the game over veil waits until the last tile has landed`() {
		// Only the bottom row can slide; whatever spawns, the board is stuck afterwards.
		val after = board(2, 4, 2, 4, 4, 2, 4, 2, 2, 4, 2, 8, 16, 32, 4, 4).move(Game2048Direction.LEFT)
		assertTrue(after.isOver)
		val motion = Game2048Motion(16).apply { onChange(after, now) }
		assertEquals(landed + XclipsenMotion.STANDARD_MILLIS + Game2048Motion.OVER_PAUSE_MILLIS, motion.overAt)
		motion.show(after, now)
		assertEquals(now, motion.overAt, "a resumed finished game shows the veil at once")
	}

	@Test
	fun `undo slides back and a refused move bumps the board`() {
		val after = board(2, 2, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0).move(Game2048Direction.LEFT)
		val undone = after.undo()
		val motion = Game2048Motion(16).apply { onChange(undone, now) }
		assertIs<Game2048Event.Undone>(motion.event)
		assertTrue(motion.slideProgress(now + 10) < 1f)
		assertTrue(motion.hasUpperSlides)
		motion.bump(Game2048Direction.UP, now)
		assertEquals(Game2048Direction.UP, motion.bumpDirection)
		assertEquals(0f, motion.bumpProgress(now))
		assertTrue(motion.bumpProgress(now + Game2048Motion.BUMP_MILLIS / 3) > 0.5f)
		assertEquals(0f, motion.bumpProgress(now + Game2048Motion.BUMP_MILLIS))
	}

	@Test
	fun `new game tiles grow in one after the other`() {
		val game = Game2048State.create(Game2048Variant.CLASSIC, kotlin.random.Random(5))
		val spawns = assertIs<Game2048Event.Started>(game.lastEvent).spawns
		val motion = Game2048Motion(16).apply { onChange(game, now) }
		assertEquals(0f, motion.tileScale(spawns[0].index, now))
		assertTrue(motion.tileScale(spawns[0].index, now + Game2048Motion.SPAWN_STAGGER_MILLIS) > 0f)
		assertEquals(0f, motion.tileScale(spawns[1].index, now + Game2048Motion.SPAWN_STAGGER_MILLIS))
		assertEquals(1f, motion.slideProgress(now), "a new game has no slide")
	}

	// ── Pointer and preview ──────────────────────────────────────────────────

	@Test
	fun `clicks point to the nearest edge and swipes to their main axis`() {
		fun at(x: Double, y: Double) = Game2048Preview.directionAt(0, 0, 100, x, y, deadZone = 10.0)
		assertEquals(Game2048Direction.LEFT, at(5.0, 50.0))
		assertEquals(Game2048Direction.RIGHT, at(95.0, 40.0))
		assertEquals(Game2048Direction.UP, at(50.0, 5.0))
		assertEquals(Game2048Direction.DOWN, at(60.0, 99.0))
		assertNull(at(52.0, 47.0), "the centre is a dead zone")
		assertNull(at(-1.0, 50.0))
		assertNull(at(100.0, 50.0))
		assertEquals(Game2048Direction.RIGHT, Game2048Preview.swipeDirection(20.0, 5.0, 8.0))
		assertEquals(Game2048Direction.UP, Game2048Preview.swipeDirection(2.0, -30.0, 8.0))
		assertNull(Game2048Preview.swipeDirection(3.0, -2.0, 8.0))
	}

	@Test
	fun `preview marks the tiles that would slide and the pairs that would merge`() {
		val game = board(2, 2, 0, 0, 0, 4, 0, 0, 0, 0, 0, 0, 8, 0, 0, 0)
		val preview = Game2048Preview(16)
		preview.update(game, Game2048Direction.LEFT)
		assertTrue(preview.valid)
		assertEquals(Game2048Direction.LEFT, preview.direction)
		assertFalse(preview.moves(0))
		assertTrue(preview.moves(1))
		assertTrue(preview.moves(5))
		assertFalse(preview.moves(12), "a tile already at the wall stays")
		assertTrue(preview.merges(0) && preview.merges(1))
		assertFalse(preview.merges(5))
		preview.update(board(2, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0), Game2048Direction.UP)
		assertFalse(preview.valid, "nothing slides up from the top row")
		assertFalse(preview.moves(0))
		preview.update(game, null)
		assertFalse(preview.valid)
	}
}
