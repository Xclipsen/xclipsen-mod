package de.xclipsen.ircbridge.fairysouls

import de.xclipsen.ircbridge.IslandType
import de.xclipsen.ircbridge.automation.travel.WarpChoice
import de.xclipsen.ircbridge.automation.travel.WarpPlace
import it.unimi.dsi.fastutil.longs.Long2DoubleOpenHashMap

/**
 * In which order the bot goes to an island's souls: the surely missing ones on a short round. Where it cannot be told which
 * ones are missing, the likeliest first, and among equals the short round again. One per run: it remembers the ways between
 * the souls, as every plan is made within a client tick. Pure.
 */
internal class SoulOrder {
	private val numbers = HashMap<FairySoul, Int>()
	private val ways = Long2DoubleOpenHashMap().apply { defaultReturnValue(Double.NaN) }

	/**
	 * The round over [status]'s souls without the ones in [without] (ids), from the feet at ([x], [y], [z]); empty when nothing
	 * is left to go to. The first one is the next.
	 */
	fun plan(status: IslandSouls, without: Set<String>, x: Double, y: Double, z: Double): List<FairySoul> {
		if (status.left == 0) return emptyList()
		val missing = status.missing.filter { it.id !in without }
		if (missing.isNotEmpty()) return round(missing, x, y, z)
		val unsure = status.unsure.filter { it.id !in without }
		val left = status.left
		// Everything still to be found is among them: with one in two missing the short round finds them sooner than guessing.
		if (left == null || left * 2 >= unsure.size) return round(unsure, x, y, z)
		return likelihood(unsure).firstOrNull()?.let { round(it, x, y, z) }.orEmpty()
	}

	/** [unsure] in groups, the likeliest to be missing first: what the newest version of the game added, then the ledger's order. */
	private fun likelihood(unsure: List<FairySoul>): List<List<FairySoul>> =
		unsure.groupBy { it.since.orEmpty() }.entries.sortedWith { a, b -> compareVersions(b.key, a.key) }.map { it.value }

	/**
	 * An open round from ([x], [y], [z]) over all [souls]: always the nearest next, then made shorter by turning
	 * stretches round (2-opt) and by moving single souls or short stretches to another place in it.
	 */
	internal fun round(souls: List<FairySoul>, x: Double, y: Double, z: Double): List<FairySoul> {
		if (souls.size < 2) return souls
		val size = souls.size
		// [size] is the start; a way may be longer in one direction only.
		val start = WarpPlace(x, y, z)
		val ways = Array(size + 1) { from -> DoubleArray(size) { to -> if (from == size) way(souls[to].island, start, souls[to].place) else way(souls[from], souls[to]) } }
		val order = IntArray(size)
		val taken = BooleanArray(size)
		var at = size
		for (step in 0 until size) {
			val next = (0 until size).filter { !taken[it] }.minBy { ways[at][it] }
			taken[next] = true
			order[step] = next
			at = next
		}
		var passes = 0
		while (passes++ < MOST_PASSES) if (!turn(order, ways) and !move(order, ways)) break
		return order.map { souls[it] }
	}

	/** The guessed blocks of way over [souls] in this order, from ([x], [y], [z]). */
	internal fun length(souls: List<FairySoul>, x: Double, y: Double, z: Double): Double {
		val first = souls.firstOrNull() ?: return 0.0
		return way(first.island, WarpPlace(x, y, z), first.place) + souls.zipWithNext { from, to -> way(from, to) }.sum()
	}

	/** Turns every stretch round that is shorter the other way; false when there was none. */
	private fun turn(order: IntArray, ways: Array<DoubleArray>): Boolean {
		var changed = false
		for (from in 0 until order.size - 1) {
			val before = before(order, from)
			// The stretch from [from] to [to], there and back.
			var there = 0.0
			var back = 0.0
			for (to in from + 1 until order.size) {
				there += ways[order[to - 1]][order[to]]
				back += ways[order[to]][order[to - 1]]
				var old = ways[before][order[from]] + there
				var new = ways[before][order[to]] + back
				if (to + 1 < order.size) {
					old += ways[order[to]][order[to + 1]]
					new += ways[order[from]][order[to + 1]]
				}
				if (new >= old - MIN_GAIN) continue
				order.reverse(from, to + 1)
				there = back.also { back = there }
				changed = true
			}
		}
		return changed
	}

	/** Moves every short stretch to where it lies best in the round; false when all of them lie well. */
	private fun move(order: IntArray, ways: Array<DoubleArray>): Boolean {
		var changed = false
		for (size in 1..minOf(MOST_MOVED, order.size - 1)) for (from in 0..order.size - size) {
			val to = from + size - 1
			var best = between(ways, before(order, from), order[from], order[to], order.getOrNull(to + 1)) - MIN_GAIN
			var target = -1
			for (at in 0..order.size) {
				if (at in from..to + 1) continue
				val added = between(ways, before(order, at), order[from], order[to], order.getOrNull(at))
				if (added >= best) continue
				best = added
				target = at
			}
			if (target < 0) continue
			val stretch = order.copyOfRange(from, to + 1)
			if (target > to) {
				order.copyInto(order, from, to + 1, target)
				stretch.copyInto(order, target - size)
			} else {
				order.copyInto(order, target + size, target, from)
				stretch.copyInto(order, target)
			}
			changed = true
		}
		return changed
	}

	/** What the stretch from [first] to [last] adds to the round between [before] and [after] (null: at its end). */
	private fun between(ways: Array<DoubleArray>, before: Int, first: Int, last: Int, after: Int?): Double =
		ways[before][first] + if (after == null) 0.0 else ways[last][after] - ways[before][after]

	/** What comes before [index]: the start is the last row of the ways. */
	private fun before(order: IntArray, index: Int): Int = if (index == 0) order.size else order[index - 1]

	/** The guessed blocks of way between two places of [island], as the shared pathfinding guesses it for a `/warp`. */
	private fun way(island: IslandType, from: WarpPlace, to: WarpPlace): Double =
		// Infinite: no way on foot leads there, so only once everything on this side is done.
		WarpChoice.guess(island, from, to, ticksPerBlock = 1.0).takeIf { it.isFinite() }
			?: (WarpChoice.guess(island, from, to, ticksPerBlock = 1.0, pockets = false) + OTHER_PART_BLOCKS)

	/** The same from soul to soul, worked out once. */
	private fun way(from: FairySoul, to: FairySoul): Double {
		val key = number(from).toLong() shl 32 or number(to).toLong()
		val known = ways.get(key)
		return if (known.isNaN()) way(to.island, from.place, to.place).also { ways.put(key, it) } else known
	}

	private fun number(soul: FairySoul): Int = numbers.getOrPut(soul) { numbers.size }

	companion object {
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

		private const val OTHER_PART_BLOCKS = 1_000.0
		private const val MIN_GAIN = 0.01

		/** Longest stretch that is moved. */
		private const val MOST_MOVED = 3
		private const val MOST_PASSES = 50
	}
}
