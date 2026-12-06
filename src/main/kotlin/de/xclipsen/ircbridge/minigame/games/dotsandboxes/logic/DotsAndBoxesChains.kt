package de.xclipsen.ircbridge.minigame.games.dotsandboxes.logic

/*
 * Strings-and-coins view of a Dots and Boxes position, used by the computer opponent: boxes are coins,
 * undrawn lines are strings and the border is the ground. A coin with one string left can be captured;
 * a chain is a maximal path of coins with exactly two strings; a loop is such a path that closes on itself.
 */

/** Finds chains and loops of a drawn-line mask. Results live in reusable arrays, valid until the next [scan]. */
internal class ChainScan(private val geometry: DotsAndBoxesGeometry) {
	var count: Int = 0
		private set

	/** Coins with three or four strings, where chains meet. */
	var junctions: Int = 0
		private set

	val coins: IntArray = IntArray(geometry.boxCount)
	val loop: BooleanArray = BooleanArray(geometry.boxCount)

	/** Strings at both ends of a chain; for a loop two of its strings. */
	val endA: IntArray = IntArray(geometry.boxCount)
	val endB: IntArray = IntArray(geometry.boxCount)

	/** The string between the two coins of a two-coin chain, else -1. */
	val middle: IntArray = IntArray(geometry.boxCount)

	private var visited = 0
	private var walked = 0
	private var closed = false

	fun scan(lines: Long) {
		count = 0
		junctions = 0
		visited = 0
		for (box in 0 until geometry.boxCount) {
			val sides = geometry.freeSides(lines, box)
			if (sides >= 3) junctions++
			if (sides != 2 || visited and (1 shl box) != 0) continue
			visited = visited or (1 shl box)
			val strings = geometry.boxMasks[box] and lines.inv()
			val first = java.lang.Long.numberOfTrailingZeros(strings)
			val second = 63 - java.lang.Long.numberOfLeadingZeros(strings)
			closed = false
			walked = 0
			val endFirst = walk(lines, box, first)
			val index = count++
			if (closed) {
				record(index, 1 + walked, true, first, second, -1)
				continue
			}
			val towardsFirst = walked
			walked = 0
			val endSecond = walk(lines, box, second)
			val total = 1 + towardsFirst + walked
			val middleString = if (total != 2) -1 else if (towardsFirst == 1) first else second
			record(index, total, false, endFirst, endSecond, middleString)
		}
	}

	private fun record(index: Int, size: Int, isLoop: Boolean, a: Int, b: Int, middleString: Int) {
		coins[index] = size
		loop[index] = isLoop
		endA[index] = a
		endB[index] = b
		middle[index] = middleString
	}

	/** Follows two-string coins from [start] through [string] and returns the string where the chain ends. */
	private fun walk(lines: Long, start: Int, string: Int): Int {
		var box = start
		var via = string
		while (true) {
			val next = geometry.across(via, box)
			if (next == DotsAndBoxesGeometry.GROUND || geometry.freeSides(lines, next) != 2) return via
			if (next == start) {
				closed = true
				return via
			}
			visited = visited or (1 shl next)
			walked++
			via = java.lang.Long.numberOfTrailingZeros(geometry.boxMasks[next] and lines.inv() and (1L shl via).inv())
			box = next
		}
	}
}

/**
 * Value of a "simple loony endgame" for the player who must open the next component: they open one chain
 * or loop, the opponent either takes it all and moves next, or double-deals (keeps control by leaving the
 * last 2 boxes of a chain, 4 of a loop). Exact when every component is independent; junction coins are
 * approximated by lengthening the longest chain, which is good enough for a search-horizon estimate.
 */
internal class LoonyEndgame {
	private val memo = HashMap<Long, Int>()
	private val sizes = IntArray(32)
	private val loops = BooleanArray(32)

	fun value(scan: ChainScan): Int {
		var longest = -1
		for (index in 0 until scan.count) {
			sizes[index] = scan.coins[index]
			loops[index] = scan.loop[index]
			if (!loops[index] && (longest < 0 || sizes[index] > sizes[longest])) longest = index
		}
		if (longest >= 0) sizes[longest] += scan.junctions
		var ones = 0
		var twos = 0
		val codes = IntArray(scan.count)
		var longCount = 0
		for (index in 0 until scan.count) {
			when {
				loops[index] -> codes[longCount++] = sizes[index] * 2 + 1
				sizes[index] == 1 -> ones++
				sizes[index] == 2 -> twos++
				else -> codes[longCount++] = sizes[index] * 2
			}
		}
		val sorted = codes.copyOf(longCount).sortedArrayDescending()
		return solve(ones, twos, sorted)
	}

	private fun solve(ones: Int, twos: Int, longs: IntArray): Int {
		if (ones == 0 && twos == 0 && longs.isEmpty()) return 0
		val key = longs.fold(ones.toLong() or (twos.toLong() shl 5)) { packed, code -> (packed shl 6) or code.toLong() } or (longs.size.toLong() shl 59)
		memo[key]?.let { return it }
		var best = Int.MIN_VALUE
		// Opening a short chain just hands its boxes over; the opponent then has to move.
		if (ones > 0) best = maxOf(best, -(1 + solve(ones - 1, twos, longs)))
		if (twos > 0) best = maxOf(best, -(2 + solve(ones, twos - 1, longs)))
		for (index in longs.indices) {
			if (index > 0 && longs[index] == longs[index - 1]) continue
			val rest = solve(ones, twos, IntArray(longs.size - 1) { if (it < index) longs[it] else longs[it + 1] })
			val size = longs[index] shr 1
			val controlCost = if (longs[index] and 1 == 1) 8 else 4
			best = maxOf(best, -maxOf(size + rest, size - controlCost - rest))
		}
		memo[key] = best
		return best
	}
}
