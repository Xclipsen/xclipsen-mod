package de.xclipsen.ircbridge.autominer.vein

import de.xclipsen.ircbridge.automation.EtherwarpRays
import de.xclipsen.ircbridge.automation.WarpCells
import de.xclipsen.ircbridge.automation.travel.WalkCells
import de.xclipsen.ircbridge.automation.travel.WalkPhysics
import de.xclipsen.ircbridge.autominer.walk.OreSpots
import it.unimi.dsi.fastutil.doubles.DoubleArrayList
import it.unimi.dsi.fastutil.doubles.DoubleHeapIndirectPriorityQueue
import it.unimi.dsi.fastutil.ints.IntArrayList
import it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap
import it.unimi.dsi.fastutil.longs.LongArrayList
import net.minecraft.core.BlockPos
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * The cells beside a vein a sneaking player can reach from one cell, the ways between them, the ore each one sees and what
 * standing there costs (pure, single thread, in slices): the ground [VeinLinePlanner] lays its line on.
 *
 * A way is a [WalkCells.move] on the level or, with [steps], over one block up or down, and only counts when it works back
 * too: the line is walked in both directions. Nothing deeper than one block is ever a way, and no cell beside something
 * harmful (lava, fire).
 */
internal class VeinCells(private val cells: WarpCells, private val map: VeinMap, private val steps: Boolean) {
	private val index = Long2IntOpenHashMap().apply { defaultReturnValue(NO_CELL) }
	private val positions = LongArrayList()
	private val feet = DoubleArrayList()

	/** Eight per cell, by [WalkCells] direction: the cell that way, or [NO_CELL]. */
	private val neighbours = IntArrayList()
	private val scratch = LongArray(1)
	private var grown = 0

	/** The blocks the sight bits cover: the vein's when [see] began. */
	var blocks = 0
		private set
	/** Longs per cell in [sight]. */
	var words = 0
		private set
	private var sight = LongArray(0)
	private var inSight = IntArray(0)
	private var cost = DoubleArray(0)
	private var looked = 0

	/** Cell and block pairs whose line of sight was checked (statistics). */
	var sightChecks = 0
		private set

	val size: Int get() = positions.size

	fun x(cell: Int): Double = BlockPos.getX(positions.getLong(cell)) + 0.5
	fun z(cell: Int): Double = BlockPos.getZ(positions.getLong(cell)) + 0.5
	fun feetY(cell: Int): Double = feet.getDouble(cell)

	/** Ore in reach and in sight of [cell]. */
	fun seen(cell: Int): Int = inSight[cell]
	fun costOf(cell: Int): Double = cost[cell]

	/** [a] and [b] lie more than vanilla's step apart in height. */
	fun isStep(a: Int, b: Int): Boolean = abs(feetY(a) - feetY(b)) > LEVEL

	/** A level way leads from [a] straight to [b]. */
	fun levelNeighbours(a: Int, b: Int): Boolean {
		for (direction in 0 until DIRECTIONS) if (neighbours.getInt(a * DIRECTIONS + direction) == b) return !isStep(a, b)
		return false
	}

	// ── Ground ──────────────────────────────────────────────────────────

	/** Starts at the standing cell [start]; false when nobody can stand there, lava is next to it or it is not beside the vein. */
	fun enter(start: Long): Boolean {
		if (!beside(start) || !WalkCells.standable(cells, start) || WalkCells.nearHarm(cells, start)) return false
		add(start)
		return true
	}

	/** Follows the ways out of up to [budget] more cells; true once every reachable cell is known. */
	fun grow(budget: Int): Boolean {
		var left = budget
		while (grown < positions.size && left-- > 0) {
			val from = grown++
			for (direction in 0 until DIRECTIONS) neighbours.add(way(from, direction))
		}
		return grown >= positions.size
	}

	private fun way(from: Int, direction: Int): Int {
		val cell = positions.getLong(from)
		if (!move(cell, direction)) return NO_CELL
		val target = scratch[0]
		if (!beside(target)) return NO_CELL
		if (abs(WalkCells.feetY(cells, target) - feet.getDouble(from)) > (if (steps) MAX_STEP else LEVEL)) return NO_CELL
		if (!move(target, OPPOSITE[direction]) || scratch[0] != cell) return NO_CELL
		val known = index.get(target)
		return if (known != NO_CELL) known else if (WalkCells.nearHarm(cells, target)) NO_CELL else add(target)
	}

	private fun move(cell: Long, direction: Int): Boolean =
		WalkCells.move(cells, BlockPos.getX(cell), BlockPos.getY(cell), BlockPos.getZ(cell), direction, scratch, PHYSICS) != WalkCells.NONE

	private fun add(cell: Long): Int {
		val at = positions.size
		index.put(cell, at)
		positions.add(cell)
		feet.add(WalkCells.feetY(cells, cell))
		return at
	}

	/** Close enough to the vein for some of it to be in reach. */
	private fun beside(cell: Long): Boolean =
		BlockPos.getX(cell) in map.minX - BESIDE..map.maxX + BESIDE && BlockPos.getZ(cell) in map.minZ - BESIDE..map.maxZ + BESIDE &&
			BlockPos.getY(cell) in map.minY - BELOW..map.maxY + ABOVE

	/** Every column under a body standing at [x], [z] has ground of these cells, not more than a block below [feetY] and not above it: that would be a wall. */
	fun carries(x: Double, z: Double, feetY: Double): Boolean {
		val half = WalkCells.BODY_HALF_WIDTH + WalkCells.LINE_MARGIN
		for (corner in 0 until 4) {
			val cx = floor(x + if (corner and 1 == 0) -half else half).toInt()
			val cz = floor(z + if (corner and 2 == 0) -half else half).toInt()
			if (!hasGround(cx, cz, feetY)) return false
		}
		return true
	}

	private fun hasGround(x: Int, z: Int, feetY: Double): Boolean {
		val y = floor(feetY).toInt()
		for (cy in y - 1..y + 2) {
			val cell = index.get(BlockPos.asLong(x, cy, z))
			if (cell != NO_CELL && feet.getDouble(cell) - feetY in -MAX_STEP..LEVEL) return true
		}
		return false
	}

	// ── Sight ───────────────────────────────────────────────────────────

	/** Looks from more cells at the vein, about [budget] sight checks; true once every cell has its ore and its cost. */
	fun see(budget: Int): Boolean {
		if (looked == 0) {
			blocks = map.size
			words = (blocks + 63) shr 6
			sight = LongArray(size * words)
			inSight = IntArray(size)
			cost = DoubleArray(size)
		}
		var left = budget
		while (looked < size && left > 0) {
			val before = sightChecks
			// The rough part of a cell's cost for now; the share of ore in reach needs all cells ([addPoorCells]).
			cost[looked] = 1.0 + wallCost(look(looked)) + EDGE_COST * min(MAX_EDGES, openSides(looked))
			left -= sightChecks - before + 1 + blocks / DISTANCES_PER_CHECK
			looked++
		}
		if (looked < size) return false
		addPoorCells()
		return true
	}

	/** Marks the ore [cell] sees and returns the distance from its middle to the nearest vein block at body height. */
	private fun look(cell: Int): Double {
		val eyeX = x(cell)
		val eyeZ = z(cell)
		val floor = feetY(cell)
		val eyeY = floor + EtherwarpRays.SNEAK_EYE_HEIGHT
		var wall = NO_WALL
		for (block in 0 until blocks) {
			val pos = map.position(block)
			val bx = BlockPos.getX(pos)
			val by = BlockPos.getY(pos)
			val bz = BlockPos.getZ(pos)
			val dx = max(max(bx - eyeX, eyeX - bx - 1), 0.0)
			val dz = max(max(bz - eyeZ, eyeZ - bz - 1), 0.0)
			val flat = dx * dx + dz * dz
			if (flat < wall * wall && by >= floor + WALL_FROM && by <= floor + WALL_TO) wall = sqrt(flat)
			val dy = max(max(by - eyeY, eyeY - by - 1), 0.0)
			if (flat + dy * dy > REACH * REACH) continue
			sightChecks++
			if (!OreSpots.visibleFrom(cells, eyeX, eyeY, eyeZ, pos, REACH)) continue
			sight[cell * words + (block shr 6)] = sight[cell * words + (block shr 6)] or (1L shl block)
			inSight[cell]++
		}
		return wall
	}

	private fun wallCost(wall: Double): Double = NEAR_COST * max(0.0, NEAR_WALL - wall) + FAR_COST * max(0.0, wall - FAR_WALL)

	/** Sides of [cell] a sneaking player could step off: open at body height, without level ground. */
	private fun openSides(cell: Int): Int {
		val pos = positions.getLong(cell)
		var open = 0
		for (direction in 0 until 4) {
			val beside = neighbours.getInt(cell * DIRECTIONS + direction)
			if (beside != NO_CELL && !isStep(cell, beside)) continue
			val x = BlockPos.getX(pos) + WalkCells.DIRECTIONS_X[direction]
			val y = BlockPos.getY(pos)
			val z = BlockPos.getZ(pos) + WalkCells.DIRECTIONS_Z[direction]
			if ((-1..1).all { WalkCells.passable(cells.flags(x, y + it, z)) }) open++
		}
		return open
	}

	/** A cell that sees little ore beside the best ones costs more. */
	private fun addPoorCells() {
		val sorted = inSight.filter { it > 0 }.sorted()
		if (sorted.isEmpty()) return
		val good = GOOD_SHARE * sorted[((sorted.size - 1) * BEST_CELLS).toInt()]
		for (cell in 0 until size) cost[cell] += POOR_COST * (1.0 - min(1.0, inSight[cell] / good))
	}

	/** Adds the ore [cell] sees to the bits [covered]. */
	fun cover(cell: Int, covered: LongArray) {
		for (word in 0 until words) covered[word] = covered[word] or sight[cell * words + word]
	}

	/** Ore [cell] sees that [covered] lacks. */
	fun newOre(cell: Int, covered: LongArray): Int {
		var count = 0
		for (word in 0 until words) count += java.lang.Long.bitCount(sight[cell * words + word] and covered[word].inv())
		return count
	}

	// ── Ways ────────────────────────────────────────────────────────────

	/** The cheapest ways from one cell to all others. */
	class Ways(val from: Int, val cost: DoubleArray, private val previous: IntArray) {
		/** Appends the cells after [from] up to [to]. */
		fun appendTo(path: IntArrayList, to: Int) {
			val at = path.size
			var cell = to
			while (cell != from) {
				path.add(at, cell)
				cell = previous[cell]
			}
		}
	}

	fun waysFrom(source: Int): Ways {
		val total = DoubleArray(size) { Double.POSITIVE_INFINITY }
		val previous = IntArray(size) { NO_CELL }
		val queue = DoubleHeapIndirectPriorityQueue(total)
		total[source] = 0.0
		queue.enqueue(source)
		while (!queue.isEmpty) {
			val cell = queue.dequeue()
			for (direction in 0 until DIRECTIONS) {
				val next = neighbours.getInt(cell * DIRECTIONS + direction)
				if (next == NO_CELL) continue
				val length = if (direction < 4) 1.0 else SQRT2
				val through = total[cell] + length * 0.5 * (cost[cell] + cost[next]) + if (isStep(cell, next)) STEP_COST else 0.0
				if (through >= total[next] - 1.0e-9) continue
				total[next] = through
				previous[next] = cell
				if (queue.contains(next)) queue.changed(next) else queue.enqueue(next)
			}
		}
		return Ways(source, total, previous)
	}

	companion object {
		/** A block counts as in reach up to here, from the sneaking eye to the middle of a face: a little inside vanilla's 4.5. */
		const val REACH = 4.4

		private const val NO_CELL = -1
		private const val DIRECTIONS = 8
		private const val SQRT2 = 1.4142135623730951

		/** The way back of every [WalkCells] direction. */
		private val OPPOSITE = intArrayOf(1, 0, 3, 2, 7, 6, 5, 4)

		/** Feet this far apart are level ground (vanilla walks up 0.6); one block, with thin snow, is a step. */
		private const val LEVEL = 0.601
		private const val MAX_STEP = 1.01

		/** Moves up to one full block up (a jump or Autostep) and one down. */
		private val PHYSICS = WalkPhysics(stepHeight = 1.0, dropLimit = 1)

		/** Cells this far around the vein's box can see some of it. */
		private const val BESIDE = 5
		private const val BELOW = 6
		private const val ABOVE = 5

		// What standing in a cell costs per block of way, chosen by eye on the pictures of the research's veins.
		/** The wall nearer or further than this costs, per block. */
		private const val NEAR_WALL = 2.5
		private const val FAR_WALL = 3.5
		private const val NEAR_COST = 2.0
		private const val FAR_COST = 0.5
		/** Wall is ore whose bottom lies this high over the feet; without any it counts as [NO_WALL] away. */
		private const val WALL_FROM = 0.9
		private const val WALL_TO = 2.0
		private const val NO_WALL = 9.0
		/** Per side the player could step off. */
		private const val EDGE_COST = 1.5
		private const val MAX_EDGES = 2
		/** For no ore in sight, falling to 0 at [GOOD_SHARE] of what the best cells see. */
		private const val POOR_COST = 1.2
		private const val GOOD_SHARE = 0.6
		private const val BEST_CELLS = 0.98
		/** Extra cost of a one-block step. */
		private const val STEP_COST = 4.0

		/** This many distances cost about as much as one sight check. */
		private const val DISTANCES_PER_CHECK = 64
	}
}
