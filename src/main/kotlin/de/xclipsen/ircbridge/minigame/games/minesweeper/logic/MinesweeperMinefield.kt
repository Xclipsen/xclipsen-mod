package de.xclipsen.ircbridge.minigame.games.minesweeper.logic

import kotlin.random.Random

/** Mine positions and neighbour counts. Built once, at the first reveal, and never changed afterwards. */
internal class MinesweeperMinefield private constructor(private val mines: BooleanArray, private val counts: IntArray) {
	fun isMine(index: Int): Boolean = mines[index]

	/** Mines among the neighbours of [index]. */
	fun count(index: Int): Int = counts[index]

	fun mineCells(): List<Int> = mines.indices.filter { mines[it] }

	companion object {
		fun of(grid: MinesweeperGrid, mineCells: Collection<Int>): MinesweeperMinefield {
			val mines = BooleanArray(grid.cells)
			mineCells.forEach { mines[it] = true }
			return MinesweeperMinefield(mines, IntArray(grid.cells) { index -> grid.neighbourArray(index).count { mines[it] } })
		}

		/**
		 * Places the grid's mines uniformly outside [first] and its neighbours, so the first reveal always opens an
		 * area. Only on boards too crowded for that is the neighbourhood allowed to hold mines.
		 */
		fun generate(grid: MinesweeperGrid, first: Int, random: Random): MinesweeperMinefield {
			val neighbourhood = grid.neighbourArray(first).toSet() + first
			val spared = if (grid.cells - neighbourhood.size >= grid.mines) neighbourhood else setOf(first)
			val candidates = (0 until grid.cells).filterNot { it in spared }.toIntArray()
			// Partial Fisher-Yates: the first `mines` slots end up as a uniform random sample.
			for (slot in 0 until grid.mines) {
				val pick = random.nextInt(slot, candidates.size)
				candidates[slot] = candidates[pick].also { candidates[pick] = candidates[slot] }
			}
			return of(grid, candidates.take(grid.mines))
		}
	}
}
