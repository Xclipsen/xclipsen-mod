package de.xclipsen.ircbridge.minigame.games.game2048

import de.xclipsen.ircbridge.minigame.games.game2048.logic.Game2048Direction
import de.xclipsen.ircbridge.minigame.games.game2048.logic.Game2048Direction.DOWN
import de.xclipsen.ircbridge.minigame.games.game2048.logic.Game2048Direction.LEFT
import de.xclipsen.ircbridge.minigame.games.game2048.logic.Game2048Direction.RIGHT
import de.xclipsen.ircbridge.minigame.games.game2048.logic.Game2048Direction.UP
import de.xclipsen.ircbridge.minigame.games.game2048.logic.Game2048Event
import de.xclipsen.ircbridge.minigame.games.game2048.logic.Game2048State
import de.xclipsen.ircbridge.minigame.games.game2048.logic.Game2048Tile
import de.xclipsen.ircbridge.minigame.games.game2048.logic.Game2048Variant
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotSame
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

class Game2048StateTest {
	private val stuckAfterLeft = arrayOf(
		"8 16 32 64",
		"128 256 512 1024",
		"8 16 32 64",
		". 128 256 512",
	)

	@Test
	fun classicVariantIsFourByFourToTwoThousandFortyEight() {
		val classic = Game2048Variant.CLASSIC
		assertEquals(4, classic.size)
		assertEquals(16, classic.cells)
		assertEquals(2048, classic.goal)
		assertEquals(classic, Game2048Variant.DEFAULT)
		for (variant in Game2048Variant.entries) {
			// Ids key the account's best scores (MinigameProgress.VARIANT).
			assertTrue(Regex("^[A-Za-z0-9_]{1,24}$").matches(variant.id), variant.id)
			assertEquals(variant, Game2048Variant.fromId(variant.id))
		}
		assertNull(Game2048Variant.fromId("Classic"))
	}

	@Test
	fun newGamesStartWithTwoTiles() {
		for (seed in 0 until 300) {
			val game = Game2048State.create(Game2048Variant.CLASSIC, Random(seed))
			val tiles = game.tiles()
			assertEquals(2, tiles.size)
			assertTrue(tiles.all { it.value == 2 || it.value == 4 })
			assertEquals(setOf(1, 2), tiles.map { it.id }.toSet())
			val started = assertIs<Game2048Event.Started>(game.lastEvent)
			assertEquals(tiles.sortedBy { it.id }, started.spawns.map { Game2048Tile(it.tileId, it.value, it.index) })
			assertEquals(14, game.emptyCount)
			assertEquals(tiles.maxOf { it.value }, game.maxTile)
			assertEquals(0, game.score)
			assertEquals(0, game.moveCount)
			assertEquals(0, game.revision)
			assertFalse(game.isOver || game.hasWon || game.canUndo || game.isTimerRunning)
			assertTrue(Game2048Direction.entries.any(game::canMove))
		}
	}

	@Test
	fun theSameSeedPlaysTheSameGame() {
		val directions = List(200) { Game2048Direction.entries[it * 7 % 4] }
		fun play(seed: Int) = directions.runningFold(Game2048State.create(Game2048Variant.CLASSIC, Random(seed))) { game, direction -> game.move(direction) }
		val first = play(11)
		val second = play(11)
		for ((a, b) in first.zip(second)) {
			assertContentEquals(a.cells(), b.cells())
			assertContentEquals(a.ids(), b.ids())
			assertEquals(a.score, b.score)
		}
		assertTrue(first.zip(play(12)).any { (a, b) -> !a.cells().contentEquals(b.cells()) })
	}

	@Test
	fun spawnsAreTwoNineTimesInTenOnAnyEmptyCell() {
		val perCell = IntArray(16)
		var fours = 0
		val games = 20_000
		for (seed in 0 until games) {
			val spawns = (Game2048State.create(Game2048Variant.CLASSIC, Random(seed)).lastEvent as Game2048Event.Started).spawns
			perCell[spawns[0].index]++
			fours += spawns.count { it.value == 4 }
		}
		val ratio = fours.toDouble() / (games * 2)
		assertTrue(ratio in 0.09..0.11, "fours: $ratio")
		for (count in perCell) assertTrue(count in 1_000..1_500, "uneven cells: ${perCell.contentToString()}")
	}

	@Test
	fun aMoveSlidesMergesScoresAndSpawnsOneTile() {
		val start = game(
			"2 2 4 4",
			". . . .",
			". 8 . .",
			". . . 8",
			score = 100,
		)
		val next = start.move(LEFT)
		assertEquals(rows("4 8 . .", ". . . .", "8 . . .", "8 . . ."), next.withoutSpawn())
		assertEquals(112, next.score)
		assertEquals(1, next.moveCount)
		assertEquals(1, next.revision)
		assertTrue(next.canUndo)
		val move = next.moved
		assertEquals(LEFT, move.direction)
		assertEquals(12, move.scoreGained)
		assertFalse(move.reachedGoal)
		assertEquals(listOf(0, 1), move.merges.map { it.index })
		assertEquals(start.tiles().map { it.id }.toSet(), move.slides.map { it.tileId }.toSet())
		assertTrue(move.slides.none { it.to == move.spawn.index }, "spawned on a cell the slide left empty")
		assertTrue(move.spawn.value == 2 || move.spawn.value == 4)
		assertEquals(move.spawn.value, next.value(move.spawn.index))
		assertEquals(move.spawn.tileId, next.tileId(move.spawn.index))
		val seenIds = start.tiles().map { it.id } + move.merges.map { it.tileId }
		assertTrue(move.spawn.tileId > seenIds.max())
		assertEquals(8, next.maxTile)
		// The inputs never change: states are values.
		assertEquals(rows("2 2 4 4", ". . . .", ". 8 . .", ". . . 8"), rows(start.cells()))
		assertEquals(100, start.score)
	}

	@Test
	fun movesThatChangeNothingAreIgnored() {
		val start = game(
			"2 4 . .",
			"8 . . .",
			". . . .",
			". . . .",
		)
		assertSame(start, start.move(LEFT))
		assertSame(start, start.move(UP))
		assertFalse(start.canMove(LEFT) || start.canMove(UP))
		assertTrue(start.canMove(RIGHT) && start.canMove(DOWN))
		assertNotSame(start, start.move(RIGHT))
	}

	@Test
	fun theGameEndsWhenNoMoveIsLeft() {
		for (seed in 0L until 40L) {
			val start = game(*stuckAfterLeft, seed = seed)
			assertFalse(start.isOver)
			val over = start.move(LEFT)
			assertEquals(rows("8 16 32 64", "128 256 512 1024", "8 16 32 64", "128 256 512 ."), over.withoutSpawn())
			assertEquals(15, over.moved.spawn.index)
			assertTrue(over.isOver, "seed $seed")
			assertFalse(over.isTimerRunning)
			for (direction in Game2048Direction.entries) {
				assertFalse(over.canMove(direction))
				assertSame(over, over.move(direction))
			}
		}
	}

	@Test
	fun aFullBoardWithAPairIsNotOver() {
		val full = game("2 4 2 4", "4 2 4 2", "2 4 2 4", "4 2 8 8")
		assertFalse(full.isOver)
		assertEquals(listOf(LEFT, RIGHT), Game2048Direction.entries.filter(full::canMove))
		assertTrue(game("2 4 2 4", "4 2 4 2", "2 4 2 4", "4 2 4 2").isOver)
	}

	@Test
	fun undoTakesBackOneMoveWithoutRerollingTheSpawn() {
		val start = Game2048State.create(Game2048Variant.CLASSIC, Random(5))
		val direction = Game2048Direction.entries.first(start::canMove)
		val moved = start.move(direction).advanceTime(700)
		val undone = moved.undo()
		assertContentEquals(start.cells(), undone.cells())
		assertContentEquals(start.ids(), undone.ids())
		assertEquals(start.score, undone.score)
		assertEquals(0, undone.moveCount)
		assertEquals(1, undone.undosUsed)
		assertEquals(2, undone.revision)
		assertEquals(700, undone.elapsedMillis, "play time keeps running")
		assertEquals(Game2048Event.Undone(moved.moved), undone.lastEvent)
		assertFalse(undone.canUndo)
		assertSame(undone, undone.undo())

		val again = undone.move(direction)
		assertContentEquals(moved.cells(), again.cells())
		assertEquals(moved.score, again.score)
		assertTrue(again.moved.spawn.tileId > moved.moved.spawn.tileId, "tile ids are never reused")

		// Only one step: after two moves a single undo returns to the middle board.
		val second = Game2048Direction.entries.first(again::canMove)
		val twice = again.move(second)
		assertContentEquals(again.cells(), twice.undo().cells())
		assertFalse(twice.undo().canUndo)
		assertSame(start, start.undo())
	}

	@Test
	fun undoRescuesAFinishedGame() {
		val start = game(*stuckAfterLeft, score = 40)
		val over = start.move(LEFT)
		assertTrue(over.isOver && over.canUndo)
		val rescued = over.undo()
		assertFalse(rescued.isOver)
		assertContentEquals(start.cells(), rescued.cells())
		assertEquals(40, rescued.score)
		assertTrue(rescued.canMove(LEFT))
		assertTrue(rescued.isTimerRunning, "the clock runs again after the rescue")
		assertEquals(250L, rescued.advanceTime(250).elapsedMillis)
	}

	@Test
	fun reachingTheGoalWinsButTheGameGoesOn() {
		val start = game(
			"1024 1024 . .",
			". . . .",
			". . . .",
			". . . .",
		)
		assertFalse(start.hasWon)
		// The first move starts the clock; the spawn can never land between the two 1024s.
		val ready = start.move(DOWN).advanceTime(1_234)
		assertFalse(ready.moved.reachedGoal)
		val won = ready.move(LEFT)
		assertTrue(won.moved.reachedGoal)
		assertTrue(won.hasWon)
		assertEquals(2048, won.maxTile)
		assertEquals(1_234L, won.goalMillis)
		assertFalse(won.isOver)
		assertTrue(won.isTimerRunning)

		val later = won.advanceTime(500).move(Game2048Direction.entries.first(won::canMove))
		assertFalse(later.moved.reachedGoal)
		assertTrue(later.hasWon)
		assertEquals(1_234L, later.goalMillis)

		val undone = won.undo()
		assertFalse(undone.hasWon)
		assertNull(undone.goalMillis)
		assertTrue(undone.move(LEFT).moved.reachedGoal)
	}

	@Test
	fun onlyTheFirstGoalTileCounts() {
		val doubled = game("1024 1024 1024 1024", ". . . .", ". . . .", ". . . .").move(LEFT)
		assertTrue(doubled.moved.reachedGoal)
		assertEquals(2, doubled.moved.merges.count { it.value == 2048 })
		val bigger = doubled.move(LEFT)
		assertFalse(bigger.moved.reachedGoal)
		assertEquals(4096, bigger.maxTile)
		assertEquals(2048 + 2048 + 4096, bigger.score)
	}

	@Test
	fun theClockRunsFromTheFirstMoveUntilTheEnd() {
		val start = Game2048State.create(Game2048Variant.CLASSIC, Random(3))
		assertSame(start, start.advanceTime(1_000))
		val playing = start.move(Game2048Direction.entries.first(start::canMove))
		assertEquals(50L, playing.advanceTime(50).elapsedMillis)
		assertSame(playing, playing.advanceTime(0))
		assertSame(playing, playing.advanceTime(-5))
		val capped = playing.advanceTime(Long.MAX_VALUE)
		assertEquals(Game2048State.MAX_ELAPSED_MILLIS, capped.elapsedMillis)
		assertSame(capped, capped.advanceTime(1))
		assertEquals(playing.revision, playing.advanceTime(50).revision, "time is not an event")

		val over = game(*stuckAfterLeft).move(LEFT)
		assertSame(over, over.advanceTime(1_000))
	}

	@Test
	fun tilesListTheBoardWithStableIds() {
		val start = game("2 . . 4", ". . . .", ". 8 . .", ". . . .")
		assertEquals(
			listOf(Game2048Tile(1, 2, 0), Game2048Tile(2, 4, 3), Game2048Tile(3, 8, 9)),
			start.tiles(),
		)
		assertEquals(0, start.tileId(1))
		assertEquals(0, start.value(1))
		val moved = start.move(LEFT)
		assertEquals(2, moved.tileId(1), "a sliding tile keeps its id")
		assertEquals(3, moved.tileId(8))
	}

	@Test
	fun rejectsInvalidBoards() {
		assertFailsWith<IllegalArgumentException> { Game2048State.of(Game2048Variant.CLASSIC, IntArray(15)) }
		assertFailsWith<IllegalArgumentException> { game("3 . . .", ". . . .", ". . . .", ". . . .") }
		assertFailsWith<IllegalArgumentException> { game("1 . . .", ". . . .", ". . . .", ". . . .") }
		assertFailsWith<IllegalArgumentException> { game("2 . . .", ". . . .", ". . . .", ". . . .", score = -1) }
	}
}
