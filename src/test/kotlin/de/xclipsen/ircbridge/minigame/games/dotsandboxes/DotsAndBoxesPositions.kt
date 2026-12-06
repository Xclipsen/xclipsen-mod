package de.xclipsen.ircbridge.minigame.games.dotsandboxes

import de.xclipsen.ircbridge.minigame.games.dotsandboxes.logic.DotsAndBoxesAction
import de.xclipsen.ircbridge.minigame.games.dotsandboxes.logic.DotsAndBoxesGeometry
import de.xclipsen.ircbridge.minigame.games.dotsandboxes.logic.DotsAndBoxesRules
import de.xclipsen.ircbridge.minigame.games.dotsandboxes.logic.DotsAndBoxesState
import kotlin.random.Random

/** Test helpers: positions built from line lists and a brute-force solver without any pruning. */
internal object DotsAndBoxesPositions {
	private val rules = DotsAndBoxesRules

	fun fresh(size: Int = 3, startingSeat: Int = 0): DotsAndBoxesState = rules.initialState(rules.options(size), startingSeat, Random(0))

	/** Draws [lines] in order, each by the seat whose turn it is. */
	fun DotsAndBoxesState.draw(vararg lines: Int): DotsAndBoxesState = lines.fold(this) { state, line ->
		require(rules.validate(state, state.turn, DotsAndBoxesAction(line)) == null) { "line $line rejected" }
		rules.apply(state, state.turn, DotsAndBoxesAction(line))
	}

	/** Unfinished positions reached by random play on the given board sizes. */
	fun randomPositions(count: Int, seed: Int, sizes: List<Int> = DotsAndBoxesGeometry.SIZES): List<DotsAndBoxesState> {
		val random = Random(seed)
		val positions = ArrayList<DotsAndBoxesState>(count)
		while (positions.size < count) {
			var state = fresh(sizes.random(random), random.nextInt(2))
			repeat(random.nextInt(state.lines.size)) {
				if (rules.outcome(state) == null) state = rules.apply(state, state.turn, rules.legalActions(state, state.turn).random(random))
			}
			if (rules.outcome(state) == null) positions += state
		}
		return positions
	}

	/**
	 * A drawn-line mask with [open] lines left, drawn like most players do: a random safe line (one that
	 * gives no box away) nine times out of ten while one exists, otherwise any random line.
	 */
	fun carefulLines(geometry: DotsAndBoxesGeometry, open: Int, random: Random): Long {
		var lines = 0L
		while (geometry.lineCount - java.lang.Long.bitCount(lines) > open) {
			val undrawn = (0 until geometry.lineCount).filter { lines and (1L shl it) == 0L }
			val safe = undrawn.filter { line -> geometry.lineBoxes[line].all { geometry.freeSides(lines, it) >= 3 } }
			val line = if (safe.isNotEmpty() && random.nextInt(10) < 9) safe.random(random) else undrawn.random(random)
			lines = lines or (1L shl line)
		}
		return lines
	}

	/** A drawn-line mask with [open] lines left, drawn in a random order: often with boxes to take and chains opened mid-way. */
	fun anyLines(geometry: DotsAndBoxesGeometry, open: Int, random: Random): Long =
		(0 until geometry.lineCount).shuffled(random).take(geometry.lineCount - open).fold(0L) { lines, line -> lines or (1L shl line) }

	/** Net boxes the player to move gains with perfect play, by plain memoised negamax over every line. */
	fun bruteForce(geometry: DotsAndBoxesGeometry, lines: Long, memo: HashMap<Long, Int> = HashMap()): Int {
		if (lines == geometry.allLines) return 0
		memo[lines]?.let { return it }
		var best = Int.MIN_VALUE
		for (line in 0 until geometry.lineCount) {
			if (lines and (1L shl line) != 0L) continue
			best = maxOf(best, lineValue(geometry, lines, line, memo))
		}
		memo[lines] = best
		return best
	}

	/** Brute-force value of drawing [line] for the player to move. */
	fun lineValue(geometry: DotsAndBoxesGeometry, lines: Long, line: Int, memo: HashMap<Long, Int> = HashMap()): Int {
		val gained = geometry.completes(lines, line)
		val next = bruteForce(geometry, lines or (1L shl line), memo)
		return if (gained > 0) gained + next else -next
	}

	/** True when no undrawn line is safe, i.e. every move hands boxes over (the loony endgame). */
	fun isEndgame(geometry: DotsAndBoxesGeometry, lines: Long): Boolean = (0 until geometry.lineCount).none { line ->
		lines and (1L shl line) == 0L && geometry.lineBoxes[line].all { geometry.freeSides(lines, it) >= 3 }
	}
}
