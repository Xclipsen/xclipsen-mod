package de.xclipsen.ircbridge.autominer.walk

import de.xclipsen.ircbridge.automation.WarpCells
import de.xclipsen.ircbridge.automation.travel.LiquidCells
import de.xclipsen.ircbridge.automation.travel.WalkCells
import de.xclipsen.ircbridge.automation.travel.WalkSearch
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap
import it.unimi.dsi.fastutil.longs.LongArrayList
import net.minecraft.core.BlockPos
import kotlin.math.floor
import kotlin.math.sqrt

/**
 * The next mining spot for one ore family (pure, unit-tested): the standing cell, among those a [WalkSearch] settled,
 * with the best goal rate `ores / (walk ticks + overhead + ores · ticks per ore)`: the ore blocks mined there per tick
 * of the whole trip. So a near spot with two blocks beats a far one with three, and a cluster twice as far beats a
 * single block next door. The walk counts the search's cost (blocks, with its wall and jump prices), not the straight
 * distance.
 *
 * Every cell first gets an upper bound from a prefix-sum count of the [ores] in the box its reach can cover (the rate
 * grows with the ore count, so the bound holds); cells are then scored exactly in bound order (ores within [reach] of
 * the eye whose open face the eye sees, [visibleFrom]) until no bound can beat the best exact rate or [maxEvaluated]
 * cells were scored. [excluded] cells (a stalled spot, another player near) and those in water are skipped.
 */
internal object OreSpots {
	/** Vanilla block reach, eye to the block's centre, as the miner stand-in counts it. */
	const val DEFAULT_REACH = 4.5

	class Choice(
		val cell: Long,
		/** Ores in reach and visible from the spot. */
		val ores: Int,
		val walkTicks: Double,
		val rate: Double,
		/** Cells scored exactly, cells ranked. */
		val evaluated: Int,
		val ranked: Int,
		/** The best upper bound among cells not scored (NaN when all were). */
		val nextBound: Double,
	)

	class Request(
		val cells: WarpCells,
		val search: WalkSearch,
		/** Target ores (packed positions) with a face touching a passable cell. */
		val ores: LongArray,
		/** Mining ticks per ore, including the turn to the next one. */
		val ticksPerOre: Double,
		/** Walking ticks per search cost unit (block). */
		val ticksPerBlock: Double,
		/** Fixed ticks per trip (settling, the first aim). */
		val overheadTicks: Double,
		val reach: Double = DEFAULT_REACH,
		val maxEvaluated: Int = 48,
		val excluded: (Long) -> Boolean = { false },
	)

	fun choose(request: Request): Choice? {
		val ores = request.ores
		if (ores.isEmpty()) return null
		val grid = OreGrid(ores)
		val cells = request.search
		val count = cells.nodeCount
		val bounds = DoubleArray(count)
		val order = ArrayList<Int>()
		for (node in 0 until count) {
			if (!cells.isClosed(node)) continue
			val cell = cells.cellAt(node)
			val x = BlockPos.getX(cell)
			val y = BlockPos.getY(cell)
			val z = BlockPos.getZ(cell)
			val upper = grid.count(x - HORIZONTAL_BOX, y - BELOW_BOX, z - HORIZONTAL_BOX, x + HORIZONTAL_BOX, y + ABOVE_BOX, z + HORIZONTAL_BOX)
			if (upper == 0) continue
			bounds[node] = rate(upper.toDouble(), cells.costAt(node), request)
			order += node
		}
		order.sortByDescending { bounds[it] }
		var best: Choice? = null
		var evaluated = 0
		var index = 0
		while (index < order.size) {
			val node = order[index]
			if (best != null && bounds[node] <= best.rate) break
			if (evaluated >= request.maxEvaluated) break
			index++
			val cell = cells.cellAt(node)
			if (request.excluded(cell) || LiquidCells.wet(request.cells, cell)) continue
			evaluated++
			val visible = visibleOres(request, grid, cell)
			if (visible == 0) continue
			val walk = cells.costAt(node) * request.ticksPerBlock
			val score = rate(visible.toDouble(), cells.costAt(node), request)
			if (best == null || score > best.rate) best = Choice(cell, visible, walk, score, evaluated, order.size, Double.NaN)
		}
		val next = if (index < order.size) bounds[order[index]] else Double.NaN
		return best?.let { Choice(it.cell, it.ores, it.walkTicks, it.rate, evaluated, order.size, next) }
	}

	/** Ores mined per tick of the trip for [ores] ores at search cost [cost]. */
	fun rate(ores: Double, cost: Double, request: Request): Double =
		ores / (cost * request.ticksPerBlock + request.overheadTicks + ores * request.ticksPerOre)

	/** Target ores within reach of a player standing on [cell] whose open face the eye sees. */
	fun visibleOres(request: Request, cell: Long): Int = visibleOres(request, OreGrid(request.ores), cell)

	private fun visibleOres(request: Request, grid: OreGrid, cell: Long): Int {
		val x = BlockPos.getX(cell)
		val y = BlockPos.getY(cell)
		val z = BlockPos.getZ(cell)
		val eyeX = x + 0.5
		val eyeY = WalkCells.feetY(request.cells, x, y, z) + WalkCells.EYE_HEIGHT
		val eyeZ = z + 0.5
		val reach = request.reach * request.reach
		var visible = 0
		grid.forEach(x - HORIZONTAL_BOX, y - BELOW_BOX, z - HORIZONTAL_BOX, x + HORIZONTAL_BOX, y + ABOVE_BOX, z + HORIZONTAL_BOX) { ore ->
			val ox = BlockPos.getX(ore) + 0.5 - eyeX
			val oy = BlockPos.getY(ore) + 0.5 - eyeY
			val oz = BlockPos.getZ(ore) + 0.5 - eyeZ
			if (ox * ox + oy * oy + oz * oz <= reach && visibleFrom(request.cells, eyeX, eyeY, eyeZ, ore)) visible++
		}
		return visible
	}

	private val FACES = arrayOf(
		intArrayOf(1, 0, 0), intArrayOf(-1, 0, 0), intArrayOf(0, 1, 0), intArrayOf(0, -1, 0), intArrayOf(0, 0, 1), intArrayOf(0, 0, -1),
	)

	/**
	 * The eye at ([eyeX], [eyeY], [eyeZ]) sees an open face of [ore]: a face towards the eye whose neighbour is
	 * passable, its centre reached by a straight line through passable cells only and at most [reach] long.
	 */
	fun visibleFrom(cells: WarpCells, eyeX: Double, eyeY: Double, eyeZ: Double, ore: Long, reach: Double = Double.MAX_VALUE): Boolean {
		val bx = BlockPos.getX(ore)
		val by = BlockPos.getY(ore)
		val bz = BlockPos.getZ(ore)
		for (face in FACES) {
			val px = bx + 0.5 + face[0] * 0.5
			val py = by + 0.5 + face[1] * 0.5
			val pz = bz + 0.5 + face[2] * 0.5
			// The face must point towards the eye and open onto a passable cell.
			if ((eyeX - px) * face[0] + (eyeY - py) * face[1] + (eyeZ - pz) * face[2] <= 0.0) continue
			if ((eyeX - px) * (eyeX - px) + (eyeY - py) * (eyeY - py) + (eyeZ - pz) * (eyeZ - pz) > reach * reach) continue
			if (!WalkCells.passable(cells.flags(bx + face[0], by + face[1], bz + face[2]))) continue
			if (lineOfSight(cells, eyeX, eyeY, eyeZ, px + face[0] * 0.02, py + face[1] * 0.02, pz + face[2] * 0.02)) return true
		}
		return false
	}

	/** Every cell on the straight line from the eye to the point just in front of a face is passable. */
	private fun lineOfSight(cells: WarpCells, ax: Double, ay: Double, az: Double, bx: Double, by: Double, bz: Double): Boolean {
		val dx = bx - ax
		val dy = by - ay
		val dz = bz - az
		val length = sqrt(dx * dx + dy * dy + dz * dz)
		val steps = (length / RAY_STEP).toInt() + 1
		var lastX = Int.MIN_VALUE
		var lastY = Int.MIN_VALUE
		var lastZ = Int.MIN_VALUE
		for (step in 1..steps) {
			val t = step.toDouble() / steps
			val cx = floor(ax + dx * t).toInt()
			val cy = floor(ay + dy * t).toInt()
			val cz = floor(az + dz * t).toInt()
			if (cx == lastX && cy == lastY && cz == lastZ) continue
			lastX = cx
			lastY = cy
			lastZ = cz
			if (!WalkCells.passable(cells.flags(cx, cy, cz))) return false
		}
		return true
	}

	private const val RAY_STEP = 0.1

	/** Box a player on a cell can reach (eye to block centre within 4.5): ±4 sideways, 3 below to 5 above the cell. */
	const val HORIZONTAL_BOX = 4
	const val BELOW_BOX = 3
	const val ABOVE_BOX = 5

	/** Ore positions in a dense prefix-sum count over their bounding box, plus 4³ buckets to list them. */
	private class OreGrid(ores: LongArray) {
		private val minX: Int
		private val minY: Int
		private val minZ: Int
		private val sizeX: Int
		private val sizeY: Int
		private val sizeZ: Int
		private val sums: IntArray
		private val buckets = Long2ObjectOpenHashMap<LongArrayList>()

		init {
			var x0 = Int.MAX_VALUE
			var y0 = Int.MAX_VALUE
			var z0 = Int.MAX_VALUE
			var x1 = Int.MIN_VALUE
			var y1 = Int.MIN_VALUE
			var z1 = Int.MIN_VALUE
			for (ore in ores) {
				val x = BlockPos.getX(ore)
				val y = BlockPos.getY(ore)
				val z = BlockPos.getZ(ore)
				if (x < x0) x0 = x
				if (y < y0) y0 = y
				if (z < z0) z0 = z
				if (x > x1) x1 = x
				if (y > y1) y1 = y
				if (z > z1) z1 = z
				buckets.computeIfAbsent(bucket(x, y, z)) { LongArrayList() }.add(ore)
			}
			minX = x0
			minY = y0
			minZ = z0
			sizeX = x1 - x0 + 2
			sizeY = y1 - y0 + 2
			sizeZ = z1 - z0 + 2
			sums = IntArray(sizeX * sizeY * sizeZ)
			for (ore in ores) {
				val i = index(BlockPos.getX(ore) - minX + 1, BlockPos.getY(ore) - minY + 1, BlockPos.getZ(ore) - minZ + 1)
				sums[i]++
			}
			for (x in 1 until sizeX) for (y in 1 until sizeY) for (z in 1 until sizeZ) {
				sums[index(x, y, z)] += sums[index(x - 1, y, z)] + sums[index(x, y - 1, z)] + sums[index(x, y, z - 1)] -
					sums[index(x - 1, y - 1, z)] - sums[index(x - 1, y, z - 1)] - sums[index(x, y - 1, z - 1)] + sums[index(x - 1, y - 1, z - 1)]
			}
		}

		private fun index(x: Int, y: Int, z: Int): Int = (x * sizeY + y) * sizeZ + z

		/** Ores in the inclusive box. */
		fun count(x0: Int, y0: Int, z0: Int, x1: Int, y1: Int, z1: Int): Int {
			val ax = (x0 - minX).coerceIn(0, sizeX - 1)
			val ay = (y0 - minY).coerceIn(0, sizeY - 1)
			val az = (z0 - minZ).coerceIn(0, sizeZ - 1)
			val bx = (x1 - minX + 1).coerceIn(0, sizeX - 1)
			val by = (y1 - minY + 1).coerceIn(0, sizeY - 1)
			val bz = (z1 - minZ + 1).coerceIn(0, sizeZ - 1)
			if (bx <= ax || by <= ay || bz <= az) return 0
			return sums[index(bx, by, bz)] - sums[index(ax, by, bz)] - sums[index(bx, ay, bz)] - sums[index(bx, by, az)] +
				sums[index(ax, ay, bz)] + sums[index(ax, by, az)] + sums[index(bx, ay, az)] - sums[index(ax, ay, az)]
		}

		inline fun forEach(x0: Int, y0: Int, z0: Int, x1: Int, y1: Int, z1: Int, action: (Long) -> Unit) {
			for (bx in (x0 shr 2)..(x1 shr 2)) for (by in (y0 shr 2)..(y1 shr 2)) for (bz in (z0 shr 2)..(z1 shr 2)) {
				val list = buckets.get(BlockPos.asLong(bx, by, bz)) ?: continue
				for (i in 0 until list.size) {
					val ore = list.getLong(i)
					val x = BlockPos.getX(ore)
					val y = BlockPos.getY(ore)
					val z = BlockPos.getZ(ore)
					if (x in x0..x1 && y in y0..y1 && z in z0..z1) action(ore)
				}
			}
		}

		private fun bucket(x: Int, y: Int, z: Int): Long = BlockPos.asLong(x shr 2, y shr 2, z shr 2)
	}
}
