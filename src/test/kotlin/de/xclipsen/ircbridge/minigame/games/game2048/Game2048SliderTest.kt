package de.xclipsen.ircbridge.minigame.games.game2048

import de.xclipsen.ircbridge.minigame.games.game2048.logic.Game2048Direction
import de.xclipsen.ircbridge.minigame.games.game2048.logic.Game2048Direction.DOWN
import de.xclipsen.ircbridge.minigame.games.game2048.logic.Game2048Direction.LEFT
import de.xclipsen.ircbridge.minigame.games.game2048.logic.Game2048Direction.RIGHT
import de.xclipsen.ircbridge.minigame.games.game2048.logic.Game2048Direction.UP
import de.xclipsen.ircbridge.minigame.games.game2048.logic.Game2048Merge
import de.xclipsen.ircbridge.minigame.games.game2048.logic.Game2048Slide
import de.xclipsen.ircbridge.minigame.games.game2048.logic.Game2048SlideResult
import de.xclipsen.ircbridge.minigame.games.game2048.logic.Game2048Slider
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class Game2048SliderTest {
	private fun slide(values: IntArray, direction: Game2048Direction, size: Int = 4, firstNewId: Int = 100): Game2048SlideResult {
		var nextId = 1
		val ids = IntArray(values.size) { if (values[it] == 0) 0 else nextId++ }
		return Game2048Slider.slide(size, values, ids, direction, firstNewId)
	}

	/** Slides a single row (as row 0 of an otherwise empty board) and returns that row. */
	private fun slideRow(row: String, direction: Game2048Direction): String =
		rows(slide(board(row, ". . . .", ". . . .", ". . . ."), direction).values)[0]

	@Test
	fun mergesLeftLikeTheOriginal() {
		val cases = listOf(
			"2 2 2 ." to "4 2 . .",
			"2 2 2 2" to "4 4 . .",
			"4 4 8 ." to "8 8 . .",
			"4 2 2 ." to "4 4 . .",
			"2 . . 2" to "4 . . .",
			"2 2 4 4" to "4 8 . .",
			". 2 2 4" to "4 4 . .",
			"8 . 8 8" to "16 8 . .",
			". . . 2" to "2 . . .",
			"16 16 16 16" to "32 32 . .",
			"2 4 2 4" to "2 4 2 4",
			"2 4 8 16" to "2 4 8 16",
		)
		for ((input, expected) in cases) assertEquals(expected, slideRow(input, LEFT), input)
	}

	@Test
	fun theWallTheTilesMoveTowardMergesFirst() {
		val cases = listOf(
			"2 2 2 ." to ". . 2 4",
			"2 2 2 2" to ". . 4 4",
			". 4 4 8" to ". . 8 8",
			"2 . 2 4" to ". . 4 4",
			"2 . . ." to ". . . 2",
		)
		for ((input, expected) in cases) assertEquals(expected, slideRow(input, RIGHT), input)
	}

	@Test
	fun columnsSlideUpAndDown() {
		val values = board(
			"2 4 . .",
			"2 . . .",
			"2 4 . .",
			". 8 . 2",
		)
		assertEquals(rows("4 8 . 2", "2 8 . .", ". . . .", ". . . ."), rows(slide(values, UP).values))
		assertEquals(rows(". . . .", ". . . .", "2 8 . .", "4 8 . 2"), rows(slide(values, DOWN).values))
	}

	@Test
	fun reportsEverySlideMergeAndTheScore() {
		val result = slide(board("2 2 4 4", ". 8 . .", ". . . .", ". . . ."), LEFT, firstNewId = 10)
		assertContentEquals(board("4 8 . .", "8 . . .", ". . . .", ". . . ."), result.values)
		assertContentEquals(intArrayOf(10, 11, 0, 0, 5, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0), result.ids)
		assertEquals(listOf(Game2048Merge(0, 4, 10), Game2048Merge(1, 8, 11)), result.merges)
		assertEquals(
			listOf(
				Game2048Slide(1, 2, 0, 0, merged = true),
				Game2048Slide(2, 2, 1, 0, merged = true),
				Game2048Slide(3, 4, 2, 1, merged = true),
				Game2048Slide(4, 4, 3, 1, merged = true),
				Game2048Slide(5, 8, 5, 4, merged = false),
			),
			result.slides,
		)
		assertEquals(12, result.scoreGained)
		assertEquals(12, result.nextTileId)
		assertTrue(result.changed)
		assertEquals(listOf(false, true, true, true, true), result.slides.map { it.moved })
	}

	@Test
	fun blockedBoardsDoNotChange() {
		val checkerboard = board("2 4 2 4", "4 2 4 2", "2 4 2 4", "4 2 4 2")
		for (direction in Game2048Direction.entries) {
			val result = slide(checkerboard, direction)
			assertFalse(result.changed, "$direction")
			assertTrue(result.merges.isEmpty() && result.scoreGained == 0)
			assertContentEquals(checkerboard, result.values)
			assertFalse(Game2048Slider.canSlide(4, checkerboard, direction))
		}
		assertTrue(Game2048Slider.isStuck(4, checkerboard))
		val leftPacked = board("2 4 . .", "8 . . .", ". . . .", "16 2 4 8")
		assertFalse(slide(leftPacked, LEFT).changed)
		assertFalse(Game2048Slider.canSlide(4, leftPacked, LEFT))
		assertTrue(Game2048Slider.canSlide(4, leftPacked, RIGHT))
		assertFalse(Game2048Slider.isStuck(4, board("2 4 2 4", "4 2 4 2", "2 4 2 4", "4 2 4 4")))
	}

	@Test
	fun randomBoardsKeepEveryInvariant() {
		val random = Random(2048)
		repeat(4_000) {
			val size = if (it % 4 == 0) 3 + random.nextInt(4) else 4
			val values = IntArray(size * size) { if (random.nextInt(3) == 0) 0 else 1 shl (1 + random.nextInt(4)) }
			val before = values.copyOf()
			for (direction in Game2048Direction.entries) {
				val result = slide(values, direction, size)
				assertContentEquals(before, values, "input must not be mutated")
				checkInvariants(size, values, direction, result)
				assertEquals(result.changed, Game2048Slider.canSlide(size, values, direction), "$direction ${values.contentToString()}")
			}
			assertEquals(Game2048Direction.entries.none { d -> slide(values, d, size).changed }, Game2048Slider.isStuck(size, values))
		}
	}

	@Test
	fun directionsAreMirrorsAndTransposesOfLeft() {
		val random = Random(7)
		repeat(1_000) {
			val values = IntArray(16) { if (random.nextBoolean()) 0 else 1 shl (1 + random.nextInt(3)) }
			val left = { cells: IntArray -> slide(cells, LEFT).values }
			assertContentEquals(mirror(left(mirror(values))), slide(values, RIGHT).values)
			assertContentEquals(transpose(left(transpose(values))), slide(values, UP).values)
			assertContentEquals(transpose(mirror(left(mirror(transpose(values))))), slide(values, DOWN).values)
		}
	}

	private fun mirror(values: IntArray) = IntArray(16) { values[it / 4 * 4 + (3 - it % 4)] }

	private fun transpose(values: IntArray) = IntArray(16) { values[it % 4 * 4 + it / 4] }

	private fun checkInvariants(size: Int, values: IntArray, direction: Game2048Direction, result: Game2048SlideResult) {
		val context = "$direction ${values.contentToString()}"
		assertEquals(values.sum(), result.values.sum(), "value sum $context")
		assertEquals(values.count { it != 0 } - result.merges.size, result.values.count { it != 0 }, "tile count $context")
		assertEquals(result.merges.sumOf { it.value }, result.scoreGained, context)
		// Every old tile slides exactly once, in the move's direction, along its row or column.
		assertEquals(values.indices.filter { values[it] != 0 }, result.slides.map { it.from }.sorted(), context)
		for (slide in result.slides) {
			assertEquals(values[slide.from], slide.value, context)
			val (dCol, dRow) = slide.to % size - slide.from % size to slide.to / size - slide.from / size
			assertTrue(dCol * direction.dy == 0 && dRow * direction.dx == 0, "off-axis slide $slide $context")
			assertTrue(dCol * direction.dx >= 0 && dRow * direction.dy >= 0, "backwards slide $slide $context")
			if (slide.merged) {
				val merge = result.merges.single { it.index == slide.to }
				assertEquals(slide.value * 2, merge.value, context)
			} else {
				assertEquals(slide.value, result.values[slide.to], context)
				assertEquals(slide.tileId, result.ids[slide.to], context)
			}
		}
		for (merge in result.merges) {
			assertEquals(2, result.slides.count { it.merged && it.to == merge.index }, "a merge needs two sources $context")
			assertEquals(merge.value, result.values[merge.index], context)
			assertEquals(merge.tileId, result.ids[merge.index], context)
		}
		assertEquals(result.merges.map { it.tileId }, (100 until result.nextTileId).toList(), context)
		for (index in values.indices) assertEquals(result.values[index] == 0, result.ids[index] == 0, context)
	}
}
