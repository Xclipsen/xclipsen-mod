package de.xclipsen.ircbridge.minigame.games.snake

import de.xclipsen.ircbridge.minigame.games.snake.logic.SnakeDeath
import de.xclipsen.ircbridge.minigame.games.snake.logic.SnakeState
import de.xclipsen.ircbridge.minigame.games.snake.logic.SnakeStatus

/** Every text of the Snake screen, kept pure so the wording and formats are unit-tested. */
internal object SnakeTexts {
	const val PAUSED_TITLE = "Paused"
	const val PAUSED_SUBTITLE = "Space or an arrow key resumes"
	const val READY_HINT = "Press an arrow key or WASD to start"
	const val RESTART_HINT = "Enter or click to play again"

	/** "0:07", "12:34" or "1:02:03". */
	fun time(millis: Long): String {
		val seconds = millis.coerceAtLeast(0L) / 1_000L
		val hours = seconds / 3_600L
		val minutes = seconds / 60L % 60L
		val rest = seconds % 60L
		return if (hours > 0L) "$hours:${twoDigits(minutes)}:${twoDigits(rest)}" else "$minutes:${twoDigits(rest)}"
	}

	fun apples(count: Long): String = if (count == 1L) "1 apple" else "$count apples"

	fun apples(count: Int): String = apples(count.toLong())

	/** Cells per second with one decimal, e.g. "5.9/s"; integer maths, so no locale can turn the dot into a comma. */
	fun speed(stepMillis: Int): String {
		val tenths = 10_000 / stepMillis.coerceAtLeast(1)
		return "${tenths / 10}.${tenths % 10}/s"
	}

	fun subtitle(game: SnakeState): String = "${game.board.width}×${game.board.height} field · Level ${game.level}"

	/** The status line under the board. */
	fun status(game: SnakeState, newBest: Boolean, previousBest: Long?): String = when (game.status) {
		SnakeStatus.READY -> "$READY_HINT · Space pauses · N restarts"
		SnakeStatus.RUNNING -> "${levelProgress(game)} · Space pauses"
		SnakeStatus.PAUSED -> "Paused · $PAUSED_SUBTITLE"
		SnakeStatus.LOST -> "${crashReason(game)} with ${apples(game.score)}${bestSuffix(newBest, previousBest)} · Enter or N for a new game"
		SnakeStatus.WON -> "The snake fills the whole field! · Enter or N for a new game"
	}

	fun levelProgress(game: SnakeState): String {
		val toNext = game.applesToNextLevel ?: return "Level ${game.level} · top speed"
		return "Level ${game.level} · ${apples(toNext)} to the next speed-up"
	}

	fun crashReason(game: SnakeState): String = when (game.crash?.cause) {
		SnakeDeath.WALL -> "Ran into the wall"
		SnakeDeath.SELF -> "Bit your own tail"
		null -> "Game over"
	}

	fun overlayTitle(game: SnakeState): String = if (game.isWon) "You win!" else "Game over"

	fun overlaySubtitle(game: SnakeState, newBest: Boolean, previousBest: Long?): String = when {
		game.isWon -> "Perfect run: ${apples(game.score)} in ${time(game.elapsedMillis)}${bestSuffix(newBest, previousBest)}"
		game.score == 0 -> "No apples this time${bestSuffix(newBest = false, previousBest)}"
		else -> "${apples(game.score)}${bestSuffix(newBest, previousBest)}"
	}

	fun levelUp(level: Int): String = "Faster! Level $level"

	/** The hub line, e.g. "Best: 42 apples"; null when nothing was recorded. */
	fun bestSummary(best: Long?): String? = best?.let { "Best: ${apples(it)}" }

	private fun bestSuffix(newBest: Boolean, previousBest: Long?): String = when {
		newBest -> " · New best!"
		previousBest != null -> " · Best $previousBest"
		else -> ""
	}

	private fun twoDigits(value: Long): String = if (value < 10L) "0$value" else value.toString()
}
