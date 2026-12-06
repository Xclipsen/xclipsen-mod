package de.xclipsen.ircbridge.minigame.games.ultimatettt.logic

import de.xclipsen.ircbridge.minigame.core.AiBudget
import de.xclipsen.ircbridge.minigame.core.Difficulty
import de.xclipsen.ircbridge.minigame.core.GameAi
import kotlin.random.Random

/**
 * Easy plays a random mark half of the time and otherwise only looks one ply ahead, so it hands out free
 * choices and walks into lost boards; Normal searches three plies with a board heuristic; Hard runs a Monte
 * Carlo tree search with a solver (about 300k playouts per second) until its budget runs out or its choice is
 * settled. Perfect information: the AI sees exactly what the player sees.
 */
object UltimateTicTacToeAi : GameAi<UltimateTicTacToeState, UltimateTicTacToeAction> {
	private const val EASY_RANDOM_CHANCE = 0.5
	private const val EASY_DEPTH = 1
	private const val NORMAL_DEPTH = 3

	override fun chooseAction(
		state: UltimateTicTacToeState,
		seat: Int,
		difficulty: Difficulty,
		random: Random,
		budget: AiBudget,
	): UltimateTicTacToeAction {
		require(seat == state.turn && UltimateTicTacToeRules.outcome(state) == null) { "Ultimate Tic-Tac-Toe AI asked to move out of turn" }
		val position = UltimateTicTacToePosition.of(state)
		val count = position.moveCount()
		require(count > 0) { "No legal Ultimate Tic-Tac-Toe move" }
		val move = when {
			count == 1 -> position.moveAt(0)
			difficulty == Difficulty.EASY && random.nextDouble() < EASY_RANDOM_CHANCE -> position.moveAt(random.nextInt(count))
			difficulty == Difficulty.EASY -> UltimateTicTacToeSearch(budget).bestMove(position, EASY_DEPTH, random)
			difficulty == Difficulty.NORMAL -> UltimateTicTacToeSearch(budget).bestMove(position, NORMAL_DEPTH, random)
			else -> position.winningMove().takeIf { it >= 0 } ?: UltimateTicTacToeMcts(budget, random).bestMove(position)
		}
		return UltimateTicTacToeAction(move / 9, move % 9)
	}
}
