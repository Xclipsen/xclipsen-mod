package de.xclipsen.ircbridge.minigame.games.checkers.logic

import de.xclipsen.ircbridge.minigame.core.AiBudget
import de.xclipsen.ircbridge.minigame.core.Difficulty
import de.xclipsen.ircbridge.minigame.core.GameAi
import kotlin.random.Random

/**
 * Easy looks one ply ahead with noisy judgement and sometimes plays at random, so it walks into exchanges it
 * cannot see; Normal searches 4 plies plus forced captures; Hard deepens iteratively within its budget
 * (typically 12+ plies). Checkers has no hidden information, so the AI sees exactly what the player sees.
 */
object CheckersAi : GameAi<CheckersState, CheckersAction> {
	private const val EASY_RANDOM_MOVE_CHANCE = 0.3
	private const val EASY_NOISE = 60
	private const val NORMAL_DEPTH = 4
	private const val HARD_MAX_DEPTH = 48

	// Transposition tables are allocated per decision: a 4-ply search fills only a few thousand entries.
	private const val NORMAL_TABLE_BITS = 15
	private const val HARD_TABLE_BITS = 19

	override fun chooseAction(state: CheckersState, seat: Int, difficulty: Difficulty, random: Random, budget: AiBudget): CheckersAction =
		choose(state, seat, difficulty, random, budget, if (difficulty == Difficulty.HARD) HARD_MAX_DEPTH else NORMAL_DEPTH)

	/** [maxDepth] lets tests run Normal/Hard deterministically (fixed depth, unlimited budget). */
	internal fun choose(state: CheckersState, seat: Int, difficulty: Difficulty, random: Random, budget: AiBudget, maxDepth: Int): CheckersAction {
		require(seat == state.turn && CheckersRules.outcome(state) == null) { "Checkers AI asked to move out of turn" }
		// Shuffled so that equally good moves vary from game to game.
		val paths = state.paths.shuffled(random)
		if (paths.size == 1) return CheckersAction(paths.single())
		val moves = paths.map { SearchMove.of(state, it) }
		val index = when (difficulty) {
			Difficulty.EASY -> easyChoice(state, moves, random)
			Difficulty.NORMAL -> CheckersSearch(budget, NORMAL_TABLE_BITS).bestMove(state, moves, maxDepth)
			Difficulty.HARD -> CheckersSearch(budget, HARD_TABLE_BITS).bestMove(state, moves, maxDepth)
		}
		return CheckersAction(paths[index])
	}

	private fun easyChoice(state: CheckersState, moves: List<SearchMove>, random: Random): Int {
		if (random.nextDouble() < EASY_RANDOM_MOVE_CHANCE) return random.nextInt(moves.size)
		val scores = CheckersSearch(AiBudget.unlimited(), tableBits = 1).staticScores(state, moves)
		return moves.indices.maxBy { scores[it] + random.nextInt(-EASY_NOISE, EASY_NOISE + 1) }
	}
}
