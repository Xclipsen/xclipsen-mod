package de.xclipsen.ircbridge.minigame.games.minesweeper.logic

enum class MinesweeperStatus {
	/** No cell revealed yet: mines are not placed and the timer has not started. */
	READY,
	PLAYING,
	WON,
	LOST;

	val isOver: Boolean get() = this == WON || this == LOST
}

/** What a cell looks like right now. Mines and wrong flags only show once the game is lost. */
enum class MinesweeperTile {
	HIDDEN,
	FLAGGED,
	/** Open safe cell; draw [MinesweeperState.number] when it is above 0. */
	REVEALED,
	/** Unflagged mine after a loss. */
	MINE,
	/** A mine the player opened. */
	EXPLODED,
	/** Flag on a safe cell after a loss. */
	WRONG_FLAG,
}

enum class MinesweeperMoveKind { REVEAL, CHORD, FLAG, UNFLAG }

/** One cell opened by a move. [wave] is 0 for the clicked cell and grows by one per flood-fill step (ripple delay). */
data class MinesweeperReveal(val index: Int, val wave: Int)

/**
 * The effect of the latest input, for animations and sounds. [revealed] lists every cell the move opened in
 * flood-fill order (waves never decrease), including mines that exploded; [exploded] holds just those mines.
 */
data class MinesweeperMove(
	val kind: MinesweeperMoveKind,
	val cell: Int,
	val revealed: List<MinesweeperReveal> = emptyList(),
	val exploded: List<Int> = emptyList(),
)
