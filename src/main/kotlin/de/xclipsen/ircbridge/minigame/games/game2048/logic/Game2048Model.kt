package de.xclipsen.ircbridge.minigame.games.game2048.logic

/** Board size and goal tile. [id] is permanent: it keys the best score in the account progress. */
enum class Game2048Variant(val id: String, val label: String, val size: Int, val goal: Int) {
	CLASSIC("classic", "Classic", 4, 2048);

	val cells: Int get() = size * size

	companion object {
		val DEFAULT: Game2048Variant = CLASSIC

		fun fromId(id: String): Game2048Variant? = entries.firstOrNull { it.id == id }
	}
}

/** Where the tiles slide. [dx]/[dy] point that way on screen (y grows downwards), e.g. for a bump animation. */
enum class Game2048Direction(val dx: Int, val dy: Int) {
	UP(0, -1),
	DOWN(0, 1),
	LEFT(-1, 0),
	RIGHT(1, 0),
}

/** A tile on the board. [id] stays the same while the tile slides; a merge replaces both sources with a new id. */
data class Game2048Tile(val id: Int, val value: Int, val index: Int)

/**
 * Where a tile of the previous board went, drawn with its old [value]. [to] equals [from] when it stayed;
 * [merged] tiles end at a [Game2048Merge] cell and disappear into the new tile there.
 */
data class Game2048Slide(val tileId: Int, val value: Int, val from: Int, val to: Int, val merged: Boolean) {
	val moved: Boolean get() = from != to
}

/** A new tile of [value] made from two tiles of half that value at [index]. */
data class Game2048Merge(val index: Int, val value: Int, val tileId: Int)

/** A new 2 or 4 on a cell that was empty after the slide. */
data class Game2048Spawn(val index: Int, val value: Int, val tileId: Int)

/** What the latest change did, for animations and sounds. Each event comes with a new [Game2048State.revision]. */
sealed interface Game2048Event {
	/** A new game; [spawns] are the two starting tiles. */
	data class Started(val spawns: List<Game2048Spawn>) : Game2048Event

	/**
	 * One move. Animate [slides] first (every tile of the previous board, merged or not), then pop the [merges]
	 * and let [spawn] appear. [reachedGoal] is true only on the move that first creates the goal tile; the game
	 * goes on afterwards.
	 */
	data class Moved(
		val direction: Game2048Direction,
		val slides: List<Game2048Slide>,
		val merges: List<Game2048Merge>,
		val spawn: Game2048Spawn,
		val scoreGained: Int,
		val reachedGoal: Boolean,
	) : Game2048Event

	/** [move] was taken back. Snap to the restored board, or play [move] in reverse. */
	data class Undone(val move: Moved) : Game2048Event
}
