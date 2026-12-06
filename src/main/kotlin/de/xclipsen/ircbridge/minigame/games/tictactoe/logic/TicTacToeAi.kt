package de.xclipsen.ircbridge.minigame.games.tictactoe.logic

import de.xclipsen.ircbridge.minigame.core.AiBudget
import de.xclipsen.ircbridge.minigame.core.Difficulty
import de.xclipsen.ircbridge.minigame.core.GameAi
import de.xclipsen.ircbridge.minigame.core.GameSearch
import de.xclipsen.ircbridge.minigame.core.SearchModel
import kotlin.random.Random

/** Easy blunders often, Normal follows the classic heuristic, Hard plays perfectly (full minimax). */
object TicTacToeAi : GameAi<TicTacToeState, TicTacToeAction> {
	private val CORNERS = listOf(0, 2, 6, 8)

	override fun chooseAction(state: TicTacToeState, seat: Int, difficulty: Difficulty, random: Random, budget: AiBudget): TicTacToeAction {
		val free = TicTacToeRules.legalActions(state, seat).map { it.cell }
		require(free.isNotEmpty()) { "No legal Tic-Tac-Toe move" }
		val cell = when (difficulty) {
			Difficulty.EASY -> if (random.nextDouble() < 0.4) heuristic(state.board, seat, free, random) else free.random(random)
			Difficulty.NORMAL -> heuristic(state.board, seat, free, random)
			Difficulty.HARD -> GameSearch.bestAction(SearchTree, state, seat, 9, budget, random).action?.cell ?: heuristic(state.board, seat, free, random)
		}
		return TicTacToeAction(cell)
	}

	private fun heuristic(board: List<Int>, seat: Int, free: List<Int>, random: Random): Int =
		completing(board, seat, free)
			?: completing(board, 1 - seat, free)
			?: 4.takeIf { it in free }
			?: CORNERS.filter { it in free }.randomOrNull(random)
			?: free.random(random)

	private fun completing(board: List<Int>, seat: Int, free: List<Int>): Int? = free.firstOrNull { cell ->
		val next = board.toMutableList().also { it[cell] = seat }
		TicTacToeRules.winningLine(next) != null
	}

	private object SearchTree : SearchModel<TicTacToeState, TicTacToeAction> {
		override fun mover(state: TicTacToeState): Int? = TicTacToeRules.actors(state).firstOrNull()
		override fun actions(state: TicTacToeState): List<TicTacToeAction> = TicTacToeRules.legalActions(state, state.turn)
		override fun play(state: TicTacToeState, action: TicTacToeAction): TicTacToeState = TicTacToeRules.apply(state, state.turn, action)
		override fun terminalValue(state: TicTacToeState, seat: Int): Int? {
			val outcome = TicTacToeRules.outcome(state) ?: return null
			return when (outcome.winnerSeat) {
				null -> 0
				seat -> 1
				else -> -1
			}
		}
		override fun evaluate(state: TicTacToeState, seat: Int): Int = 0
		override fun orderHint(state: TicTacToeState, action: TicTacToeAction): Int = if (action.cell == 4) 2 else if (action.cell in CORNERS) 1 else 0
	}
}
