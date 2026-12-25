package de.xclipsen.ircbridge

import net.minecraft.core.BlockPos
import net.minecraft.world.phys.AABB
import net.minecraft.world.phys.Vec3
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * The pure part of the mining target search behind the Next Block Advisor and the Auto Miner ([MiningScene] feeds it the
 * world): the Mining Spread rule, what a break is expected to yield, which blocks it likely takes, and the pruned
 * best-first scan over the blocks in reach. Only [BlockPos] and lookups passed in, so it is unit-tested.
 */
internal object MiningSearchCore {
	/** Expected blocks of a break (the mined one plus its spread) and what they are worth. */
	data class Outcome(val blocks: Double, val value: Double)

	/** One evaluated option of [scan]: its [outcome], [score], how much of it can be seen and the ticks its break takes. */
	class Scored<C>(val item: C, val outcome: Outcome, val score: Double, val visible: Double, val time: Double)

	/** Extra ticks for a block that can barely be seen; a hidden block is harder to hit, not worth less. */
	const val HIDDEN_TICKS = 4.7
	/** What a block seen less than its scene's floor costs on top (the Auto Miner's sliver of a block). */
	const val BARELY_VISIBLE_TICKS = 40.0

	/**
	 * Ticks that seeing only [visible] (0..1) of a block adds to its break: up to [HIDDEN_TICKS] as it gets harder to hit,
	 * and [BARELY_VISIBLE_TICKS] more below [minVisible], so such a block is taken only without a clearer one in reach.
	 */
	fun hiddenTicks(visible: Double, minVisible: Double = 0.0): Double =
		HIDDEN_TICKS * (1.0 - visible) + if (visible < minVisible) BARELY_VISIBLE_TICKS else 0.0

	/**
	 * Height part of the spread rule: at most [MAX_SPREAD_DY] above or below the mined block, and nothing below the
	 * player's feet (compared with the exact feet height, so carpets count) when the mined block is at or above them.
	 */
	fun isEligible(dy: Int, minedY: Int, playerY: Double): Boolean =
		abs(dy) <= MAX_SPREAD_DY && !(minedY >= playerY && minedY + dy < playerY)

	/**
	 * Blocks the Mining Spread of breaking [center] can take, ring by ring (Chebyshev distance 1 to
	 * [MiningSpreadFeature.MAX_SPREAD_RING], see [isEligible]): same [family] ([familyAt]) and a face touching air
	 * ([isAir]; bedrock does not count). Empty rings are left out; stops once [stopAfter] blocks are found.
	 */
	fun eligibleRings(
		center: BlockPos,
		family: String,
		playerY: Double,
		stopAfter: Int,
		familyAt: (BlockPos) -> String?,
		isAir: (BlockPos) -> Boolean,
	): List<List<BlockPos>> {
		val rings = ArrayList<List<BlockPos>>()
		var found = 0
		for (ring in 1..MiningSpreadFeature.MAX_SPREAD_RING) {
			if (found >= stopAfter) break
			val members = ArrayList<BlockPos>()
			for (dx in -ring..ring) for (dy in -MAX_SPREAD_DY..MAX_SPREAD_DY) for (dz in -ring..ring) {
				if (max(max(abs(dx), abs(dy)), abs(dz)) != ring || !isEligible(dy, center.y, playerY)) continue
				val pos = center.offset(dx, dy, dz)
				if (familyAt(pos) != family) continue
				// The spread itself only takes blocks with a face touching air.
				if (FACES.any { (fx, fy, fz) -> isAir(pos.offset(fx, fy, fz)) }) members += pos
			}
			if (members.isNotEmpty()) {
				rings += members
				found += members.size
			}
		}
		return rings
	}

	/**
	 * Expected blocks and worth of a break worth [ownValue] whose spread takes [extra] blocks on average from [rings]:
	 * the spread picks evenly within the nearest ring and only moves one ring out when it runs out, so each ring member
	 * is taken with the chance the blocks left give it ([memberValue] is what one is worth when the spread takes it).
	 */
	fun spreadOutcome(ownValue: Double, extra: Double, rings: List<List<BlockPos>>, memberValue: (BlockPos) -> Double): Outcome {
		var remaining = extra
		var blocks = 1.0
		var value = ownValue
		for (ring in rings) {
			if (remaining <= 0.0) break
			val chance = min(1.0, remaining / ring.size)
			blocks += chance * ring.size
			value += chance * ring.sumOf(memberValue)
			remaining -= ring.size
		}
		return Outcome(blocks, value)
	}

	/** [pos] and every ring member its spread ([extra] blocks on average over [rings]) takes with at least even odds. */
	fun likelyTaken(pos: BlockPos, extra: Double, rings: List<List<BlockPos>>): Set<BlockPos> {
		var remaining = extra
		val taken = HashSet<BlockPos>()
		taken += pos
		for (ring in rings) {
			if (remaining <= 0.0) break
			if (remaining / ring.size >= SIMULATE_TAKEN_CHANCE) taken += ring
			remaining -= ring.size
		}
		return taken
	}

	/**
	 * Best-first scan over [ranked] (each with the highest score it could reach, best first): [skip]ped items are passed
	 * over, [visibility] (null once the ray budget is spent, which ends the scan) of 0 drops an item, and [evaluate]
	 * scores the rest. Stops after [maxEvaluated] items or once no later item can come within [margin] of the best score
	 * so far (margin 0: exact pruning for the plain best). Returns the evaluated items in scan order; the first highest
	 * score among them is the plain best.
	 */
	fun <C> scan(
		ranked: List<Pair<C, Double>>,
		maxEvaluated: Int,
		margin: (Double) -> Double,
		skip: (C) -> Boolean,
		visibility: (C) -> Double?,
		evaluate: (C, Double) -> Scored<C>,
	): List<Scored<C>> {
		val result = ArrayList<Scored<C>>()
		var best = Double.NEGATIVE_INFINITY
		for ((item, upper) in ranked) {
			if ((result.isNotEmpty() && upper <= best - margin(best)) || result.size >= maxEvaluated) break
			if (skip(item)) continue
			val visible = visibility(item) ?: break
			if (visible <= 0.0) continue
			val scored = evaluate(item, visible)
			result += scored
			if (scored.score > best) best = scored.score
		}
		return result
	}

	/**
	 * The blocks connected to [start] through face and edge neighbours (18-connectivity) for which [member] holds, [start]
	 * itself included whether or not [member] holds for it; at most [limit] blocks, nearest steps first.
	 */
	fun connected(start: BlockPos, limit: Int, member: (BlockPos) -> Boolean): Set<BlockPos> {
		val found = LinkedHashSet<BlockPos>()
		found += start
		val queue = ArrayDeque<BlockPos>()
		queue += start
		while (queue.isNotEmpty() && found.size < limit) {
			val pos = queue.removeFirst()
			for ((dx, dy, dz) in NEIGHBOURS_18) {
				val next = pos.offset(dx, dy, dz)
				if (next in found || !member(next)) continue
				found += next
				queue += next
				if (found.size >= limit) break
			}
		}
		return found
	}

	/**
	 * Whether the segment from [start] to [end] crosses one of [boxes] (or starts inside one): a line of sight that
	 * passes through another player's inflated hitbox.
	 */
	fun segmentBlocked(start: Vec3, end: Vec3, boxes: List<AABB>): Boolean {
		for (box in boxes) {
			if (box.contains(start) || box.clip(start, end).isPresent) return true
		}
		return false
	}

	/** The six face offsets of a block. */
	val FACES = listOf(Triple(1, 0, 0), Triple(-1, 0, 0), Triple(0, 1, 0), Triple(0, -1, 0), Triple(0, 0, 1), Triple(0, 0, -1))
	/** Face and edge neighbour offsets: the blocks a vein continues to. */
	val NEIGHBOURS_18: List<Triple<Int, Int, Int>> = buildList {
		for (dx in -1..1) for (dy in -1..1) for (dz in -1..1) {
			val sum = abs(dx) + abs(dy) + abs(dz)
			if (sum in 1..2) add(Triple(dx, dy, dz))
		}
	}
	/** The spread never takes blocks more than this far above or below the mined block. */
	const val MAX_SPREAD_DY = 1
	/** A spread block counts as taken (turned into bedrock) for a follow-up from this chance on. */
	const val SIMULATE_TAKEN_CHANCE = 0.5
}
