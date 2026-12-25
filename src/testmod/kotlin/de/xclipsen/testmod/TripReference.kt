package de.xclipsen.testmod

import it.unimi.dsi.fastutil.longs.Long2DoubleOpenHashMap
import it.unimi.dsi.fastutil.longs.Long2LongOpenHashMap
import net.minecraft.core.BlockPos
import java.util.PriorityQueue
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.sqrt

/**
 * The yardstick of the travel trips: about the fewest ticks a body needs on foot from one place to another, whatever
 * the walker does. A search of its own over the blocks (it shares no code with the walker, so both cannot be wrong in the
 * same way), with the times of a real body at this Speed: running, stairs, slopes, jumps, gaps and falls. The way is
 * pulled straight where the ground allows it; corners cost nothing, and a fall lands within [MAX_GAP] blocks of its edge.
 * Pure.
 */
class TripReference(private val terrain: Terrain, val body: Body) {
	/** What a body meets in one cell: the lowest and highest part of the block (0 to 1.5, both 0 = nothing). */
	class Cell(val bottom: Double, val top: Double, val stair: Boolean = false, val harmful: Boolean = false, val drag: Double = 1.0) {
		val empty: Boolean get() = top <= 0.0
	}

	fun interface Terrain {
		fun at(x: Int, y: Int, z: Int): Cell
	}

	/** Way on foot: [ticks] with the start from rest, [blocks] of it across, and the steps [rise] up and [deepest] fall. */
	class Way(val ticks: Double, val blocks: Double, val rise: Double, val deepest: Double)

	/** The player: [speed] is the Hypixel stat, [safeFall] the deepest fall it may take. */
	class Body(speed: Int, val step: Double, jumpStrength: Double, jumpBoost: Int, private val gravity: Double, val safeFall: Double) {
		/** Sprinting on stone, blocks per tick. */
		val run = SPRINT_PER_SPEED * speed / 1000.0
		private val jumpPower = jumpStrength + 0.1 * jumpBoost
		val jumpHeight: Double
		private val rises: DoubleArray
		private val stairUp = max(0.0, 1.0 / STAIR_SPEED - 1.0 / run)
		/** Extra ticks per block down: the body is in the air most of the time there. */
		private val down = max(0.0, 1.0 / downSpeed(speed) - 1.0 / run)
		/** Blocks across per tick of a sprint jump. */
		val airStep = (GAP_BASE + GAP_PER_SPEED * speed) / GAP_TICKS

		init {
			val heights = ArrayList<Double>()
			var velocity = jumpPower
			var y = 0.0
			while (y > -MAX_FALL && heights.size < 400) {
				y += velocity
				velocity = (velocity - gravity) * AIR_DRAG
				heights += y
			}
			rises = heights.toDoubleArray()
			jumpHeight = rises.max()
		}

		/** Ticks from take-off to standing [rise] blocks higher (or lower, negative); endless above the jump's top. */
		fun jumpTicks(rise: Double): Double {
			if (rise > jumpHeight) return Double.POSITIVE_INFINITY
			var top = false
			rises.forEachIndexed { tick, y ->
				if (y >= jumpHeight - 1.0E-9) top = true
				if (top && y <= rise) return tick + 1.0
			}
			return Double.POSITIVE_INFINITY
		}

		/** Ticks from the edge to a floor [depth] blocks lower. */
		fun fallTicks(depth: Double): Double {
			var velocity = 0.0
			var y = 0.0
			var ticks = 0
			while (y < depth && ticks < 400) {
				velocity = (velocity + gravity) * AIR_DRAG
				y += velocity
				ticks++
			}
			return ticks.toDouble()
		}

		/** Ticks for one step of [length] blocks that ends [rise] higher; endless when this body cannot. */
		fun stepTicks(length: Double, rise: Double, stair: Boolean): Double = when {
			rise < -FALL_FROM -> max(length / run, fallTicks(-rise))
			rise <= 0.0 -> length / run - rise * down
			rise <= WALK_UP || stair && rise <= 1.0 -> length / run + rise * stairUp
			rise <= step -> max(length / run, length / STEP_SPEED)
			else -> max(length / run, jumpTicks(rise))
		}

		/** Whether a jump covers [gap] blocks of air to a floor [rise] higher. */
		fun jumps(gap: Int, rise: Double): Boolean = jumpTicks(rise).let { it.isFinite() && airStep * it >= gap }

		val highest: Double get() = max(step, jumpHeight)
	}

	private val floors = Long2DoubleOpenHashMap().apply { defaultReturnValue(UNKNOWN) }

	private class Node(val key: Long, val cost: Double, val estimate: Double)

	/** The best way from the feet cell [from] to [to]; null when there is none within [limit] looked-at places. */
	fun way(from: BlockPos, to: BlockPos, limit: Int = MAX_NODES): Way? {
		val start = stand(from) ?: return null
		val goal = stand(to) ?: return null
		if (start == goal) return Way(0.0, 0.0, 0.0, 0.0)
		val costs = Long2DoubleOpenHashMap().apply { defaultReturnValue(Double.POSITIVE_INFINITY) }
		val parents = Long2LongOpenHashMap()
		val open = PriorityQueue<Node>(compareBy(Node::estimate))
		costs.put(start, 0.0)
		open.add(Node(start, 0.0, estimate(start, goal)))
		var looked = 0
		while (open.isNotEmpty()) {
			val node = open.poll()
			if (node.cost > costs.get(node.key)) continue
			if (node.key == goal) return straighten(chain(parents, start, goal), costs)
			if (++looked > limit) return null
			neighbours(node.key) { next, ticks ->
				val cost = node.cost + ticks
				if (cost < costs.get(next)) {
					costs.put(next, cost)
					parents.put(next, node.key)
					open.add(Node(next, cost, cost + estimate(next, goal)))
				}
			}
		}
		return null
	}

	/** Feet height in the cell, [NO_FLOOR] when a body cannot stand there. */
	fun floor(x: Int, y: Int, z: Int): Double {
		val key = BlockPos.asLong(x, y, z)
		val known = floors.get(key)
		if (known != UNKNOWN) return known
		return floorOf(x, y, z).also { floors.put(key, it) }
	}

	/** The nearest cell to [near] to stand in: itself, then up or down a little, then beside it. */
	private fun stand(near: BlockPos): Long? {
		for ((dx, dz) in AROUND) for (dy in HEIGHTS) {
			if (floor(near.x + dx, near.y + dy, near.z + dz) != NO_FLOOR) return BlockPos.asLong(near.x + dx, near.y + dy, near.z + dz)
		}
		return null
	}

	private fun floorOf(x: Int, y: Int, z: Int): Double {
		val cell = terrain.at(x, y, z)
		val below = terrain.at(x, y - 1, z)
		if (cell.harmful || below.harmful) return NO_FLOOR
		val height = when {
			!cell.empty && cell.top < 1.0 -> y + cell.top
			cell.empty && below.top >= 1.0 -> y - 1 + below.top
			else -> return NO_FLOOR
		}
		return if (clear(x, z, height, height + BODY_HEIGHT)) height else NO_FLOOR
	}

	/** No block between the two heights in this column. */
	private fun clear(x: Int, z: Int, from: Double, to: Double): Boolean {
		for (y in floor(from).toInt()..floor(to - EPSILON).toInt()) {
			val cell = terrain.at(x, y, z)
			if (cell.harmful || !cell.empty && y + cell.bottom < to - EPSILON && y + cell.top > from + EPSILON) return false
		}
		return true
	}

	private inline fun neighbours(key: Long, found: (Long, Double) -> Unit) {
		val x = BlockPos.getX(key)
		val y = BlockPos.getY(key)
		val z = BlockPos.getZ(key)
		val height = floor(x, y, z)
		val drag = terrain.at(x, y, z).drag
		for (side in SIDES) {
			val length = if (side[0] != 0 && side[1] != 0) DIAGONAL else 1.0
			val nx = x + side[0]
			val nz = z + side[1]
			var walks = false
			// Up: every floor a step or a jump reaches.
			for (ny in y..floor(height + body.highest).toInt()) {
				val to = floor(nx, ny, nz)
				if (to == NO_FLOOR || to < height || to - height > body.highest) continue
				if (!passes(x, z, side, height, max(to, height) + BODY_HEIGHT)) continue
				if (to - height <= WALK_UP) walks = true
				found(BlockPos.asLong(nx, ny, nz), body.stepTicks(length, to - height, terrain.at(nx, ny - 1, nz).stair) * drag)
			}
			if (walks || !clear(nx, nz, height, height + BODY_HEIGHT) || !passes(x, z, side, height, height + BODY_HEIGHT)) continue
			// Down: the first floor below.
			val lower = below(nx, y, nz, height)
			if (lower != null) {
				val drop = height - floor(BlockPos.getX(lower), BlockPos.getY(lower), BlockPos.getZ(lower))
				if (drop <= max(body.safeFall, SMALL_DROP)) found(lower, body.stepTicks(length, -drop, false) * drag)
				if (drop <= SMALL_DROP) continue
			}
			// An edge: over the gap.
			for (far in 2..MAX_GAP + 1) {
				val fx = x + side[0] * far
				val fz = z + side[1] * far
				if (!clear(fx, fz, height + LEAP, height + LEAP + BODY_HEIGHT)) break
				val gap = ceil((far - 1) * length - EPSILON).toInt()
				for (fy in floor(height + body.jumpHeight).toInt() downTo y - 1) {
					val to = floor(fx, fy, fz)
					if (to == NO_FLOOR || !body.jumps(gap, to - height)) continue
					found(BlockPos.asLong(fx, fy, fz), max(far * length / body.run, body.jumpTicks(to - height)) * drag)
					break
				}
				val deep = below(fx, y, fz, height) ?: continue
				val drop = height - floor(BlockPos.getX(deep), BlockPos.getY(deep), BlockPos.getZ(deep))
				if (drop > SMALL_DROP && drop <= body.safeFall && body.run * body.fallTicks(drop) >= gap) {
					found(deep, max(far * length / body.run, body.fallTicks(drop)) * drag)
				}
			}
		}
	}

	/** The first floor under [height] in the column, with nothing in between; null over nothing. */
	private fun below(x: Int, y: Int, z: Int, height: Double): Long? {
		for (ny in y downTo floor(height - max(body.safeFall, SMALL_DROP)).toInt()) {
			val to = floor(x, ny, z)
			if (to != NO_FLOOR && to < height) return BlockPos.asLong(x, ny, z)
			val cell = terrain.at(x, ny, z)
			if (!cell.empty || cell.harmful || cell.drag > 1.0) return null
		}
		return null
	}

	/** A body can leave the column towards [side] between the two heights: room above it, and beside it on a diagonal. */
	private fun passes(x: Int, z: Int, side: IntArray, from: Double, to: Double): Boolean {
		if (to > from + BODY_HEIGHT && !clear(x, z, from + BODY_HEIGHT, to)) return false
		if (side[0] == 0 || side[1] == 0) return true
		val low = max(from, to - BODY_HEIGHT)
		return clear(x + side[0], z, low, to) && clear(x, z + side[1], low, to)
	}

	private fun estimate(key: Long, goal: Long): Double {
		val dx = abs(BlockPos.getX(key) - BlockPos.getX(goal))
		val dz = abs(BlockPos.getZ(key) - BlockPos.getZ(goal))
		return (max(dx, dz) + (DIAGONAL - 1.0) * minOf(dx, dz)) / body.run
	}

	private fun chain(parents: Long2LongOpenHashMap, start: Long, goal: Long): List<Long> {
		val cells = ArrayList<Long>()
		var at = goal
		while (at != start) {
			cells += at
			at = parents.get(at)
		}
		cells += start
		return cells.asReversed()
	}

	/** Pulls the grid way straight: the longest straight run from each point that is no slower than its grid cells. */
	private fun straighten(cells: List<Long>, costs: Long2DoubleOpenHashMap): Way {
		var ticks = START_TICKS - flownBlocks(cells) / body.run
		var blocks = 0.0
		var rise = 0.0
		var deepest = 0.0
		var at = 0
		while (at < cells.size - 1) {
			var next = at + 1
			var best = costs.get(cells[next]) - costs.get(cells[at])
			for (far in at + 2..minOf(at + STRAIGHT_CELLS, cells.size - 1)) {
				val straight = line(cells[at], cells[far])
				if (straight <= costs.get(cells[far]) - costs.get(cells[at]) + EPSILON) {
					next = far
					best = straight
				}
			}
			ticks += best
			blocks += across(cells[at], cells[next])
			for (i in at + 1..next) {
				val step = height(cells[i]) - height(cells[i - 1])
				if (step > 0) rise += step else deepest = max(deepest, -step)
			}
			at = next
		}
		return Way(ticks, blocks, rise, deepest)
	}

	/**
	 * Blocks of the way a body covers in the air of its jumps and falls: the search counts the whole flight for the one
	 * cell it crosses, but the run-up before a jump and the ground after a fall go by in the same ticks.
	 */
	private fun flownBlocks(cells: List<Long>): Double {
		var flown = 0.0
		var flat = 0.0
		var owed = 0.0
		for (i in 1 until cells.size) {
			val length = across(cells[i - 1], cells[i])
			val rise = height(cells[i]) - height(cells[i - 1])
			val falls = rise < -FALL_FROM
			val jumps = rise > max(body.step, WALK_UP)
			if (!falls && !jumps) {
				val covered = minOf(owed, length)
				flown += covered
				owed -= covered
				flat += length - covered
				continue
			}
			val ticks = if (falls) body.fallTicks(-rise) else body.jumpTicks(rise)
			val spare = (minOf(body.airStep, body.run) * ticks - length).coerceIn(0.0, (ticks * body.run - length).coerceAtLeast(0.0))
			if (jumps) flown += minOf(flat, spare)
			owed = if (falls) spare else 0.0
			flat = 0.0
		}
		return flown
	}

	/** Ticks to walk straight from one cell to the other without a jump over a gap or a fall; endless when that fails. */
	private fun line(from: Long, to: Long): Double {
		val length = across(from, to)
		val steps = ceil(length / SAMPLE).toInt()
		val x0 = BlockPos.getX(from) + 0.5
		val z0 = BlockPos.getZ(from) + 0.5
		val dx = (BlockPos.getX(to) - BlockPos.getX(from)) / steps.toDouble()
		val dz = (BlockPos.getZ(to) - BlockPos.getZ(from)) / steps.toDouble()
		var y = BlockPos.getY(from)
		var height = height(from)
		var ticks = 0.0
		for (i in 1..steps) {
			val x = x0 + dx * i
			val z = z0 + dz * i
			val cx = floor(x).toInt()
			val cz = floor(z).toInt()
			val ny = (y + 1 downTo y - 1).firstOrNull { floor(cx, it, cz) != NO_FLOOR && abs(floor(cx, it, cz) - height) <= SMALL_DROP } ?: return Double.POSITIVE_INFINITY
			val next = floor(cx, ny, cz)
			val top = max(next, height)
			for (sx in CORNERS) for (sz in CORNERS) {
				if (!clear(floor(x + sx).toInt(), floor(z + sz).toInt(), top + WALK_UP, top + BODY_HEIGHT)) return Double.POSITIVE_INFINITY
			}
			ticks += body.stepTicks(length / steps, next - height, terrain.at(cx, ny - 1, cz).stair) * terrain.at(cx, ny, cz).drag
			y = ny
			height = next
		}
		return if (y == BlockPos.getY(to)) ticks else Double.POSITIVE_INFINITY
	}

	private fun height(key: Long): Double = floor(BlockPos.getX(key), BlockPos.getY(key), BlockPos.getZ(key))

	private fun across(a: Long, b: Long): Double {
		val dx = (BlockPos.getX(a) - BlockPos.getX(b)).toDouble()
		val dz = (BlockPos.getZ(a) - BlockPos.getZ(b)).toDouble()
		return sqrt(dx * dx + dz * dz)
	}

	companion object {
		const val NO_FLOOR = -1.0E9
		private const val UNKNOWN = -2.0E9
		private const val EPSILON = 1.0E-6
		private const val BODY_HEIGHT = 1.8
		private const val MAX_NODES = 600_000
		private const val DIAGONAL = 1.4142135623730951
		/** Vanilla movement on stone: 2.806 blocks per tick for a speed attribute of 1. */
		private const val SPRINT_PER_SPEED = 2.806
		/** Calculated with vanilla's movement (movement report 2.3): stairs stop a body faster than this. */
		private const val STAIR_SPEED = 0.50
		private const val STEP_SPEED = 1.0
		private const val AIR_DRAG = 0.98
		private const val MAX_FALL = 80.0
		/** Up to this a body walks up without Autostep, down to [SMALL_DROP] it runs down like on a slope. */
		private const val WALK_UP = 0.6
		private const val SMALL_DROP = 1.25
		private const val FALL_FROM = 1.25
		/** Longest gap by sprint jump: 3.7, 6.1 and 7.8 blocks at Speed 100, 330 and 500 in 12 ticks. */
		private const val GAP_BASE = 2.7
		private const val GAP_PER_SPEED = 0.0103
		private const val GAP_TICKS = 12.0
		private const val MAX_GAP = 4
		private const val LEAP = 1.0
		/** From standing to full speed costs about this much more than running all the way. */
		private const val START_TICKS = 2.0
		private const val STRAIGHT_CELLS = 48
		private const val SAMPLE = 0.25
		private val CORNERS = doubleArrayOf(-0.3, 0.3)
		private val SIDES = arrayOf(
			intArrayOf(1, 0), intArrayOf(-1, 0), intArrayOf(0, 1), intArrayOf(0, -1), intArrayOf(1, 1), intArrayOf(1, -1), intArrayOf(-1, 1), intArrayOf(-1, -1),
		)
		private val AROUND = listOf(0 to 0, 1 to 0, -1 to 0, 0 to 1, 0 to -1, 1 to 1, 1 to -1, -1 to 1, -1 to -1)
		private val HEIGHTS = intArrayOf(0, -1, 1, -2, 2, -3)

		/** Running down a staircase of full blocks: 0.24, 0.34, 0.42 and 0.57 blocks per tick at Speed 100, 200, 330 and 500. */
		private fun downSpeed(speed: Int): Double {
			val known = arrayOf(100 to 0.24, 200 to 0.34, 330 to 0.42, 500 to 0.57)
			if (speed <= known.first().first) return known.first().second * speed / known.first().first
			val upper = known.indexOfFirst { it.first >= speed }.takeIf { it > 0 } ?: return known.last().second
			val (lowSpeed, low) = known[upper - 1]
			val (highSpeed, high) = known[upper]
			return low + (high - low) * (speed - lowSpeed) / (highSpeed - lowSpeed)
		}
	}
}
