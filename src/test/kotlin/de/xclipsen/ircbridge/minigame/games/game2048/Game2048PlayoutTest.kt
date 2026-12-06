package de.xclipsen.ircbridge.minigame.games.game2048

import de.xclipsen.ircbridge.minigame.games.game2048.logic.Game2048Direction
import de.xclipsen.ircbridge.minigame.games.game2048.logic.Game2048Event
import de.xclipsen.ircbridge.minigame.games.game2048.logic.Game2048State
import de.xclipsen.ircbridge.minigame.games.game2048.logic.Game2048Variant
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertSame
import kotlin.test.assertTrue

/** Seeded whole games with random moves and undos; every step is checked against the previous one. */
class Game2048PlayoutTest {
	@Test
	fun randomPlayKeepsTheGameConsistentAndEnds() {
		var spawns = 0
		var fours = 0
		var longest = 0
		for (seed in 0 until 300) {
			val random = Random(seed)
			var game = Game2048State.create(Game2048Variant.CLASSIC, random)
			// Tile ids are never reused, not even after an undo followed by a different move.
			var highestId = 2
			var steps = 0
			while (!game.isOver) {
				check(++steps < 20_000) { "seed $seed does not end" }
				if (game.canUndo && random.nextInt(12) == 0) {
					val undone = game.undo()
					checkUndo(game, undone)
					if (random.nextBoolean()) {
						// Replaying the same move must give the same board.
						val redo = undone.move((game.lastEvent as Game2048Event.Moved).direction)
						assertContentEquals(game.cells(), redo.cells())
						highestId = checkFreshIds(redo, highestId, "seed $seed redo $steps")
						game = redo
					} else {
						game = undone
					}
					continue
				}
				val direction = Game2048Direction.entries[random.nextInt(4)]
				val next = game.move(direction)
				if (!game.canMove(direction)) {
					assertSame(game, next, "seed $seed: $direction should be blocked")
					continue
				}
				checkMove(game, next, "seed $seed step $steps")
				highestId = checkFreshIds(next, highestId, "seed $seed step $steps")
				spawns++
				if (next.moved.spawn.value == 4) fours++
				game = next.advanceTime(50)
			}
			assertTrue(Game2048Direction.entries.none(game::canMove))
			// 16 tiles need at least 14 moves after the two starting tiles.
			assertTrue(game.moveCount >= 14 && game.emptyCount == 0, "seed $seed ended too early: $game")
			longest = maxOf(longest, game.moveCount)
			// The last move had a way out, so undoing it always rescues the game and restarts the clock.
			val rescued = game.undo()
			checkUndo(game, rescued)
			assertFalse(rescued.isOver, "seed $seed")
			assertTrue(rescued.isTimerRunning, "seed $seed")
		}
		assertTrue(fours.toDouble() / spawns in 0.09..0.11, "fours: $fours of $spawns")
		assertTrue(longest > 100, "games end suspiciously fast: $longest moves")
	}

	private fun checkMove(previous: Game2048State, next: Game2048State, context: String) {
		val move = next.moved
		val previousTiles = previous.tiles()
		assertEquals(previousTiles.map { it.id }.sorted(), move.slides.map { it.tileId }.sorted(), context)
		assertEquals(previous.cells().sum() + move.spawn.value, next.cells().sum(), context)
		assertEquals(move.merges.sumOf { it.value }, move.scoreGained, context)
		assertEquals(previous.score + move.scoreGained, next.score, context)
		assertEquals(previous.moveCount + 1, next.moveCount, context)
		assertEquals(previous.revision + 1, next.revision, context)
		assertEquals(previous.elapsedMillis, next.elapsedMillis, context)
		assertTrue(next.canUndo, context)
		assertTrue(move.spawn.value == 2 || move.spawn.value == 4, context)
		assertTrue(move.slides.none { it.to == move.spawn.index }, context)
		val ids = next.ids()
		val usedIds = ids.filter { it != 0 }
		assertEquals(usedIds.size, usedIds.toSet().size, "duplicate tile ids $context")
		for (index in 0 until next.cellCount) assertEquals(next.value(index) == 0, ids[index] == 0, context)
		val oldIds = previousTiles.map { it.id }.toSet()
		val newIds = (move.merges.map { it.tileId } + move.spawn.tileId).toSet()
		assertTrue(newIds.none { it in oldIds } && newIds.all { it > (oldIds.maxOrNull() ?: 0) }, "reused ids $context")
		assertEquals(next.cells().max(), next.maxTile, context)
		assertEquals(next.maxTile >= 2048, next.hasWon, context)
		assertEquals(Game2048Direction.entries.none(next::canMove), next.isOver, context)
	}

	/** The ids a move created are above every id used before in this game; returns the new highest id. */
	private fun checkFreshIds(next: Game2048State, highestId: Int, context: String): Int {
		val created = next.moved.merges.map { it.tileId } + next.moved.spawn.tileId
		assertTrue(created.all { it > highestId }, "reused id $context: $created <= $highestId")
		return created.max()
	}

	private fun checkUndo(game: Game2048State, undone: Game2048State) {
		val move = assertIs<Game2048Event.Undone>(undone.lastEvent).move
		assertEquals(game.lastEvent, move)
		assertEquals(game.moveCount - 1, undone.moveCount)
		assertEquals(game.score - move.scoreGained, undone.score)
		assertEquals(game.elapsedMillis, undone.elapsedMillis)
		assertEquals(game.undosUsed + 1, undone.undosUsed)
		// The restored board is the previous board: every slide starts where its tile now is again.
		for (slide in move.slides) {
			assertEquals(slide.tileId, undone.tileId(slide.from))
			assertEquals(slide.value, undone.value(slide.from))
		}
		assertEquals(move.slides.size, undone.tiles().size)
	}
}
