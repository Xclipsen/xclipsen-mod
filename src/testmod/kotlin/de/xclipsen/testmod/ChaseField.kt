package de.xclipsen.testmod

import it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap
import it.unimi.dsi.fastutil.longs.Long2LongOpenHashMap
import it.unimi.dsi.fastutil.longs.LongArrayFIFOQueue
import net.minecraft.core.BlockPos
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max

/**
 * How the mobs of [MobSimulation] get to the player: one search outwards from the player's cell serves all of them. They walk, jump
 * up one block and drop down three. Pure.
 */
class ChaseField(private val ground: TripReference) {
	/** Where to walk, and whether a jump is due on the way there. */
	class Heading(val x: Double, val z: Double, val jump: Boolean)

	private val steps = Long2IntOpenHashMap().apply { defaultReturnValue(NO_WAY) }
	private val next = Long2LongOpenHashMap()
	private val queue = LongArrayFIFOQueue()
	private var target = NOWHERE

	/** The player's feet are at ([x], [y], [z]); over nothing to stand on the last place counts on. */
	fun aim(x: Double, y: Double, z: Double) {
		val cell = cellAt(x, y, z) ?: return
		if (cell == target) return
		target = cell
		steps.clear()
		next.clear()
		queue.clear()
		steps.put(cell, 0)
		queue.enqueue(cell)
		while (!queue.isEmpty) {
			val at = queue.dequeueLong()
			val far = steps.get(at) + 1
			if (far > MAX_STEPS) continue
			for (side in SIDES) comeFrom(at, side, far)
		}
	}

	fun clear() {
		target = NOWHERE
		steps.clear()
		next.clear()
	}

	/** Every cell from which a mob steps into [at]. */
	private fun comeFrom(at: Long, side: IntArray, far: Int) {
		val x = BlockPos.getX(at)
		val y = BlockPos.getY(at)
		val z = BlockPos.getZ(at)
		val height = ground.floor(x, y, z)
		for (ny in y + DROP downTo y - 1) {
			val nx = x + side[0]
			val nz = z + side[1]
			val cell = BlockPos.asLong(nx, ny, nz)
			if (steps.containsKey(cell)) continue
			val from = ground.floor(nx, ny, nz)
			if (from == TripReference.NO_FLOOR || height - from > JUMP || from - height > DROP) continue
			val top = max(from, height) + BODY_HEIGHT
			if (!ground.clear(nx, nz, from, top) || !ground.clear(x, z, height, top)) continue
			steps.put(cell, far)
			next.put(cell, at)
			queue.enqueue(cell)
		}
	}

	/** Steps from the feet at ([x], [y], [z]) to the player, or [NO_WAY]. */
	fun steps(x: Double, y: Double, z: Double): Int = steps.get(cellAt(x, y, z) ?: return NO_WAY)

	/** The way of a mob at ([x], [y], [z]): as far along it as a straight line goes; null where there is none. */
	fun heading(x: Double, y: Double, z: Double): Heading? {
		val here = cellAt(x, y, z) ?: return null
		if (steps.get(here) <= 0) return null
		var cell = next.get(here)
		val jump = height(cell) - height(here) > STEP
		if (!jump) {
			for (step in 1..STRAIGHT_STEPS) {
				if (steps.get(cell) == 0) break
				val further = next.get(cell)
				if (!isStraight(x, z, here, further)) break
				cell = further
			}
		}
		return Heading(BlockPos.getX(cell) + 0.5, BlockPos.getZ(cell) + 0.5, jump)
	}

	/** A body at ([x], [y], [z]) gets to the middle of the cell ([toX], [toZ]) beside it on level ground. */
	fun strolls(x: Double, y: Double, z: Double, toX: Int, toZ: Int): Boolean {
		val here = cellAt(x, y, z) ?: return false
		val to = BlockPos.asLong(toX, BlockPos.getY(here), toZ)
		return height(to) != TripReference.NO_FLOOR && isStraight(x, z, here, to)
	}

	private fun height(cell: Long): Double = ground.floor(BlockPos.getX(cell), BlockPos.getY(cell), BlockPos.getZ(cell))

	/** A body walks from ([x], [z]) in the cell [from] straight to the middle of [to] without a jump or a drop. */
	private fun isStraight(x: Double, z: Double, from: Long, to: Long): Boolean {
		val dx = BlockPos.getX(to) + 0.5 - x
		val dz = BlockPos.getZ(to) + 0.5 - z
		val samples = ceil(hypot(dx, dz) / SAMPLE).toInt()
		var height = height(from)
		for (i in 1..samples) {
			val px = x + dx * i / samples
			val pz = z + dz * i / samples
			val middle = floorNear(floor(px).toInt(), floor(pz).toInt(), height) ?: return false
			for (cx in CORNERS) for (cz in CORNERS) floorNear(floor(px + cx).toInt(), floor(pz + cz).toInt(), middle) ?: return false
			height = middle
		}
		return abs(height - height(to)) < SAME
	}

	private fun floorNear(x: Int, z: Int, height: Double): Double? {
		val y = floor(height).toInt()
		return (y + 1 downTo y - 1).map { ground.floor(x, it, z) }.firstOrNull { it != TripReference.NO_FLOOR && abs(it - height) <= STEP }
	}

	/** The cell a body with its feet there stands in, also in the middle of a jump or right beside an edge. */
	private fun cellAt(x: Double, y: Double, z: Double): Long? {
		val cy = floor(y + SAME).toInt()
		for ((dx, dz) in listOf(0.0 to 0.0, HALF_WIDTH to 0.0, -HALF_WIDTH to 0.0, 0.0 to HALF_WIDTH, 0.0 to -HALF_WIDTH)) {
			val cx = floor(x + dx).toInt()
			val cz = floor(z + dz).toInt()
			val ny = (cy + 1 downTo cy - IN_AIR).firstOrNull { ny -> ground.floor(cx, ny, cz).let { it != TripReference.NO_FLOOR && it <= y + STEP } }
			if (ny != null) return BlockPos.asLong(cx, ny, cz)
		}
		return null
	}

	companion object {
		const val NO_WAY = -1
		private const val NOWHERE = Long.MIN_VALUE
		/** So far a mob follows, in cells. */
		private const val MAX_STEPS = 28
		private const val DROP = 3
		private const val JUMP = 1.1
		private const val STEP = 0.6
		private const val BODY_HEIGHT = 1.8
		private const val HALF_WIDTH = 0.29
		private const val IN_AIR = 2
		private const val STRAIGHT_STEPS = 8
		private const val SAMPLE = 0.3
		private const val SAME = 0.01
		private val CORNERS = doubleArrayOf(-HALF_WIDTH, HALF_WIDTH)
		private val SIDES = arrayOf(intArrayOf(1, 0), intArrayOf(-1, 0), intArrayOf(0, 1), intArrayOf(0, -1))
	}
}
