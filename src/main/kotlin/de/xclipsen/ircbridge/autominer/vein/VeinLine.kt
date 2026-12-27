package de.xclipsen.ircbridge.autominer.vein

import it.unimi.dsi.fastutil.longs.LongOpenHashSet
import net.minecraft.core.BlockPos
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.min
import kotlin.math.sqrt

/**
 * The line the feet keep to along a vein (pure, immutable): points about half a block apart with their feet height, the
 * one-block [steps] on it and the ore in reach of every point. Places on it are arc lengths `s` in blocks, 0 to [length];
 * blocks are indices of the [VeinMap] it was planned from. A line can be a single point: a place that reaches it all.
 */
internal class VeinLine(
	private val xs: DoubleArray,
	private val zs: DoubleArray,
	private val feet: DoubleArray,
	/** Ore in reach and in sight, [words] longs per point. */
	private val sight: LongArray,
	private val words: Int,
	/** The vein's blocks when the line was planned; later ones are in reach of no point. */
	val blocks: Int,
	map: VeinMap,
	/** One-block steps by point (a fraction lies between two points), and the standing places before and after each. */
	stepPoints: DoubleArray,
	stepPlaces: List<Place>,
) {
	/** A one-block step at [s] between two standing places, [before] and [after] in the direction in which [s] grows. */
	class Step(val s: Double, val before: Place, val after: Place) {
		/** What the feet gain when [s] grows. */
		val rise: Double get() = after.feetY - before.feetY
	}

	class Place(val x: Double, val feetY: Double, val z: Double)

	class Direction(val x: Double, val z: Double)

	private val arc = DoubleArray(xs.size)

	val points: Int get() = xs.size
	val length: Double get() = arc[arc.size - 1]
	val steps: List<Step>

	/** Where each block is in reach from nearest by, NaN out of reach of the whole line. */
	private val blockArc = DoubleArray(blocks) { Double.NaN }

	/** Blocks in reach of the line. */
	val reached: Int

	init {
		for (i in 1 until xs.size) arc[i] = arc[i - 1] + distance(xs[i] - xs[i - 1], zs[i] - zs[i - 1])
		steps = stepPoints.indices.map { Step(arcAt(stepPoints[it]), stepPlaces[2 * it], stepPlaces[2 * it + 1]) }
		var count = 0
		for (block in 0 until blocks) {
			val pos = map.position(block)
			var nearest = Double.MAX_VALUE
			for (point in xs.indices) {
				if (!sees(point, block)) continue
				val away = distance(BlockPos.getX(pos) + 0.5 - xs[point], BlockPos.getZ(pos) + 0.5 - zs[point])
				if (away >= nearest) continue
				nearest = away
				blockArc[block] = arc[point]
			}
			if (nearest < Double.MAX_VALUE) count++
		}
		reached = count
	}

	fun x(s: Double): Double = at(s, xs)
	fun z(s: Double): Double = at(s, zs)
	fun feetY(s: Double): Double = at(s, feet)

	/** Where along the line [block] is in reach from nearest by, or NaN when it never is. */
	fun along(block: Int): Double = if (block in 0 until blocks) blockArc[block] else Double.NaN

	/** The place on the line nearest to [x], [z]; with [near] only among the points within [NEAR] blocks of that place, where the line passes itself. */
	fun along(x: Double, z: Double, near: Double = Double.NaN): Double {
		var best = near
		var nearest = Double.MAX_VALUE
		if (near.isNaN() || arc[0] >= near - NEAR) {
			best = 0.0
			nearest = distance(x - xs[0], z - zs[0])
		}
		for (i in 1 until xs.size) {
			if (arc[i] < near - NEAR || arc[i - 1] > near + NEAR) continue
			val dx = xs[i] - xs[i - 1]
			val dz = zs[i] - zs[i - 1]
			val square = dx * dx + dz * dz
			if (square == 0.0) continue
			val t = (((x - xs[i - 1]) * dx + (z - zs[i - 1]) * dz) / square).coerceIn(0.0, 1.0)
			val away = distance(x - xs[i - 1] - dx * t, z - zs[i - 1] - dz * t)
			if (away >= nearest) continue
			nearest = away
			best = arc[i - 1] + (arc[i] - arc[i - 1]) * t
		}
		return best
	}

	/** The standing cells the line passes through. */
	fun cells(): LongOpenHashSet {
		val cells = LongOpenHashSet()
		for (i in xs.indices) cells.add(BlockPos.asLong(floor(xs[i]).toInt(), floor(feet[i] + CELL_MARGIN).toInt(), floor(zs[i]).toInt()))
		for (step in steps) for (place in arrayOf(step.before, step.after)) {
			cells.add(BlockPos.asLong(floor(place.x).toInt(), floor(place.feetY + CELL_MARGIN).toInt(), floor(place.z).toInt()))
		}
		return cells
	}

	/** The direction in which [s] grows, over about a block around it; zero on a line of one point. */
	fun tangentAt(s: Double): Direction {
		val from = (s - TANGENT_REACH).coerceIn(0.0, length)
		val to = (s + TANGENT_REACH).coerceIn(0.0, length)
		val dx = x(to) - x(from)
		val dz = z(to) - z(from)
		val size = distance(dx, dz)
		return if (size < 1.0e-6) Direction(0.0, 0.0) else Direction(dx / size, dz / size)
	}

	/** [block] is in reach and in sight from the line at [s]. */
	fun canReach(s: Double, block: Int): Boolean = block in 0 until blocks && sees(nearestPoint(s), block)

	/** Blocks in reach at [s], mined ones included. */
	fun inReach(s: Double): Int {
		val point = nearestPoint(s)
		var count = 0
		for (word in 0 until words) count += java.lang.Long.bitCount(sight[point * words + word])
		return count
	}

	/** The blocks in reach at [s], mined ones included, one after the other. */
	fun forEachInReach(s: Double, action: (Int) -> Unit) {
		val point = nearestPoint(s)
		for (word in 0 until words) {
			var left = sight[point * words + word]
			while (left != 0L) {
				action((word shl 6) + java.lang.Long.numberOfTrailingZeros(left))
				left = left and left - 1L
			}
		}
	}

	private fun sees(point: Int, block: Int): Boolean = sight[point * words + (block shr 6)] ushr block and 1L != 0L

	private fun nearestPoint(s: Double): Int {
		val after = segmentEnd(s)
		return if (after > 0 && abs(s - arc[after - 1]) <= abs(arc[after] - s)) after - 1 else after
	}

	/** The first point at or after [s] (the last one beyond the end). */
	private fun segmentEnd(s: Double): Int {
		var i = 0
		while (i < arc.size - 1 && arc[i] < s) i++
		return i
	}

	private fun at(s: Double, values: DoubleArray): Double {
		val after = segmentEnd(s)
		if (after == 0) return values[0]
		val span = arc[after] - arc[after - 1]
		val t = if (span <= 0.0) 1.0 else ((s - arc[after - 1]) / span).coerceIn(0.0, 1.0)
		return values[after - 1] + (values[after] - values[after - 1]) * t
	}

	private fun arcAt(point: Double): Double {
		val before = point.toInt().coerceIn(0, arc.size - 1)
		val after = min(before + 1, arc.size - 1)
		return arc[before] + (arc[after] - arc[before]) * (point - before)
	}

	private companion object {
		const val TANGENT_REACH = 0.5
		const val NEAR = 2.0
		/** Feet on a carpet or a slab's top stand in the cell above it. */
		const val CELL_MARGIN = 1.0E-3

		fun distance(dx: Double, dz: Double): Double = sqrt(dx * dx + dz * dz)
	}
}
