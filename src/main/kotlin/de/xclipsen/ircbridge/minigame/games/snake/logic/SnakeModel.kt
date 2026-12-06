package de.xclipsen.ircbridge.minigame.games.snake.logic

/** The playable boards. [id] is permanent: it keys the best scores in the account progress. */
enum class SnakeVariant(val id: String, val board: SnakeBoard) {
	CLASSIC("classic", SnakeBoard(20, 15));

	companion object {
		val DEFAULT: SnakeVariant = CLASSIC
	}
}

enum class SnakeDirection(val dCol: Int, val dRow: Int) {
	UP(0, -1),
	RIGHT(1, 0),
	DOWN(0, 1),
	LEFT(-1, 0);

	val opposite: SnakeDirection
		get() = when (this) {
			UP -> DOWN
			RIGHT -> LEFT
			DOWN -> UP
			LEFT -> RIGHT
		}
}

enum class SnakeStatus {
	/** Waiting for the first direction key or [SnakeState.start]: nothing moves and the timer stands still. */
	READY,
	RUNNING,
	PAUSED,
	/** The snake fills the whole board. */
	WON,
	LOST;

	val isOver: Boolean get() = this == WON || this == LOST
}

enum class SnakeDeath { WALL, SELF }

/**
 * One cell the snake moved, for animations and sounds. The head went [from] → [to]; the tail left [vacated], or
 * stayed put ([vacated] = -1) because the snake [ate] and grew. [spawnedFood] is the new food after eating (-1
 * otherwise, and when the snake now fills the board); [levelUp] means the snake just got faster.
 */
data class SnakeStep(
	val direction: SnakeDirection,
	val from: Int,
	val to: Int,
	val vacated: Int,
	val ate: Boolean,
	val spawnedFood: Int,
	val levelUp: Boolean,
)

/**
 * Why the game was lost. The snake does not move on a crash: its head stays in front of the wall or the body
 * part it hit. [cell] is that body cell for [SnakeDeath.SELF] and -1 for [SnakeDeath.WALL].
 */
data class SnakeCrash(val cause: SnakeDeath, val direction: SnakeDirection, val cell: Int)
