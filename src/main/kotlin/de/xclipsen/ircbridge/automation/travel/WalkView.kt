package de.xclipsen.ircbridge.automation.travel

import de.xclipsen.ircbridge.automation.EtherwarpRays
import de.xclipsen.ircbridge.automation.WarpCells
import net.minecraft.util.Mth
import kotlin.math.abs
import kotlin.math.asin
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.sin

/**
 * Where the view of a walk along [path] rests (pure, unit-tested): a hand on a mouse turns it now and then and leaves it alone
 * in between, not a little in every tick. It keeps a direction as long as a run straight on that way stays close to the way
 * ahead ([rest]). Then it takes the one along the next stretch at once: the longest straight line that stays close to it, from
 * the feet or from the bend they come to. Where the way is [tight] it goes along with it ([follow]).
 */
internal class WalkView(private val cells: WarpCells, private val path: WalkPath) {
	private var yaw = Float.NaN
	private val point = DoubleArray(3)
	/** What [tight] found per block of the way. */
	private val rooms = ByteArray(path.length.toInt() + 1)

	fun resume(other: WalkView) {
		yaw = other.yaw
	}

	/** The view goes along with the way ahead, which lies at [wanted] (NaN: none), but not with every little turn of it. */
	fun follow(wanted: Float): Float {
		if (wanted.isNaN() || yaw.isNaN() || abs(Mth.wrapDegrees(wanted - yaw)) > CALM) yaw = wanted
		return yaw
	}

	/** The view of feet at ([x], [z]), [progress] along the way, that get [lead] blocks on during a turn. */
	fun rest(x: Double, z: Double, progress: Double, lead: Double): Float {
		val turned = progress + lead
		if (!yaw.isNaN() && staysClose(x, z, progress, turned)) return yaw
		if (stretch(x, z, progress + NEAR, turned + NEAR)) return yaw
		path.pointAt(turned, point)
		if (stretch(point[0], point[2], turned + NEAR, turned + lead + NEAR)) return yaw
		// Nothing straight ahead: over the bends to where the way gets behind them.
		path.pointAt(turned + lead + NEAR, point)
		yaw = EtherwarpRays.yawOf(point[0] - x, point[2] - z)
		return yaw
	}

	/** Between [from] and [to] the way ends, has a jump or drop to aim at, or an edge, harm or walls close beside it: the view has to be right on it. */
	fun tight(from: Double, to: Double): Boolean = to >= path.length || (from.toInt()..to.toInt()).any(::tight)

	private fun tight(block: Int): Boolean {
		if (rooms[block] == UNSEEN) {
			val arc = block.toDouble()
			path.pointAt(arc, point)
			val aims = path.segmentKind(path.segmentAt(arc)) != WalkCells.WALK
			val narrow = WalkCells.penalty(cells, floor(point[0]).toInt(), floor(point[1] + EPSILON).toInt(), floor(point[2]).toInt()) > MOST_PENALTY
			rooms[block] = if (aims || narrow) TIGHT else WIDE
		}
		return rooms[block] == TIGHT
	}

	/** Straight on from ([x], [z]) the feet stay within [CLOSE] of the way up to [to]. */
	private fun staysClose(x: Double, z: Double, progress: Double, to: Double): Boolean {
		val turn = Math.toRadians(yaw.toDouble())
		val ux = -sin(turn)
		val uz = cos(turn)
		var at = progress + STEP
		while (at < to + STEP) {
			path.pointAt(minOf(at, to), point)
			val dx = point[0] - x
			val dz = point[2] - z
			val along = dx * ux + dz * uz
			if (abs(dx * uz - dz * ux) > CLOSE || along < 0.0 && hypot(dx, dz) > CLOSE) return false
			at += STEP
		}
		return true
	}

	/** Looks from ([x], [z]) along the longest line that stays within [STRAIGHT] of the way from [from] on; false when it ends before [least]. */
	private fun stretch(x: Double, z: Double, from: Double, least: Double): Boolean {
		var first = Float.NaN
		var low = -180.0
		var high = 180.0
		var last = 0.0f
		var at = from
		while (at < from + FAR) {
			path.pointAt(at, point)
			val dx = point[0] - x
			val dz = point[2] - z
			val there = EtherwarpRays.yawOf(dx, dz)
			if (first.isNaN()) first = there
			val off = Mth.wrapDegrees(there - first)
			if (off < low || off > high) break
			last = off
			val away = hypot(dx, dz)
			if (away > STRAIGHT) {
				val room = Math.toDegrees(asin(STRAIGHT / away))
				low = maxOf(low, off - room)
				high = minOf(high, off + room)
			}
			at += STEP
		}
		yaw = first + last
		return at >= least
	}

	private companion object {
		/** [follow] leaves the view alone up to so many degrees off the way. */
		const val CALM = 4.0f
		/** How far beside the way (blocks) a run straight on may get before the view turns, and a new line along it lies. */
		const val CLOSE = 0.35
		const val STRAIGHT = 0.25
		/** The way is looked at in steps of [STEP] blocks, a line from [NEAR] to [FAR] blocks on. */
		const val NEAR = 2.5
		const val FAR = 16.0
		const val STEP = 1.0
		/** A cell of the way with more than a wall at one side is no place to look elsewhere ([WalkCells.penalty]). */
		const val MOST_PENALTY = 1.5 * WalkCells.WALL_PENALTY
		const val EPSILON = 1.0E-3
		const val UNSEEN: Byte = 0
		const val WIDE: Byte = 1
		const val TIGHT: Byte = 2
	}
}
