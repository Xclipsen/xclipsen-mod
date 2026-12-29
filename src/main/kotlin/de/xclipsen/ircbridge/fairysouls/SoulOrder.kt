package de.xclipsen.ircbridge.fairysouls

import de.xclipsen.ircbridge.automation.travel.WarpChoice
import de.xclipsen.ircbridge.automation.travel.Warps
import net.minecraft.core.BlockPos
import kotlin.math.hypot

/**
 * In which order the bot goes to an island's souls: the surely missing ones on a short round. Where it cannot be told which
 * ones are missing, the likeliest first, and among equals the short round again. Pure.
 */
internal object SoulOrder {
	/**
	 * The round over [status]'s souls without the [leftOut] ones (ids), from the feet at ([x], [y], [z]); empty when nothing is
	 * left to go to. The first one is the next.
	 */
	fun plan(status: IslandSouls, leftOut: Set<String>, x: Double, y: Double, z: Double): List<FairySoul> {
		if (status.left == 0) return emptyList()
		val missing = status.missing.filter { it.id !in leftOut }
		if (missing.isNotEmpty()) return round(missing, x, y, z)
		val unsure = status.unsure.filter { it.id !in leftOut }
		val left = status.left
		// Everything still to be found is among them: with one in two missing the short round finds them sooner than guessing.
		if (left == null || left * 2 >= unsure.size) return round(unsure, x, y, z)
		return likelihood(unsure).firstOrNull()?.let { round(it, x, y, z) }.orEmpty()
	}

	/** [unsure] in groups, the likeliest to be missing first: what the newest version of the game added, then the ledger's order. */
	private fun likelihood(unsure: List<FairySoul>): List<List<FairySoul>> =
		unsure.groupBy { it.since.orEmpty() }.entries.sortedWith { a, b -> compareVersions(b.key, a.key) }.map { it.value }

	/** Versions such as "0.28", number by number; one that is not known is the oldest. */
	internal fun compareVersions(a: String, b: String): Int {
		val left = a.split('.').map { it.toIntOrNull() ?: -1 }
		val right = b.split('.').map { it.toIntOrNull() ?: -1 }
		for (index in 0 until maxOf(left.size, right.size)) {
			val order = (left.getOrNull(index) ?: 0).compareTo(right.getOrNull(index) ?: 0)
			if (order != 0) return order
		}
		return 0
	}

	/**
	 * An open round from ([x], [y], [z]) over all [souls]: always the nearest next, then made shorter by turning
	 * stretches round (2-opt) and by moving single souls or short stretches to another place in it.
	 */
	internal fun round(souls: List<FairySoul>, x: Double, y: Double, z: Double): List<FairySoul> {
		if (souls.size < 2) return souls
		val size = souls.size
		// [size] is the start; a way may be longer in one direction only, the round is short enough with the forward one.
		val ways = Array(size + 1) { from -> DoubleArray(size) { to -> if (from == size) way(souls[to], x, y, z) else way(souls[from].near, souls[to]) } }
		val order = IntArray(size)
		val taken = BooleanArray(size)
		var at = size
		for (step in 0 until size) {
			val next = (0 until size).filter { !taken[it] }.minBy { ways[at][it] }
			taken[next] = true
			order[step] = next
			at = next
		}
		var changes = 0
		while (changes++ < MOST_CHANGES && (turn(order, ways) || move(order, ways))) Unit
		return order.map { souls[it] }
	}

	/** Turns the first stretch round that is shorter the other way; false when there is none. */
	private fun turn(order: IntArray, ways: Array<DoubleArray>): Boolean {
		for (from in 0 until order.size - 1) for (to in from + 1 until order.size) {
			val before = before(order, from)
			var old = ways[before][order[from]]
			var new = ways[before][order[to]]
			for (index in from until to) {
				old += ways[order[index]][order[index + 1]]
				new += ways[order[index + 1]][order[index]]
			}
			order.getOrNull(to + 1)?.let { after ->
				old += ways[order[to]][after]
				new += ways[order[from]][after]
			}
			if (new >= old - MIN_GAIN) continue
			order.reverse(from, to + 1)
			return true
		}
		return false
	}

	/** Moves the first short stretch that lies better somewhere else in the round; false when there is none. */
	private fun move(order: IntArray, ways: Array<DoubleArray>): Boolean {
		for (size in 1..minOf(MOST_MOVED, order.size - 1)) for (from in 0..order.size - size) {
			val to = from + size - 1
			val saved = between(ways, before(order, from), order[from], order[to], order.getOrNull(to + 1))
			for (at in 0..order.size) {
				if (at in from..to + 1) continue
				if (between(ways, before(order, at), order[from], order[to], order.getOrNull(at)) >= saved - MIN_GAIN) continue
				val rest = order.filterIndexed { index, _ -> index !in from..to }.toMutableList()
				rest.addAll(if (at > to) at - size else at, order.slice(from..to))
				rest.forEachIndexed { index, soul -> order[index] = soul }
				return true
			}
		}
		return false
	}

	/** What the stretch from [first] to [last] adds to the round between [before] and [after] (null: at its end). */
	private fun between(ways: Array<DoubleArray>, before: Int, first: Int, last: Int, after: Int?): Double =
		ways[before][first] + if (after == null) 0.0 else ways[last][after] - ways[before][after]

	/** What comes before [index]: the start is the last row of the ways. */
	private fun before(order: IntArray, index: Int): Int = if (index == 0) order.size else order[index - 1]

	private fun way(from: BlockPos, to: FairySoul): Double = way(to, from.x + 0.5, from.y.toDouble(), from.z + 0.5)

	/** The guessed blocks of way to [soul], as the shared pathfinding guesses it for a `/warp` ([WarpChoice]). */
	private fun way(soul: FairySoul, x: Double, y: Double, z: Double): Double {
		val toX = soul.near.x + 0.5
		val toY = soul.near.y.toDouble()
		val toZ = soul.near.z + 0.5
		var blocks = WarpChoice.estimate(hypot(toX - x, toZ - z), toY - y, ticksPerBlock = 1.0)
		if (Warps.leadsAround(soul.island, x, y, z, toX, toY, toZ)) blocks += WarpChoice.AROUND_BLOCKS
		// No way on foot leads there: only once everything on this side is done.
		if (Warps.pocket(soul.island, x, y, z) !== Warps.pocket(soul.island, toX, toY, toZ)) blocks += OTHER_PART_BLOCKS
		return blocks
	}

	private const val OTHER_PART_BLOCKS = 1_000.0
	private const val MIN_GAIN = 0.01

	/** Longest stretch that is moved. */
	private const val MOST_MOVED = 3
	private const val MOST_CHANGES = 400
}
