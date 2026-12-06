package de.xclipsen.ircbridge.minigame.games.dotsandboxes.logic

import de.xclipsen.ircbridge.minigame.core.AiBudget
import de.xclipsen.ircbridge.minigame.core.Difficulty
import de.xclipsen.ircbridge.minigame.core.GameAi
import kotlin.random.Random

/**
 * Easy takes any box it can and otherwise draws a random line (it hands out boxes freely). Normal takes
 * every box, never draws a third side while a safe line exists and then gives away as few boxes as possible,
 * but always takes everything offered, so it never keeps control. Hard runs [DotsAndBoxesSearch]: it fights
 * for the last safe line, sacrifices boxes when that wins the parity, double-deals to keep control and plays
 * the endgame perfectly once the search reaches the end of the game.
 * The board is fully visible to both seats, so every difficulty may read the whole state.
 */
object DotsAndBoxesAi : GameAi<DotsAndBoxesState, DotsAndBoxesAction> {
	override fun chooseAction(state: DotsAndBoxesState, seat: Int, difficulty: Difficulty, random: Random, budget: AiBudget): DotsAndBoxesAction {
		require(seat in DotsAndBoxesRules.actors(state)) { "Not the computer's turn in Dots and Boxes" }
		val geometry = state.geometry
		val lines = state.lineMask()
		val line = when (difficulty) {
			Difficulty.EASY -> capturingLines(geometry, lines).randomOrNull(random) ?: undrawnLines(geometry, lines).random(random)
			Difficulty.NORMAL -> cautious(geometry, lines, random)
			Difficulty.HARD -> DotsAndBoxesSearch(geometry, budget, tableBits(geometry)).bestLine(lines, random)
		}
		return DotsAndBoxesAction(line)
	}

	/**
	 * Transposition table size, 12 bytes per entry (3 MB on 3x3, 6 MB above). Measured: 2^18 instead of 2^16
	 * halves the time to solve a 3x3 board with 22 open lines; larger tables gained little.
	 */
	internal fun tableBits(geometry: DotsAndBoxesGeometry): Int = if (geometry.size <= 3) 18 else 19

	private fun cautious(geometry: DotsAndBoxesGeometry, lines: Long, random: Random): Int {
		capturingLines(geometry, lines).randomOrNull(random)?.let { return it }
		val free = undrawnLines(geometry, lines)
		free.filter { isSafe(geometry, lines, it) }.randomOrNull(random)?.let { return it }
		val cost = free.associateWith { greedyTake(geometry, lines or (1L shl it)) }
		val cheapest = cost.values.min()
		return free.filter { cost[it] == cheapest }.random(random)
	}

	private fun undrawnLines(geometry: DotsAndBoxesGeometry, lines: Long): List<Int> =
		(0 until geometry.lineCount).filter { lines and (1L shl it) == 0L }

	/** Lines that complete at least one box right now. */
	private fun capturingLines(geometry: DotsAndBoxesGeometry, lines: Long): List<Int> =
		undrawnLines(geometry, lines).filter { geometry.completes(lines, it) > 0 }

	/** True when drawing [line] leaves no box with three sides. */
	private fun isSafe(geometry: DotsAndBoxesGeometry, lines: Long, line: Int): Boolean =
		geometry.lineBoxes[line].all { geometry.freeSides(lines, it) >= 3 }

	/** Boxes a greedy opponent collects in a row from [lines]. */
	private fun greedyTake(geometry: DotsAndBoxesGeometry, lines: Long): Int {
		var board = lines
		var taken = 0
		while (true) {
			val line = (0 until geometry.lineCount).firstOrNull { board and (1L shl it) == 0L && geometry.completes(board, it) > 0 } ?: return taken
			taken += geometry.completes(board, line)
			board = board or (1L shl line)
		}
	}
}
