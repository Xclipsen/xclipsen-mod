package de.xclipsen.ircbridge.minigame.games.dotsandboxes.logic

import de.xclipsen.ircbridge.minigame.core.AiBudget
import kotlin.random.Random

/**
 * Chain-aware negamax for Dots and Boxes on a Long line mask with a transposition table and iterative
 * deepening inside an [AiBudget]. Values are the net boxes the player to move still gains, which depend
 * only on the drawn lines, so the mask itself is the table key.
 *
 * Move pruning (after Barker & Korf, "Solving Dots-And-Boxes", 2012):
 * - a capturable box whose string does not lead into a two-string box is always taken, and so is the next
 *   box of a chain with more than two boxes left: neither costs search depth;
 * - at the last two boxes of a chain (four of a loop) the only alternative is the double-dealing move;
 * - without captures: safe lines first, then sacrifices, smallest first, but only one opening per loop and
 *   the two ends of every chain (plus the middle of a two-box chain): opening a longer chain in its interior
 *   only gives the opponent more options. Sacrifices stay in the set while safe lines exist, because giving
 *   away a short chain is how the parity fight for the last safe line is won.
 * Positions at the depth limit are valued 0 while safe lines remain, else by [LoonyEndgame].
 */
internal class DotsAndBoxesSearch(private val geometry: DotsAndBoxesGeometry, private val budget: AiBudget, tableBits: Int) {
	/** Depth of the last iteration that finished in time. */
	var completedDepth: Int = 0
		private set

	/** True when the last finished iteration needed no estimates, so the chosen line is provably optimal. */
	var solved: Boolean = false
		private set

	private val scan = ChainScan(geometry)
	private val endgame = LoonyEndgame()
	private val moves = Array(geometry.lineCount + 1) { IntArray(geometry.lineCount) }
	private val slotMask = (1 shl tableBits) - 1
	private val tableShift = 64 - tableBits
	private val keys = LongArray(1 shl tableBits)
	private val entries = IntArray(1 shl tableBits)
	private var nodes = 0L

	/** Counts leaves valued by an estimate instead of searched to the end; unchanged over a subtree = exact. */
	private var estimates = 0L

	/** Set by [forcedCapture]: whether the position has any capturable box. */
	private var capturable = false

	// Output of [generate]; only used between generating and searching one node's moves.
	private var generated = IntArray(0)
	private var generatedCount = 0
	private var generatedMask = 0L
	private val componentOrder = IntArray(geometry.boxCount)

	private class OutOfTime : RuntimeException(null, null, false, false)

	fun bestLine(lines: Long, random: Random, maxDepth: Int = geometry.lineCount): Int {
		val forced = forcedCapture(lines)
		require(forced >= 0 || lines != geometry.allLines) { "Dots and Boxes game is over" }
		if (forced >= 0) return forced
		val captureNode = capturable
		val count = generate(lines, 0, captureNode)
		val rootMoves = moves[0].copyOf(count)
		if (count == 1) return rootMoves[0]
		val scores = IntArray(count)
		var choices = listOf(rootMoves[0])
		for (depth in 1..maxDepth) {
			val estimatesBefore = estimates
			try {
				var alpha = -INFINITY
				for (index in rootMoves.indices) {
					// A window just below the best score keeps every tied move exact, so ties can be randomised.
					scores[index] = child(lines, rootMoves[index], depth, captureNode, alpha - 1, INFINITY)
					alpha = maxOf(alpha, scores[index])
				}
			} catch (_: OutOfTime) {
				break
			}
			completedDepth = depth
			val best = scores.max()
			choices = rootMoves.filterIndexed { index, _ -> scores[index] == best }
			val order = rootMoves.indices.sortedByDescending { scores[it] }
			val reordered = order.map { rootMoves[it] }
			reordered.forEachIndexed { index, line -> rootMoves[index] = line }
			if (estimates == estimatesBefore) {
				solved = true
				break
			}
			if (budget.expired()) break
		}
		return choices.random(random)
	}

	/** Exact net boxes the player to move gains from [lines] on with best play (within the pruned move set). */
	fun solve(lines: Long): Int = negamax(lines, geometry.lineCount, -INFINITY, INFINITY)

	/** Value of drawing [line] for the player to move in [lines]; captures keep the turn and cost no depth. */
	private fun child(lines: Long, line: Int, depth: Int, captureNode: Boolean, alpha: Int, beta: Int): Int {
		val next = lines or (1L shl line)
		val gained = geometry.completes(lines, line)
		if (gained > 0) return gained + negamax(next, depth, alpha - gained, beta - gained)
		return -negamax(next, if (captureNode) depth else depth - 1, -beta, -alpha)
	}

	private fun negamax(lines: Long, depth: Int, alphaIn: Int, betaIn: Int): Int {
		if (lines == geometry.allLines) return 0
		if ((++nodes and 1023L) == 0L && budget.expired()) throw OutOfTime()
		val forced = forcedCapture(lines)
		if (forced >= 0) {
			val gained = geometry.completes(lines, forced)
			return gained + negamax(lines or (1L shl forced), depth, alphaIn - gained, betaIn - gained)
		}
		val captureNode = capturable
		val estimatesBefore = estimates
		var alpha = alphaIn
		var beta = betaIn
		val slot = slotOf(lines)
		var tableMove = -1
		if (keys[slot] == lines.inv()) {
			val entry = entries[slot]
			val entryDepth = entry ushr DEPTH_SHIFT and 0x7F
			tableMove = entry ushr MOVE_SHIFT and 0x3F
			if (entryDepth == EXACT_DEPTH || entryDepth >= depth) {
				val value = (entry and 0xFF) - VALUE_OFFSET
				if (entryDepth != EXACT_DEPTH) estimates++
				when (entry ushr FLAG_SHIFT and 0x3) {
					BOUND_EXACT -> return value
					BOUND_LOWER -> alpha = maxOf(alpha, value)
					else -> beta = minOf(beta, value)
				}
				if (alpha >= beta) return value
			}
		}
		if (!captureNode && depth <= 0) {
			estimates++
			return estimate(lines)
		}
		val ply = java.lang.Long.bitCount(lines)
		val count = generate(lines, ply, captureNode)
		val list = moves[ply]
		promote(list, count, tableMove)
		var best = -INFINITY
		var bestMove = list[0]
		for (index in 0 until count) {
			val value = child(lines, list[index], depth, captureNode, alpha, beta)
			if (value > best) {
				best = value
				bestMove = list[index]
			}
			if (best > alpha) alpha = best
			if (alpha >= beta) break
		}
		val bound = when {
			best <= alphaIn -> BOUND_UPPER
			best >= beta -> BOUND_LOWER
			else -> BOUND_EXACT
		}
		val storedDepth = if (estimates == estimatesBefore) EXACT_DEPTH else depth.coerceAtMost(EXACT_DEPTH - 1)
		keys[slot] = lines.inv()
		entries[slot] = (best + VALUE_OFFSET) or (storedDepth shl DEPTH_SHIFT) or (bound shl FLAG_SHIFT) or (bestMove shl MOVE_SHIFT)
		return best
	}

	private fun slotOf(lines: Long): Int = ((lines * HASH_MULTIPLIER) ushr tableShift).toInt() and slotMask

	private fun promote(list: IntArray, count: Int, line: Int) {
		if (line < 0) return
		for (index in 1 until count) {
			if (list[index] != line) continue
			System.arraycopy(list, 0, list, 1, index)
			list[0] = line
			return
		}
	}

	/** A capture that is never worse than any alternative, or -1; sets [capturable]. */
	private fun forcedCapture(lines: Long): Int {
		capturable = false
		for (box in 0 until geometry.boxCount) {
			if (geometry.freeSides(lines, box) != 1) continue
			capturable = true
			val line = freeLine(lines, box, -1)
			val neighbour = geometry.across(line, box)
			if (neighbour == DotsAndBoxesGeometry.GROUND || geometry.freeSides(lines, neighbour) != 2) return line
			if (doubleDeal(lines, neighbour, line) < 0) return line
		}
		return -1
	}

	/**
	 * For a capturable box whose string [line] leads into the two-string box [coin]: the line that declines the
	 * last two boxes of a chain (or four of a loop), or -1 when more boxes follow and taking one keeps every option.
	 */
	private fun doubleDeal(lines: Long, coin: Int, line: Int): Int {
		val next = freeLine(lines, coin, line)
		val beyond = geometry.across(next, coin)
		if (beyond == DotsAndBoxesGeometry.GROUND) return next
		val sides = geometry.freeSides(lines, beyond)
		if (sides >= 3) return next
		if (sides == 1) return -1
		val far = geometry.across(freeLine(lines, beyond, next), beyond)
		return if (far != DotsAndBoxesGeometry.GROUND && geometry.freeSides(lines, far) == 1) next else -1
	}

	/** An undrawn line of [box] other than [except]. */
	private fun freeLine(lines: Long, box: Int, except: Int): Int {
		var free = geometry.boxMasks[box] and lines.inv()
		if (except >= 0) free = free and (1L shl except).inv()
		return java.lang.Long.numberOfTrailingZeros(free)
	}

	/** Mask of undrawn lines that would give the opponent a capturable box. */
	private fun unsafeLines(lines: Long): Long {
		var unsafe = 0L
		for (box in 0 until geometry.boxCount) {
			if (geometry.freeSides(lines, box) <= 2) unsafe = unsafe or (geometry.boxMasks[box] and lines.inv())
		}
		return unsafe
	}

	/** Writes the candidate lines of a position without forced capture into `moves[ply]` and returns their count. */
	private fun generate(lines: Long, ply: Int, captureNode: Boolean): Int {
		generated = moves[ply]
		generatedCount = 0
		generatedMask = 0L
		if (captureNode) {
			for (box in 0 until geometry.boxCount) {
				if (geometry.freeSides(lines, box) != 1) continue
				val line = freeLine(lines, box, -1)
				add(line)
				add(doubleDeal(lines, geometry.across(line, box), line))
			}
			return generatedCount
		}
		var safe = geometry.allLines and lines.inv() and unsafeLines(lines).inv()
		while (safe != 0L) {
			add(java.lang.Long.numberOfTrailingZeros(safe))
			safe = safe and (safe - 1)
		}
		scan.scan(lines)
		// Smaller sacrifices first: they are the usual way to hand over the move.
		val order = componentOrder
		for (index in 0 until scan.count) {
			var slot = index
			while (slot > 0 && scan.coins[order[slot - 1]] > scan.coins[index]) {
				order[slot] = order[slot - 1]
				slot--
			}
			order[slot] = index
		}
		for (rank in 0 until scan.count) {
			val index = order[rank]
			add(scan.middle[index])
			add(scan.endA[index])
			if (!scan.loop[index]) add(scan.endB[index])
		}
		return generatedCount
	}

	private fun add(line: Int) {
		if (line < 0 || generatedMask and (1L shl line) != 0L) return
		generatedMask = generatedMask or (1L shl line)
		generated[generatedCount++] = line
	}

	/**
	 * Value of a position at the depth limit: [LoonyEndgame]'s value once no safe line is left, else 0. (A long
	 * chain rule estimate from the half-formed chains of the middle game lost clearly in self-play on 5x5.)
	 */
	private fun estimate(lines: Long): Int {
		if (geometry.allLines and lines.inv() and unsafeLines(lines).inv() != 0L) return 0
		scan.scan(lines)
		return endgame.value(scan)
	}

	private companion object {
		const val INFINITY = 1_000
		const val VALUE_OFFSET = 128
		const val DEPTH_SHIFT = 8
		const val EXACT_DEPTH = 0x7F
		const val FLAG_SHIFT = 15
		const val MOVE_SHIFT = 17
		const val BOUND_EXACT = 0
		const val BOUND_LOWER = 1
		const val BOUND_UPPER = 2
		const val HASH_MULTIPLIER = -7046029254386353131L
	}
}
