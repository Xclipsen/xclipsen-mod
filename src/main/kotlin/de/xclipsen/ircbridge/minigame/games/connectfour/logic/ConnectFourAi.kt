package de.xclipsen.ircbridge.minigame.games.connectfour.logic

import de.xclipsen.ircbridge.minigame.core.AiBudget
import de.xclipsen.ircbridge.minigame.core.Difficulty
import de.xclipsen.ircbridge.minigame.core.GameAi
import kotlin.random.Random

/**
 * Easy looks two plies ahead and drops a random disc 30 % of the time, Normal looks five plies ahead and
 * Hard deepens iteratively (up to solving the rest of the game) until its budget runs out.
 */
object ConnectFourAi : GameAi<ConnectFourState, ConnectFourAction> {
	private const val EASY_RANDOM_CHANCE = 0.3

	/** Search depth limit and transposition table size (2^tableBits entries of 16 bytes) of one difficulty. */
	internal class Level(val maxDepth: Int, val tableBits: Int)

	internal fun level(difficulty: Difficulty): Level = when (difficulty) {
		Difficulty.EASY -> Level(maxDepth = 2, tableBits = 10)
		Difficulty.NORMAL -> Level(maxDepth = 5, tableBits = 14)
		Difficulty.HARD -> Level(maxDepth = ConnectFourRules.CELLS, tableBits = 19)
	}

	override fun chooseAction(state: ConnectFourState, seat: Int, difficulty: Difficulty, random: Random, budget: AiBudget): ConnectFourAction {
		val legal = ConnectFourRules.legalActions(state, seat)
		require(legal.isNotEmpty()) { "No legal Connect Four move" }
		if (difficulty == Difficulty.EASY && random.nextDouble() < EASY_RANDOM_CHANCE) return legal.random(random)
		val level = level(difficulty)
		val column = ConnectFourSearch(budget, level.tableBits).bestColumn(state, seat, level.maxDepth, random)
		return ConnectFourAction(column)
	}
}
