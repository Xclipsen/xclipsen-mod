package de.xclipsen.ircbridge.minigame.games.game2048

import de.xclipsen.ircbridge.minigame.games.game2048.logic.Game2048State
import java.util.Locale

/** Every text of the 2048 screen and hub entry, kept free of Minecraft classes so the wording is unit-tested. */
internal object Game2048Texts {
	const val GOAL_TITLE = "2048!"
	const val GOAL_SUBTITLE = "Keep going for a bigger tile"
	const val OVER_TITLE = "Game over"

	/** "12,345": scores grow large, so they are grouped. */
	fun number(value: Long): String = String.format(Locale.ROOT, "%,d", value)

	/** "0:07", "12:34" or "1:02:03". */
	fun time(millis: Long): String {
		val seconds = millis.coerceAtLeast(0L) / 1_000L
		val hours = seconds / 3_600L
		val minutes = seconds / 60L % 60L
		val rest = seconds % 60L
		return if (hours > 0L) "$hours:${twoDigits(minutes)}:${twoDigits(rest)}" else "$minutes:${twoDigits(rest)}"
	}

	/** The hub line, e.g. "Best: 20,480 · top tile 2048"; null before the first recorded game. */
	fun bestSummary(score: Long?, tile: Long?): String? {
		if (score == null) return null
		return if (tile != null && tile > 0L) "Best: ${number(score)} · top tile $tile" else "Best: ${number(score)}"
	}

	fun subtitle(game: Game2048State): String {
		val variant = game.variant
		val goal = if (game.hasWon) "${variant.goal} reached" else "reach ${variant.goal}"
		return "${variant.label} ${variant.size}×${variant.size} · $goal"
	}

	/**
	 * The status line under the board. [confirming] is the window in which a second New game throws the run away;
	 * [newBest] means the score beats every earlier game.
	 */
	fun status(game: Game2048State, confirming: Boolean, newBest: Boolean): String = when {
		confirming -> "Start over? Press N or New game again to drop this run"
		game.isOver && game.canUndo -> "No moves left · U takes back the last move · N starts over"
		game.isOver -> "No moves left · N starts a new game"
		game.revision == 0 -> "Arrow keys, WASD or a mouse swipe slide every tile · equal tiles merge"
		game.hasWon -> "${game.variant.goal} reached in ${time(game.goalMillis ?: game.elapsedMillis)} · keep going${bestSuffix(newBest)}"
		else -> "Move ${game.moveCount} · biggest tile ${game.maxTile}${playingSuffix(game, newBest)}"
	}

	/** Under "Game over": the final score against the best before this game. */
	fun overSubtitle(score: Int, newBest: Boolean, previousBest: Long?): String = when {
		newBest -> "Score ${number(score.toLong())} · New best!"
		previousBest != null && previousBest > 0L -> "Score ${number(score.toLong())} · best ${number(previousBest)}"
		else -> "Score ${number(score.toLong())}"
	}

	private fun bestSuffix(newBest: Boolean): String = if (newBest) " · New best!" else ""

	private fun playingSuffix(game: Game2048State, newBest: Boolean): String = when {
		newBest -> " · New best!"
		game.canUndo -> " · U undoes"
		else -> ""
	}

	private fun twoDigits(value: Long): String = if (value < 10L) "0$value" else value.toString()
}
