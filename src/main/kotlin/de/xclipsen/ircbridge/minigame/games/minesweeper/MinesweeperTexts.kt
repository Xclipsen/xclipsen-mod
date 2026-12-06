package de.xclipsen.ircbridge.minigame.games.minesweeper

import de.xclipsen.ircbridge.minigame.games.minesweeper.logic.MinesweeperState
import de.xclipsen.ircbridge.minigame.games.minesweeper.logic.MinesweeperStatus

/** Every text of the Minesweeper screen, kept pure so the wording and time format are unit-tested. */
internal object MinesweeperTexts {
	/** "0:07", "12:34" or "1:02:03"; [precise] adds tenths ("0:42.3") for results and best times. */
	fun time(millis: Long, precise: Boolean = false): String {
		val total = millis.coerceAtLeast(0L)
		val seconds = total / 1_000L
		val hours = seconds / 3_600L
		val minutes = seconds / 60L % 60L
		val rest = seconds % 60L
		val clock = if (hours > 0L) "$hours:${twoDigits(minutes)}:${twoDigits(rest)}" else "$minutes:${twoDigits(rest)}"
		return if (precise) "$clock.${total / 100L % 10L}" else clock
	}

	/** The classic mine counter in words; too many flags read as such instead of a negative count. */
	fun minesLeft(remaining: Int): String = when {
		remaining < -1 -> "${-remaining} flags too many"
		remaining == -1 -> "1 flag too many"
		remaining == 1 -> "1 mine left"
		else -> "$remaining mines left"
	}

	fun percentCleared(game: MinesweeperState): Int =
		if (game.grid.safeCells == 0) 100 else (game.revealedCount * 100L / game.grid.safeCells).toInt()

	/** The status line under the board. [keyboard] switches the hints to the keyboard controls. */
	fun status(game: MinesweeperState, keyboard: Boolean, paused: Boolean, newBest: Boolean, previousBest: Long?): String = when {
		paused -> "Paused · click the board to continue"
		game.isWon -> "Cleared in ${time(game.elapsedMillis, precise = true)}${bestSuffix(newBest, previousBest)} · N for a new game"
		game.isLost -> "Boom! ${percentCleared(game)}% cleared · N for a new game"
		game.status == MinesweeperStatus.READY && keyboard -> "Space or Enter opens a cell · F flags · the first one is always safe"
		game.status == MinesweeperStatus.READY -> "Click any cell to start · the first one is always safe"
		keyboard -> "${minesLeft(game.minesRemaining)} · Space opens · F flags · arrows move"
		else -> "${minesLeft(game.minesRemaining)} · Right-click flags · click a number to chord"
	}

	fun overlayTitle(game: MinesweeperState): String = if (game.isWon) "Cleared!" else "Boom!"

	fun overlaySubtitle(game: MinesweeperState, newBest: Boolean, previousBest: Long?): String =
		if (game.isWon) {
			"${time(game.elapsedMillis, precise = true)}${bestSuffix(newBest, previousBest)}"
		} else {
			"${percentCleared(game)}% cleared · click to inspect the field"
		}

	/** The hub line, e.g. "Best: Beginner 0:42.3 · Expert 3:10.0"; null when nothing was recorded. */
	fun bestSummary(bests: List<Pair<String, Long>>): String? =
		if (bests.isEmpty()) null else bests.joinToString(" · ", prefix = "Best: ") { (label, millis) -> "$label ${time(millis, precise = true)}" }

	private fun bestSuffix(newBest: Boolean, previousBest: Long?): String = when {
		newBest -> " · New best!"
		previousBest != null -> " · Best ${time(previousBest, precise = true)}"
		else -> ""
	}

	private fun twoDigits(value: Long): String = if (value < 10L) "0$value" else value.toString()
}
