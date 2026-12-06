package de.xclipsen.ircbridge.minigame.games.dotsandboxes.logic

/**
 * Line and box adjacency of one board size, numbered like the backend engine `games/dotsandboxes.js`:
 * horizontal lines row-major first ((size + 1) rows of [size] lines), then vertical lines row-major
 * ([size] rows of size + 1 lines). Box (row, col) = row * size + col.
 *
 * A board has at most 60 lines and 25 boxes, so the AI keeps drawn lines in one Long bit mask.
 */
class DotsAndBoxesGeometry private constructor(val size: Int) {
	val horizontalCount: Int = (size + 1) * size
	val lineCount: Int = horizontalCount + size * (size + 1)
	val boxCount: Int = size * size

	/** Mask with every line bit set: the finished board. */
	val allLines: Long = (1L shl lineCount) - 1

	/** The four lines of every box: top, bottom, left, right. */
	val boxLines: Array<IntArray> = Array(boxCount) { box ->
		val row = box / size
		val col = box % size
		val left = horizontalCount + row * (size + 1) + col
		intArrayOf(row * size + col, (row + 1) * size + col, left, left + 1)
	}

	val boxMasks: LongArray = LongArray(boxCount) { box -> boxLines[box].fold(0L) { mask, line -> mask or (1L shl line) } }

	/** One or two boxes next to every line, ascending. */
	val lineBoxes: Array<IntArray> = Array(lineCount) { line -> (0 until boxCount).filter { line in boxLines[it] }.toIntArray() }

	/** The box on the other side of [line] seen from [box], or [GROUND] for a border line. */
	fun across(line: Int, box: Int): Int {
		val boxes = lineBoxes[line]
		return when {
			boxes.size == 1 -> GROUND
			boxes[0] == box -> boxes[1]
			else -> boxes[0]
		}
	}

	/** Undrawn sides of [box] in the drawn-line mask [lines]: 0 means the box is complete. */
	fun freeSides(lines: Long, box: Int): Int = 4 - java.lang.Long.bitCount(lines and boxMasks[box])

	/** Boxes that drawing [line] completes in [lines] (0, 1 or 2). */
	fun completes(lines: Long, line: Int): Int = lineBoxes[line].count { freeSides(lines, it) == 1 }

	companion object {
		/** Stands for "outside the board" in [across]. */
		const val GROUND: Int = -1
		const val DEFAULT_SIZE: Int = 4
		val SIZES: List<Int> = listOf(3, 4, 5)
		val MAX_LINES: Int = 2 * SIZES.max() * (SIZES.max() + 1)

		private val bySize: Map<Int, DotsAndBoxesGeometry> = SIZES.associateWith(::DotsAndBoxesGeometry)

		fun of(size: Int): DotsAndBoxesGeometry? = bySize[size]
	}
}
