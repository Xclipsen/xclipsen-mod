package de.xclipsen.ircbridge.minigame.games.game2048

import de.xclipsen.ircbridge.minigame.games.game2048.logic.Game2048Direction
import de.xclipsen.ircbridge.minigame.games.game2048.logic.Game2048Slider
import de.xclipsen.ircbridge.minigame.games.game2048.logic.Game2048State
import kotlin.math.abs

/**
 * The hover preview: which tiles a move in the pointed direction would slide and which would merge, so the board
 * can lean those tiles towards the wall and light up the pairs. It runs the real slide rule, but only when the
 * board or the direction changed, never per frame.
 */
internal class Game2048Preview(cells: Int) {
	private val values = IntArray(cells)
	private val ids = IntArray(cells)
	private val moves = BooleanArray(cells)
	private val merges = BooleanArray(cells)
	private var computed = false

	/** The direction last previewed; null for none. */
	var direction: Game2048Direction? = null
		private set

	/** True when a move towards the previewed direction changes the board. */
	var valid: Boolean = false
		private set

	fun update(game: Game2048State, direction: Game2048Direction?) {
		if (computed && direction == this.direction && sameBoard(game)) return
		computed = true
		this.direction = direction
		for (index in values.indices) values[index] = game.value(index)
		moves.fill(false)
		merges.fill(false)
		valid = direction != null && game.canMove(direction)
		if (!valid || direction == null) return
		val result = Game2048Slider.slide(game.size, values, ids, direction, 1)
		for (slide in result.slides) {
			if (slide.moved) moves[slide.from] = true
			if (slide.merged) merges[slide.from] = true
		}
	}

	fun moves(index: Int): Boolean = moves[index]

	fun merges(index: Int): Boolean = merges[index]

	private fun sameBoard(game: Game2048State): Boolean {
		for (index in values.indices) if (values[index] != game.value(index)) return false
		return true
	}

	companion object {
		/**
		 * The direction a click at ([x], [y]) on a square board slides: towards the nearest edge, split along the
		 * diagonals. Null outside the board and in the [deadZone] around its centre, where the choice would flicker.
		 */
		fun directionAt(left: Int, top: Int, size: Int, x: Double, y: Double, deadZone: Double): Game2048Direction? {
			if (size <= 0 || x < left || y < top || x >= left + size || y >= top + size) return null
			val dx = x - (left + size / 2.0)
			val dy = y - (top + size / 2.0)
			if (maxOf(abs(dx), abs(dy)) < deadZone) return null
			return dominant(dx, dy)
		}

		/** The direction of a drag by ([dx], [dy]) once it is at least [threshold] long on its main axis. */
		fun swipeDirection(dx: Double, dy: Double, threshold: Double): Game2048Direction? =
			if (maxOf(abs(dx), abs(dy)) < threshold) null else dominant(dx, dy)

		private fun dominant(dx: Double, dy: Double): Game2048Direction = when {
			abs(dx) > abs(dy) -> if (dx < 0) Game2048Direction.LEFT else Game2048Direction.RIGHT
			dy < 0 -> Game2048Direction.UP
			else -> Game2048Direction.DOWN
		}
	}
}
