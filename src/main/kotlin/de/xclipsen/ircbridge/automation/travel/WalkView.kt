package de.xclipsen.ircbridge.automation.travel

import de.xclipsen.ircbridge.automation.EtherwarpRays
import net.minecraft.util.Mth
import kotlin.math.abs

/**
 * Where the view of a walk along [path] rests: a hand on a mouse turns it now and then and leaves it alone in between, not a
 * little in every tick. It keeps a direction while the way ahead lies within a few degrees of it, then it takes the one along
 * the next stretch at once: from the feet to the far end of what is about straight there, or from the bend they come to.
 */
internal class WalkView(private val path: WalkPath) {
	private var yaw = Float.NaN
	private val point = DoubleArray(3)

	fun resume(other: WalkView) {
		yaw = other.yaw
	}

	/** Nothing to rest on: the next one follows the way. */
	fun forget() {
		yaw = Float.NaN
	}

	/** The view of feet at ([x], [z]), [progress] along the way, that get [lead] blocks on during a turn; [wanted]: the way ahead. */
	fun rest(x: Double, z: Double, progress: Double, lead: Double, wanted: Float): Float {
		// How far off it may lie differs from rest to rest, as good as drawn.
		if (abs(Mth.wrapDegrees(wanted - yaw)) <= CALM + abs(yaw) % 1.0f * SPREAD) return yaw
		if (!stretch(x, z, progress + NEAR, progress + lead + NEAR)) {
			path.pointAt(progress + lead, point)
			stretch(point[0], point[2], progress + lead + NEAR, 0.0)
		}
		return yaw
	}

	/** Looks from ([x], [z]) along what is straight of the way from [from] on; false when that ends before [least]. */
	private fun stretch(x: Double, z: Double, from: Double, least: Double): Boolean {
		var first = Float.NaN
		var low = 0.0f
		var high = 0.0f
		var last = 0.0f
		var at = from
		while (at < from + FAR) {
			path.pointAt(minOf(at, path.length), point)
			val there = EtherwarpRays.yawOf(point[0] - x, point[2] - z)
			if (first.isNaN()) first = there
			val off = Mth.wrapDegrees(there - first)
			if (maxOf(high, off) - minOf(low, off) > BAND) break
			low = minOf(low, off)
			high = maxOf(high, off)
			last = off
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
		val CALM = (System.getProperty("wv.calm") ?: "8").toFloat()
		val SPREAD = (System.getProperty("wv.spread") ?: "4").toFloat()
		/** What counts as straight (degrees from side to side), looked at in steps of [STEP] blocks from [NEAR] to [FAR] on. */
		val BAND = (System.getProperty("wv.band") ?: "8").toFloat()
		const val NEAR = 2.5
		const val FAR = 14.0
		const val STEP = 1.0
	}
}
