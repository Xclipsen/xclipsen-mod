package de.xclipsen.ircbridge.minigame.games.game2048.logic

import kotlin.random.Random

/**
 * One game of 2048 as an immutable value: every input returns the next game, or `this` when it changes nothing
 * (a move that slides no tile, a move after the game is over, undo without a stored move). The UI keeps the
 * current instance, draws it through [value] and [tileId], and animates [lastEvent] whenever [revision] changes.
 *
 * A valid move spawns a 2 (90 %) or a 4 (10 %) on a random empty cell. The game is won once the goal tile exists
 * but continues; it is over when no move changes the board. [undo] takes back the last move (one step deep, so it
 * is available again after the next move). Spawns come from a seed drawn at [create] and carried in the state:
 * the game is a pure function of that seed and the moves, and undoing a move cannot reroll its spawn.
 */
class Game2048State private constructor(
	val variant: Game2048Variant,
	private val values: IntArray,
	private val ids: IntArray,
	val score: Int,
	/** Highest tile on the board. */
	val maxTile: Int,
	/** No move changes the board any more; [undo] may still rescue the game. */
	val isOver: Boolean,
	/** Moves on the board as it stands; an undo takes one back. */
	val moveCount: Int,
	val undosUsed: Int,
	/** Play time so far; see [advanceTime]. */
	val elapsedMillis: Long,
	/** Play time when the goal tile first appeared, null before. */
	val goalMillis: Long?,
	/** Grows by one with every move and undo (not with time), so the UI knows when [lastEvent] is new. */
	val revision: Int,
	val lastEvent: Game2048Event,
	private val seed: Long,
	private val nextTileId: Int,
	private val undoState: Game2048State?,
) {
	val size: Int get() = variant.size

	val cellCount: Int get() = variant.cells

	/** The goal tile was reached; stays true while the player keeps going. */
	val hasWon: Boolean get() = maxTile >= variant.goal

	val canUndo: Boolean get() = undoState != null

	/** The clock runs from the first move until the game is over. */
	val isTimerRunning: Boolean get() = revision > 0 && !isOver

	val emptyCount: Int get() = values.count { it == 0 }

	/** Tile value at [index] (row-major, row 0 at the top), 0 when empty. Allocation-free, so fine per frame. */
	fun value(index: Int): Int = values[index]

	/** Stable id of the tile at [index] (ids start at 1), 0 when empty. */
	fun tileId(index: Int): Int = ids[index]

	fun tiles(): List<Game2048Tile> = values.indices.filter { values[it] != 0 }.map { Game2048Tile(ids[it], values[it], it) }

	/** Whether [direction] is a valid move right now, e.g. to dim arrow hints; allocation-free. */
	fun canMove(direction: Game2048Direction): Boolean = !isOver && Game2048Slider.canSlide(size, values, direction)

	fun move(direction: Game2048Direction): Game2048State {
		if (isOver) return this
		val slid = Game2048Slider.slide(size, values, ids, direction, nextTileId)
		if (!slid.changed) return this
		val random = Random(seed)
		val spawn = spawnTile(slid.values, slid.ids, random, slid.nextTileId)
		val maxTile = slid.values.max()
		val reachedGoal = !hasWon && maxTile >= variant.goal
		return Game2048State(
			variant = variant,
			values = slid.values,
			ids = slid.ids,
			score = score + slid.scoreGained,
			maxTile = maxTile,
			isOver = Game2048Slider.isStuck(size, slid.values),
			moveCount = moveCount + 1,
			undosUsed = undosUsed,
			elapsedMillis = elapsedMillis,
			goalMillis = if (reachedGoal) elapsedMillis else goalMillis,
			revision = revision + 1,
			lastEvent = Game2048Event.Moved(direction, slid.slides, slid.merges, spawn, slid.scoreGained, reachedGoal),
			seed = random.nextLong(),
			nextTileId = spawn.tileId + 1,
			undoState = copy(undoState = null),
		)
	}

	/** Restores the board before the last move. Play time keeps running and tile ids are never reused. */
	fun undo(): Game2048State {
		val restored = undoState ?: return this
		val undone = lastEvent as? Game2048Event.Moved ?: return this
		return restored.copy(
			undosUsed = undosUsed + 1,
			elapsedMillis = elapsedMillis,
			revision = revision + 1,
			lastEvent = Game2048Event.Undone(undone),
			nextTileId = nextTileId,
			undoState = null,
		)
	}

	/** Adds play time while [isTimerRunning]; call it with the client's tick or frame delta and skip it to pause. */
	fun advanceTime(deltaMillis: Long): Game2048State {
		if (!isTimerRunning || deltaMillis <= 0L) return this
		val next = elapsedMillis + minOf(deltaMillis, MAX_ELAPSED_MILLIS - elapsedMillis)
		return if (next == elapsedMillis) this else copy(elapsedMillis = next)
	}

	private fun copy(
		undosUsed: Int = this.undosUsed,
		elapsedMillis: Long = this.elapsedMillis,
		revision: Int = this.revision,
		lastEvent: Game2048Event = this.lastEvent,
		nextTileId: Int = this.nextTileId,
		undoState: Game2048State? = this.undoState,
	) = Game2048State(
		variant, values, ids, score, maxTile, isOver, moveCount, undosUsed, elapsedMillis, goalMillis,
		revision, lastEvent, seed, nextTileId, undoState,
	)

	override fun toString(): String =
		"Game2048State(${variant.id}, score=$score, max=$maxTile, moves=$moveCount, over=$isOver, board=${values.contentToString()})"

	companion object {
		/** A day; keeps a forgotten open screen from overflowing anything downstream. */
		const val MAX_ELAPSED_MILLIS: Long = 86_400_000L

		/** One spawn in this many is a 4, the rest are 2s. */
		private const val FOUR_ODDS = 10

		fun create(variant: Game2048Variant, random: Random): Game2048State {
			val values = IntArray(variant.cells)
			val ids = IntArray(variant.cells)
			val spawner = Random(random.nextLong())
			val first = spawnTile(values, ids, spawner, 1)
			val second = spawnTile(values, ids, spawner, 2)
			return fresh(variant, values, ids, 0, spawner.nextLong(), 3, Game2048Event.Started(listOf(first, second)))
		}

		/** A game from a fixed board (tests, replays): row-major [values], 0 = empty, others powers of two from 2. */
		internal fun of(variant: Game2048Variant, values: IntArray, score: Int = 0, seed: Long = 0L): Game2048State {
			require(values.size == variant.cells) { "Expected ${variant.cells} cells, got ${values.size}" }
			require(values.all { it == 0 || (it >= 2 && it and (it - 1) == 0) }) { "Tiles must be powers of two: ${values.contentToString()}" }
			require(score >= 0) { "Negative score: $score" }
			var nextId = 1
			val ids = IntArray(values.size) { if (values[it] == 0) 0 else nextId++ }
			return fresh(variant, values.copyOf(), ids, score, seed, nextId, Game2048Event.Started(emptyList()))
		}

		private fun fresh(variant: Game2048Variant, values: IntArray, ids: IntArray, score: Int, seed: Long, nextTileId: Int, event: Game2048Event) =
			Game2048State(
				variant, values, ids, score, values.max(), Game2048Slider.isStuck(variant.size, values), 0, 0, 0L, null,
				0, event, seed, nextTileId, null,
			)

		/** Puts a 2 or a 4 on a uniformly chosen empty cell of the (fresh, caller-owned) arrays. */
		private fun spawnTile(values: IntArray, ids: IntArray, random: Random, tileId: Int): Game2048Spawn {
			val emptyCells = values.indices.filter { values[it] == 0 }
			check(emptyCells.isNotEmpty()) { "No empty cell to spawn on" }
			val index = emptyCells[random.nextInt(emptyCells.size)]
			val value = if (random.nextInt(FOUR_ODDS) == 0) 4 else 2
			values[index] = value
			ids[index] = tileId
			return Game2048Spawn(index, value, tileId)
		}
	}
}
