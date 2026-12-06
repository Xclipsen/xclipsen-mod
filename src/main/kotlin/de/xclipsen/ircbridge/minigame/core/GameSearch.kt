package de.xclipsen.ircbridge.minigame.core

import kotlin.random.Random

/** Turn-based game tree for [GameSearch]: exactly one seat moves at a time (the same seat may move twice in a row). */
interface SearchModel<S, A> {
	/** Seat to move, or null at a terminal state. */
	fun mover(state: S): Int?

	fun actions(state: S): List<A>

	fun play(state: S, action: A): S

	/** At a terminal state: positive when [seat] won, negative when it lost, 0 for a draw; null when not terminal. */
	fun terminalValue(state: S, seat: Int): Int?

	/** Heuristic value of a non-terminal state from [seat]'s perspective; keep it well below [GameSearch.WIN]. */
	fun evaluate(state: S, seat: Int): Int

	/** Optional move ordering hint, higher first (captures, centre columns, ...). */
	fun orderHint(state: S, action: A): Int = 0
}

/**
 * Depth-limited minimax with alpha-beta pruning and iterative deepening inside an [AiBudget].
 * A depth that does not finish in time is discarded, so the result always comes from a completed search.
 */
object GameSearch {
	const val WIN = 1_000_000

	data class Result<A>(val action: A?, val score: Int, val completedDepth: Int)

	private class OutOfTime : RuntimeException(null, null, false, false)

	fun <S, A> bestAction(
		model: SearchModel<S, A>,
		root: S,
		seat: Int,
		maxDepth: Int,
		budget: AiBudget,
		random: Random,
	): Result<A> {
		var ordered = model.actions(root).sortedByDescending { model.orderHint(root, it) }
		if (ordered.isEmpty()) return Result(null, 0, 0)
		var best = Result<A>(ordered.first(), 0, 0)
		for (depth in 1..maxDepth.coerceAtLeast(1)) {
			val scored = try {
				ordered.map { action -> action to search(model, model.play(root, action), seat, depth - 1, -WIN * 2, WIN * 2, 1, budget) }
			} catch (_: OutOfTime) {
				break
			}
			val top = scored.maxOf { it.second }
			val candidates = scored.filter { it.second == top }.map { it.first }
			best = Result(candidates[random.nextInt(candidates.size)], top, depth)
			ordered = scored.sortedByDescending { it.second }.map { it.first }
			if (top >= WIN - 1_000 || top <= -WIN + 1_000 || budget.expired()) break
		}
		return best
	}

	private fun <S, A> search(
		model: SearchModel<S, A>,
		state: S,
		seat: Int,
		depth: Int,
		alphaIn: Int,
		betaIn: Int,
		ply: Int,
		budget: AiBudget,
	): Int {
		model.terminalValue(state, seat)?.let { value ->
			return when {
				value > 0 -> WIN - ply
				value < 0 -> -WIN + ply
				else -> 0
			}
		}
		if (depth <= 0) return model.evaluate(state, seat)
		if (budget.expired()) throw OutOfTime()
		val mover = model.mover(state) ?: return model.evaluate(state, seat)
		val actions = model.actions(state).sortedByDescending { model.orderHint(state, it) }
		if (actions.isEmpty()) return model.evaluate(state, seat)
		var alpha = alphaIn
		var beta = betaIn
		if (mover == seat) {
			var value = Int.MIN_VALUE
			for (action in actions) {
				value = maxOf(value, search(model, model.play(state, action), seat, depth - 1, alpha, beta, ply + 1, budget))
				alpha = maxOf(alpha, value)
				if (alpha >= beta) break
			}
			return value
		}
		var value = Int.MAX_VALUE
		for (action in actions) {
			value = minOf(value, search(model, model.play(state, action), seat, depth - 1, alpha, beta, ply + 1, budget))
			beta = minOf(beta, value)
			if (alpha >= beta) break
		}
		return value
	}
}
