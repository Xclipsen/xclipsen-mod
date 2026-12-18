package de.xclipsen.ircbridge.automation.travel

import net.minecraft.core.BlockPos
import kotlin.math.min

/**
 * Where the follow walk ([WalkProfile.FOLLOW]) stands on its [legs] and where it steers: the feet's progress along the
 * legs (arc length), the point at an arc length and the pure-pursuit look-ahead point. One per running walk (the
 * executor keeps it through the walk's careful end, whose descent guard reads the same legs); [leg] only moves on.
 * Pure: no client, so the executor's steering is unit tested ([FollowSteer] holds the rules).
 */
internal class FollowCursor(val legs: FollowWalk) {
	/** The leg the feet are on, advanced by [progress]. */
	var leg = 0
		private set

	/** The feet's position along the legs (arc length), advancing [leg] to the leg they are on. */
	fun progress(x: Double, z: Double): Double {
		while (leg < legs.size - 2) {
			val t = legParameter(leg, x, z)
			if (t >= 1.0 || segmentDistance(leg + 1, x, z) < segmentDistance(leg, x, z)) leg++ else break
		}
		return legs.arc[leg] + legParameter(leg, x, z).coerceIn(0.0, 1.0) * legLength(leg)
	}

	/** The arc position of each walk cell: its centre projected onto the leg it belongs to. */
	fun cellArcs(cells: List<Long>): DoubleArray {
		val arcs = DoubleArray(cells.size)
		var cellLeg = 0
		for (i in cells.indices) {
			while (cellLeg < legs.size - 2 && legs.cellIndex[cellLeg + 1] < i) cellLeg++
			val cell = cells[i]
			arcs[i] = legs.arc[cellLeg] + legParameter(cellLeg, BlockPos.getX(cell) + 0.5, BlockPos.getZ(cell) + 0.5).coerceIn(0.0, 1.0) * legLength(cellLeg)
		}
		return arcs
	}

	/** The point at arc length [arc] along the legs (from the current [leg] on) into [out]. */
	fun pointAt(arc: Double, out: DoubleArray) {
		var at = leg
		while (at < legs.size - 2 && legs.arc[at + 1] < arc) at++
		val length = legLength(at)
		val t = if (length < 1.0E-9) 1.0 else ((arc - legs.arc[at]) / length).coerceIn(0.0, 1.0)
		out[0] = legs.xs[at] + (legs.xs[at + 1] - legs.xs[at]) * t
		out[1] = legs.zs[at] + (legs.zs[at + 1] - legs.zs[at]) * t
	}

	/**
	 * The pure-pursuit point for feet at ([x], [z]), [progress] along the legs and moving at [velocity] blocks per tick,
	 * into [out]; returns its arc length. [FollowSteer.lookAhead] ahead, never past a corner by more than its cut (nor
	 * into it from further back than the cut), and only as far as the straight way there stays in the corridor; at least
	 * [FollowSteer.LOOKAHEAD_MIN] ahead.
	 */
	fun lookAhead(x: Double, z: Double, progress: Double, velocity: Double, out: DoubleArray): Double {
		var targetArc = min(progress + FollowSteer.lookAhead(velocity), legs.length)
		for (w in leg + 1 until legs.size - 1) {
			val before = legs.arc[w] - progress
			if (legs.arc[w] >= targetArc) break
			val cap = if (before > legs.cut[w]) legs.arc[w] else legs.arc[w] + legs.cut[w]
			if (cap < targetArc) targetArc = cap
		}
		pointAt(targetArc, out)
		while (targetArc - progress > FollowSteer.LOOKAHEAD_MIN && !legs.corridorClear(x, z, out[0], out[1])) {
			targetArc = progress + (targetArc - progress) * 0.5
			pointAt(targetArc, out)
		}
		if (targetArc - progress < FollowSteer.LOOKAHEAD_MIN) {
			targetArc = min(progress + FollowSteer.LOOKAHEAD_MIN, legs.length)
			pointAt(targetArc, out)
		}
		return targetArc
	}

	private fun legLength(at: Int): Double = legs.arc[at + 1] - legs.arc[at]

	/** The position of the feet at ([x], [z]) along leg [at] (0 at its start, 1 at its end; unclamped). */
	private fun legParameter(at: Int, x: Double, z: Double): Double {
		val ax = legs.xs[at]
		val az = legs.zs[at]
		val ex = legs.xs[at + 1] - ax
		val ez = legs.zs[at + 1] - az
		val lengthSq = ex * ex + ez * ez
		if (lengthSq < 1.0E-9) return 1.0
		return ((x - ax) * ex + (z - az) * ez) / lengthSq
	}

	private fun segmentDistance(at: Int, x: Double, z: Double): Double {
		val t = legParameter(at, x, z).coerceIn(0.0, 1.0)
		val px = legs.xs[at] + (legs.xs[at + 1] - legs.xs[at]) * t
		val pz = legs.zs[at] + (legs.zs[at + 1] - legs.zs[at]) * t
		return FollowWalk.distance(x, z, px, pz)
	}
}

/** The follow walk's steering rules (docs/travel-planner.md, "Walk profiles"). Pure. */
internal object FollowSteer {
	/** Look-ahead of the pure pursuit: base plus per block per tick of speed, its cap and its floor (blocks). */
	const val LOOKAHEAD_BASE = 1.0
	const val LOOKAHEAD_PER_SPEED = 1.6
	const val LOOKAHEAD_MAX = 3.5
	const val LOOKAHEAD_MIN = 0.5

	/** The careful end starts this much before the run's coast reaches the end (blocks). */
	const val TAIL_MARGIN = 1.0

	/**
	 * The careful end takes over only at or below this speed (blocks per tick): the careful rules steer at cell centres,
	 * and a faster run they take over coasts on along the follow course, off the cells (the Galatea fall of part 1:
	 * a hand-over at 0.52 b/t overshot sideways into the column beside the path and fell 4 blocks).
	 */
	const val CAREFUL_END_SPEED = 0.3

	/** The run ends this close to the end of its legs (or within a tick's travel). */
	const val ARRIVE = 0.4

	/** How far ahead the pursuit point lies at [velocity] blocks per tick, before the corner and corridor caps. */
	fun lookAhead(velocity: Double): Double = (LOOKAHEAD_BASE + LOOKAHEAD_PER_SPEED * velocity).coerceAtMost(LOOKAHEAD_MAX)

	/** What the follow walk does with its end this tick. */
	enum class End {
		/** Steer on along the legs. */
		FOLLOW,
		/** The end is within the run's coast but the run is too fast for the careful rules: no forward, the run slows. */
		SLOW,
		/** Hand the last stretch to the careful rules (rest for the teleport or at the route's end). */
		CAREFUL,
	}

	/**
	 * The end rule of a run [remaining] blocks from the end of its legs at [velocity] (one more press adds [press]):
	 * a run that does not end carefully ([endsCarefully] false: no teleport after it and no end brake) always follows.
	 * Otherwise, once the coast with one more press reaches within [TAIL_MARGIN] of the end, the careful rules take
	 * over at [CAREFUL_END_SPEED] or slower; a faster run first slows (no forward) under the follow walk's own steering,
	 * whose coast stays in the columns the plan checked, and keeps slowing ([slowing]: it did last tick) even when its
	 * shorter coast no longer reaches the end, so it never presses again in between. A run about to pass the end hands
	 * over at any speed.
	 */
	fun end(endsCarefully: Boolean, remaining: Double, velocity: Double, press: Double, slowing: Boolean = false): End {
		if (!endsCarefully) return End.FOLLOW
		if (!slowing && remaining > (velocity + press) * WalkModel.COAST_FACTOR + TAIL_MARGIN) return End.FOLLOW
		if (velocity <= CAREFUL_END_SPEED || remaining <= ARRIVE + velocity) return End.CAREFUL
		return End.SLOW
	}
}
