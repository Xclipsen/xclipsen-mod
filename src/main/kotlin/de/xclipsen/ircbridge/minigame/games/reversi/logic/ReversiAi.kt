package de.xclipsen.ircbridge.minigame.games.reversi.logic

import de.xclipsen.ircbridge.minigame.core.AiBudget
import de.xclipsen.ircbridge.minigame.core.Difficulty
import de.xclipsen.ircbridge.minigame.core.GameAi
import java.lang.Long.bitCount
import kotlin.random.Random

/**
 * Easy is greedy (most discs flipped) with frequent random moves, which gives corners away. Normal searches
 * three plies on classic square weights. Hard deepens iteratively within its budget on mobility, corners,
 * frontier and stable edges, and plays the endgame perfectly once it can search to the last move.
 * Reversi has no hidden information, so every level sees exactly what a human player sees.
 */
object ReversiAi : GameAi<ReversiState, ReversiAction> {
	private const val EASY_RANDOM_CHANCE = 0.35
	private const val NORMAL_DEPTH = 3

	override fun chooseAction(state: ReversiState, seat: Int, difficulty: Difficulty, random: Random, budget: AiBudget): ReversiAction {
		require(seat in ReversiRules.actors(state)) { "Seat $seat cannot move in this Reversi position" }
		val own = state.discs(seat)
		val opponent = state.discs(1 - seat)
		val cell = when (difficulty) {
			Difficulty.EASY -> greedy(own, opponent, random)
			Difficulty.NORMAL -> ReversiSearch(budget, ReversiEvaluation.POSITIONAL, tableBits = 12).bestCell(own, opponent, NORMAL_DEPTH, random)
			Difficulty.HARD -> ReversiSearch(budget, ReversiEvaluation.STRATEGIC, tableBits = 18).bestCell(own, opponent, ReversiBitboards.CELLS, random)
		}
		return ReversiAction(cell)
	}

	private fun greedy(own: Long, opponent: Long, random: Random): Int {
		val cells = ReversiBitboards.cells(ReversiBitboards.moves(own, opponent))
		if (random.nextDouble() < EASY_RANDOM_CHANCE) return cells.random(random)
		val flipCounts = cells.map { bitCount(ReversiBitboards.flips(own, opponent, it)) }
		val most = flipCounts.max()
		return cells.filterIndexed { index, _ -> flipCounts[index] == most }.random(random)
	}
}
