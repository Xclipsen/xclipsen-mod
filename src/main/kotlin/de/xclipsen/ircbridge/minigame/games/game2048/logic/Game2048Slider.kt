package de.xclipsen.ircbridge.minigame.games.game2048.logic

/** The board after a slide, before the new tile spawns. [values]/[ids] are fresh arrays the caller may fill. */
internal class Game2048SlideResult(
	val values: IntArray,
	val ids: IntArray,
	val slides: List<Game2048Slide>,
	val merges: List<Game2048Merge>,
	val scoreGained: Int,
	val nextTileId: Int,
) {
	val changed: Boolean get() = merges.isNotEmpty() || slides.any { it.moved }
}

/**
 * The 2048 slide rule on a square board (row-major, value 0 = empty, tile id 0 = empty). Every tile moves as far
 * as it can; two equal tiles that meet merge into one of double value, which cannot merge again in the same move.
 * Tiles nearest the wall merge first: `2 2 2 .` slid left gives `4 2 . .`, `2 2 2 2` gives `4 4 . .` and
 * `4 4 8 .` gives `8 8 . .`.
 */
internal object Game2048Slider {
	fun slide(size: Int, values: IntArray, ids: IntArray, direction: Game2048Direction, firstNewId: Int): Game2048SlideResult {
		val nextValues = IntArray(values.size)
		val nextIds = IntArray(values.size)
		val slides = ArrayList<Game2048Slide>(values.size)
		val merges = ArrayList<Game2048Merge>()
		var nextId = firstNewId
		var gained = 0
		for (line in 0 until size) {
			var placed = 0
			// The tile placed last in this line while it may still absorb an equal one, and its slide entry.
			var openCell = -1
			var openSlide = -1
			for (step in 0 until size) {
				val from = cellAt(size, direction, line, step)
				val value = values[from]
				if (value == 0) continue
				if (openCell >= 0 && nextValues[openCell] == value) {
					val merged = value * 2
					nextValues[openCell] = merged
					nextIds[openCell] = nextId
					slides[openSlide] = slides[openSlide].copy(merged = true)
					slides += Game2048Slide(ids[from], value, from, openCell, merged = true)
					merges += Game2048Merge(openCell, merged, nextId)
					nextId++
					gained += merged
					openCell = -1
				} else {
					val to = cellAt(size, direction, line, placed++)
					nextValues[to] = value
					nextIds[to] = ids[from]
					openCell = to
					openSlide = slides.size
					slides += Game2048Slide(ids[from], value, from, to, merged = false)
				}
			}
		}
		return Game2048SlideResult(nextValues, nextIds, slides, merges, gained, nextId)
	}

	/** Whether sliding [direction] would change the board; allocation-free. */
	fun canSlide(size: Int, values: IntArray, direction: Game2048Direction): Boolean {
		for (line in 0 until size) {
			var gap = false
			var previous = 0
			for (step in 0 until size) {
				val value = values[cellAt(size, direction, line, step)]
				when {
					value == 0 -> gap = true
					gap || value == previous -> return true
					else -> previous = value
				}
			}
		}
		return false
	}

	fun isStuck(size: Int, values: IntArray): Boolean = Game2048Direction.entries.none { canSlide(size, values, it) }

	/** The cell [step] places away from the wall the tiles move toward, in row (LEFT/RIGHT) or column (UP/DOWN) [line]. */
	fun cellAt(size: Int, direction: Game2048Direction, line: Int, step: Int): Int = when (direction) {
		Game2048Direction.LEFT -> line * size + step
		Game2048Direction.RIGHT -> line * size + (size - 1 - step)
		Game2048Direction.UP -> step * size + line
		Game2048Direction.DOWN -> (size - 1 - step) * size + line
	}
}
