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
 * Where the view of a walk along [path] rests: a hand on a mouse turns it now and then and leaves it alone in between, not a
 * little in every tick. It keeps a direction as long as a run straight on that way stays close to the way ahead. Then it takes
 * the one along the next stretch at once: the longest straight line that stays close to it, from the feet or from the bend
 * they come to.
 */
internal class WalkView(private val cells: WarpCells, private val path: WalkPath) {
	private var yaw = Float.NaN
	private val point = DoubleArray(3)
	private val tights = ByteArray(path.length.toInt() + 1)

	fun resume(other: WalkView) {
		yaw = other.yaw
	}

	/** No rest there: the view goes along with the way ahead, which lies at [wanted] (NaN: none). */
	fun follow(wanted: Float): Float {
		yaw = wanted
		return wanted
	}

	/** The view of feet at ([x], [z]), [progress] along the way, that get [lead] blocks on during a turn. */
	fun rest(x: Double, z: Double, progress: Double, lead: Double): Float {
		val turned = progress + lead
		if (!yaw.isNaN() && staysClose(x, z, progress, turned + HOLD)) return yaw
		if (stretch(x, z, progress + NEAR, turned + NEAR)) return yaw
		path.pointAt(turned, point)
		if (stretch(point[0], point[2], turned + NEAR, turned + lead + NEAR)) return yaw
		// Nothing straight ahead: over the bends to where the way gets behind them.
		path.pointAt(turned + lead + NEAR, point)
		yaw = EtherwarpRays.yawOf(point[0] - x, point[2] - z)
		return yaw
	}

	/** Up to [to] the way is no wider than a block (edges on both sides, or harm beside it), or a step or a jump that takes aim. */
	fun tight(from: Double, to: Double): Boolean = FIRM && (from.toInt()..minOf(to, path.length).toInt()).any(::tight)

	private fun tight(arc: Int): Boolean {
		if (tights[arc] == UNSEEN) {
			path.pointAt(arc.toDouble(), point)
			val y = floor(path.groundAt(arc.toDouble()) + EPSILON).toInt()
			val aims = path.segmentKind(path.segmentAt(arc.toDouble())) != WalkCells.WALK
			tights[arc] = if (aims || WalkCells.penalty(cells, floor(point[0]).toInt(), y, floor(point[2]).toInt()) >= 2 * WalkCells.EDGE_PENALTY) TIGHT else WIDE
		}
		return tights[arc] == TIGHT
	}

	/** Straight on from ([x], [z]) the feet stay within [CLOSE] of the way up to [to]. */
	private fun staysClose(x: Double, z: Double, progress: Double, to: Double): Boolean {
		val turn = Math.toRadians(yaw.toDouble())
		val ux = -sin(turn)
		val uz = cos(turn)
		var at = progress + STEP
		while (at < to + STEP) {
			path.pointAt(minOf(at, to, path.length), point)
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
			path.pointAt(minOf(at, path.length), point)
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
			if (at >= path.length) {
				at = Double.MAX_VALUE
				break
			}
			at += STEP
		}
		yaw = first + last
		return at >= least
	}

	private companion object {
		val HOLD = (System.getProperty("wv.hold") ?: "0").toDouble()
		const val UNSEEN: Byte = 0
		const val WIDE: Byte = 1
		const val TIGHT: Byte = 2
		const val EPSILON = 1.0E-3
		/** How far beside the way (blocks) a run straight on may get before the view turns, and a new line along it lies. */
		val CLOSE = (System.getProperty("wv.close") ?: "0.35").toDouble()
		val FIRM = System.getProperty("wv.firm") != "0"
		val STRAIGHT = (System.getProperty("wv.straight") ?: "0.25").toDouble()
		/** The way is looked at in steps of [STEP] blocks, a line from [NEAR] to [FAR] blocks on. */
		const val NEAR = 2.5
		const val FAR = 16.0
		const val STEP = 1.0
	}
}
