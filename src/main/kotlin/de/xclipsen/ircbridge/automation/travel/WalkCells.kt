package de.xclipsen.ircbridge.automation.travel

import de.xclipsen.ircbridge.automation.WarpBlockInfo
import de.xclipsen.ircbridge.automation.WarpBlocks
import de.xclipsen.ircbridge.automation.WarpCells
import net.minecraft.core.BlockPos
import kotlin.math.floor
import kotlin.math.max

/**
 * Where a player can stand and how they get from one standing cell to the next on foot (pure, any thread): the rules of
 * the commission walker's search ([WalkSearch]), smoothing ([WalkPath]) and steering ([WalkFollower]). Blocks come from
 * the shared [WarpCells] classification ([WarpBlocks], the Hideonleaf planner's), so a live level
 * ([de.xclipsen.ircbridge.automation.EtherwarpRays.levelCells]) and a test grid read the same way.
 *
 * A standing cell is the feet cell: feet and head passable, a block below that holds the player ([holds]: collision top
 * 0.5..1, so slabs count, or a low block such as three or four snow layers, top 0.2..0.5), nothing harmful (lava, fire, magma, powder snow, cobwebs, cactus, ...) and no water in the body. Unknown
 * (unloaded) cells never count. Moves go to the eight neighbour columns:
 * - [WALK]: feet at most the step height apart ([WalkPhysics.stepHeight]: vanilla steps up slabs by itself, the Autostep
 *   talisman a full block, with room above the head before the step);
 * - [JUMP]: a higher rise up to [WalkPhysics.jumpReach] (one block with vanilla gravity, none with the Gravity
 *   Talisman's), orthogonal only, with room above the head before the jump;
 * - [DROP]: walking off an edge onto the first floor below in the next column, at most [WalkPhysics.maxDrop] - 1 blocks
 *   lower (2 with vanilla's safe fall distance), orthogonal only, the column free from the head height down;
 * - diagonal steps only on level ground (within vanilla's step) with both cells they cut past standable at the same
 *   height, so the body never clips a corner or drifts over a hole there.
 *
 * The player's attributes come in as [WalkPhysics] (read live by the walker); tests and the body moves use vanilla's.
 */
internal object WalkCells {
	const val NONE = 0
	const val WALK = 1
	const val JUMP = 2
	const val DROP = 3

	/** A low floor ([holds]) is a solid block whose top lies below this; [WarpBlocks] gives it no flag of its own. */
	private const val LOW_FLOOR_TOP = 0.5
	private const val LOW_FLOOR_EXCLUDED =
		WarpBlocks.PASSABLE or WarpBlocks.UNKNOWN or WarpBlocks.HARMFUL or WarpBlocks.WATER or WarpBlocks.TALL

	/** Vanilla step height: feet heights within this count as level for diagonals and straight body lines ([lineClear]). */
	const val STEP_HEIGHT = WalkPhysics.VANILLA_STEP_HEIGHT

	/** Eye height of a standing player. */
	const val EYE_HEIGHT = 1.62

	/** Half the player's width, and the margin the smoothed line keeps beyond it. */
	const val BODY_HALF_WIDTH = 0.3
	const val LINE_MARGIN = 0.08

	val DIRECTIONS_X = intArrayOf(1, -1, 0, 0, 1, 1, -1, -1)
	val DIRECTIONS_Z = intArrayOf(0, 0, 1, -1, 1, -1, 1, -1)

	fun passable(flags: Int): Boolean = flags and (WarpBlocks.PASSABLE or WarpBlocks.UNKNOWN) == WarpBlocks.PASSABLE

	/** Feet and head at (x, y, z) are free, dry and harmless, and the block below holds the player. */
	fun standable(cells: WarpCells, x: Int, y: Int, z: Int): Boolean {
		val feet = cells.flags(x, y, z)
		val head = cells.flags(x, y + 1, z)
		val below = cells.flags(x, y - 1, z)
		if ((feet or head or below) and (WarpBlocks.UNKNOWN or WarpBlocks.HARMFUL) != 0) return false
		if ((feet or head) and WarpBlocks.WATER != 0) return false
		return feet and WarpBlocks.PASSABLE != 0 && head and WarpBlocks.PASSABLE != 0 && holds(cells, x, y - 1, z)
	}

	/**
	 * The block at (x, y, z) holds a player on top: a [WarpBlocks.SUPPORT] block, or a low solid one (collision top above
	 * 0.2 and below 0.5, such as three or four snow layers, all over the Glacite Tunnels) that [WarpBlocks] counts as
	 * neither passable nor support; the feet rest at its top ([feetY]).
	 */
	fun holds(cells: WarpCells, x: Int, y: Int, z: Int): Boolean {
		val info = cells.info(x, y, z)
		return info.flags and WarpBlocks.SUPPORT != 0 || lowFloor(info)
	}

	private fun lowFloor(info: WarpBlockInfo): Boolean =
		info.flags and LOW_FLOOR_EXCLUDED == 0 && info.top > 0.0 && info.top < LOW_FLOOR_TOP

	fun standable(cells: WarpCells, cell: Long): Boolean = standable(cells, BlockPos.getX(cell), BlockPos.getY(cell), BlockPos.getZ(cell))

	/**
	 * Real feet height on standing cell (x, y, z): a bottom slab below gives y - 0.5 ([TravelRays.feetY]), a low
	 * floor ([holds]) its top, so four snow layers give y - 0.625.
	 */
	fun feetY(cells: WarpCells, x: Int, y: Int, z: Int): Double {
		val below = cells.info(x, y - 1, z)
		return if (below.flags and WarpBlocks.SUPPORT == 0 && lowFloor(below)) y - 1 + below.top else TravelRays.feetY(cells, x, y, z)
	}

	fun feetY(cells: WarpCells, cell: Long): Double = feetY(cells, BlockPos.getX(cell), BlockPos.getY(cell), BlockPos.getZ(cell))

	/**
	 * The move from standing cell (x, y, z) towards direction [direction] (index into [DIRECTIONS_X]) for a player with
	 * [physics]: the target cell packed with [BlockPos.asLong] into [out] and its kind returned ([NONE] when there is no
	 * move that way).
	 */
	fun move(cells: WarpCells, x: Int, y: Int, z: Int, direction: Int, out: LongArray, physics: WalkPhysics = WalkPhysics.VANILLA): Int {
		val dx = DIRECTIONS_X[direction]
		val dz = DIRECTIONS_Z[direction]
		val tx = x + dx
		val tz = z + dz
		val feet = feetY(cells, x, y, z)
		if (dx != 0 && dz != 0) {
			if (!standable(cells, tx, y, tz) || !standable(cells, tx, y, z) || !standable(cells, x, y, tz)) return NONE
			if (!level(feet, feetY(cells, tx, y, tz)) || !level(feet, feetY(cells, tx, y, z)) || !level(feet, feetY(cells, x, y, tz))) return NONE
			out[0] = BlockPos.asLong(tx, y, tz)
			return WALK
		}
		if (standable(cells, tx, y, tz)) {
			val rise = feetY(cells, tx, y, tz) - feet
			if (rise > STEP_HEIGHT && (rise > max(physics.stepHeight, physics.jumpReach) || !passable(cells.flags(x, y + 2, z)))) return NONE
			out[0] = BlockPos.asLong(tx, y, tz)
			// A low floor (snow) next to a full block lies deeper than a step: the feet leave the ground there.
			return if (rise > physics.stepHeight) JUMP else if (rise < -STEP_HEIGHT) DROP else WALK
		}
		// One up: jump (or, with the Autostep talisman, step) onto the block in front, with room above the head here.
		if (standable(cells, tx, y + 1, tz)) {
			val rise = feetY(cells, tx, y + 1, tz) - feet
			if (rise > max(physics.stepHeight, physics.jumpReach) || !passable(cells.flags(x, y + 2, z))) return NONE
			out[0] = BlockPos.asLong(tx, y + 1, tz)
			return if (rise > physics.stepHeight) JUMP else WALK
		}
		// Down: the column in front is free at feet and head height and the fall stops on the first support below.
		if (!passable(cells.flags(tx, y, tz)) || !passable(cells.flags(tx, y + 1, tz))) return NONE
		for (drop in 1..physics.maxDrop) {
			val ty = y - drop
			val flags = cells.flags(tx, ty, tz)
			if (passable(flags)) continue
			// The first non-passable block below stops the fall: land on it, or nothing (water, harm, a fence, unknown).
			if (drop == 1) return NONE
			val landing = ty + 1
			if (!standable(cells, tx, landing, tz)) return NONE
			out[0] = BlockPos.asLong(tx, landing, tz)
			return DROP
		}
		return NONE
	}

	private fun level(a: Double, b: Double): Boolean = kotlin.math.abs(a - b) <= STEP_HEIGHT

	/**
	 * Extra cost (blocks) of standing in (x, y, z) beyond the distance: next to a wall (the run scrapes it), next to an
	 * edge (a column without ground within a block below: a corner cut or a push drops the player), next to something
	 * harmful. Keeps paths in the middle of a tunnel.
	 */
	fun penalty(cells: WarpCells, x: Int, y: Int, z: Int): Double {
		var penalty = 0.0
		for (direction in 0 until 4) {
			val nx = x + DIRECTIONS_X[direction]
			val nz = z + DIRECTIONS_Z[direction]
			val feet = cells.flags(nx, y, nz)
			val head = cells.flags(nx, y + 1, nz)
			if ((feet or head or cells.flags(nx, y - 1, nz)) and WarpBlocks.HARMFUL != 0) {
				penalty += HARM_PENALTY
				continue
			}
			if (!passable(feet) || !passable(head)) {
				penalty += WALL_PENALTY
				continue
			}
			if (!passable(cells.flags(nx, y - 1, nz))) continue
			// Open above and below: ground within one more block, else an edge.
			if (passable(cells.flags(nx, y - 2, nz))) penalty += EDGE_PENALTY
		}
		return penalty
	}

	/** Something harmful (lava, fire, …) at or right beside feet cell [cell], diagonals and the floor included: no place to stop. */
	fun nearHarm(cells: WarpCells, cell: Long): Boolean {
		for (dx in -1..1) for (dz in -1..1) for (dy in -1..1) {
			if (cells.flags(BlockPos.getX(cell) + dx, BlockPos.getY(cell) + dy, BlockPos.getZ(cell) + dz) and WarpBlocks.HARMFUL != 0) return true
		}
		return false
	}

	const val WALL_PENALTY = 0.12
	const val EDGE_PENALTY = 0.5
	const val HARM_PENALTY = 3.0

	/**
	 * Whether a body walking the straight line between feet points ([ax], [az]) and ([bx], [bz]) at cell height [y] only
	 * covers standable columns whose feet lie within [STEP_HEIGHT] of [feet]: the 0.6-wide body plus [LINE_MARGIN] is
	 * sampled every [LINE_STEP] blocks.
	 */
	fun lineClear(cells: WarpCells, ax: Double, az: Double, bx: Double, bz: Double, y: Int, feet: Double): Boolean {
		val dx = bx - ax
		val dz = bz - az
		val length = kotlin.math.sqrt(dx * dx + dz * dz)
		val samples = (length / LINE_STEP).toInt() + 1
		val half = BODY_HALF_WIDTH + LINE_MARGIN
		var lastColumn = Long.MIN_VALUE
		for (sample in 0..samples) {
			val t = sample.toDouble() / samples
			val px = ax + dx * t
			val pz = az + dz * t
			for (corner in 0 until 4) {
				val cx = kotlin.math.floor(px + if (corner and 1 == 0) -half else half).toInt()
				val cz = kotlin.math.floor(pz + if (corner and 2 == 0) -half else half).toInt()
				val column = BlockPos.asLong(cx, y, cz)
				if (column == lastColumn) continue
				lastColumn = column
				if (!standable(cells, cx, y, cz) || !level(feet, feetY(cells, cx, y, cz))) return false
			}
		}
		return true
	}

	/**
	 * Whether a body walks the straight line from the feet at ([ax], [feet], [az]) in cell height [y] to ([bx], [bz]) by
	 * itself: like [lineClear], but the feet follow the ground up and down steps within [STEP_HEIGHT] (slabs, snow), with
	 * head room where it rises. Every column under the body (plus [LINE_MARGIN]) must hold it that close to the feet, so
	 * the line never runs over an edge, a jump or something harmful. With [endY] the line must end on that cell height.
	 * [stepUp] is the step height in force (the Autostep talisman walks up a full block); [moving]: the line starts at a
	 * body under way, which may touch a wall there, so its first blocks are checked without the margin.
	 */
	fun lineWalkable(
		cells: WarpCells, ax: Double, az: Double, bx: Double, bz: Double, y: Int, feet: Double,
		endY: Int = Int.MIN_VALUE, stepUp: Double = STEP_HEIGHT, moving: Boolean = false,
	): Boolean {
		val dx = bx - ax
		val dz = bz - az
		val length = kotlin.math.sqrt(dx * dx + dz * dz)
		val samples = (length / LINE_STEP).toInt() + 1
		var level = feet
		var cellY = y
		var lastMin = Long.MIN_VALUE
		var lastMax = Long.MIN_VALUE
		for (sample in 0..samples) {
			val t = sample.toDouble() / samples
			val px = ax + dx * t
			val pz = az + dz * t
			val half = if (moving && length * t < MOVING_START) MOVING_HALF_WIDTH else BODY_HALF_WIDTH + LINE_MARGIN
			val minX = kotlin.math.floor(px - half).toInt()
			val maxX = kotlin.math.floor(px + half).toInt()
			val minZ = kotlin.math.floor(pz - half).toInt()
			val maxZ = kotlin.math.floor(pz + half).toInt()
			val min = BlockPos.asLong(minX, 0, minZ)
			val max = BlockPos.asLong(maxX, 0, maxZ)
			if (min == lastMin && max == lastMax) continue
			lastMin = min
			lastMax = max
			var top = Double.NEGATIVE_INFINITY
			var topY = cellY
			for (x in minX..maxX) for (z in minZ..maxZ) {
				val columnY = levelFloor(cells, x, z, cellY, level, stepUp) ?: return false
				val floor = feetY(cells, x, columnY, z)
				if (floor > top) {
					top = floor
					topY = columnY
				}
			}
			// The body rests on the highest floor under it: its head needs room over the lower columns too.
			val head = kotlin.math.floor(top + BODY_HEIGHT).toInt()
			for (x in minX..maxX) for (z in minZ..maxZ) for (y in topY + 1..head) if (!passable(cells.flags(x, y, z))) return false
			level = top
			cellY = topY
		}
		return endY == Int.MIN_VALUE || levelFloor(cells, kotlin.math.floor(bx).toInt(), kotlin.math.floor(bz).toInt(), cellY, level, stepUp) == endY
	}

	/** The standing cell height of column ([x], [z]) at most [stepUp] above and [STEP_HEIGHT] below [feet], nearest [y]; null without one. */
	private fun levelFloor(cells: WarpCells, x: Int, z: Int, y: Int, feet: Double, stepUp: Double): Int? {
		for (offset in LEVEL_OFFSETS) {
			if (standable(cells, x, y + offset, z) && feetY(cells, x, y + offset, z) - feet in -STEP_HEIGHT..stepUp) return y + offset
		}
		return null
	}

	/**
	 * The standing cell under the feet at ([x], [y], [z]); hanging over an edge, the standable column the body overlaps
	 * that carries it (its floor at the feet, not a lower one beside it), nearest the feet. Null in the air or on nothing
	 * standable.
	 */
	fun standingCell(cells: WarpCells, x: Double, y: Double, z: Double): Long? {
		val feet = TravelRays.feetCell(cells, x, y, z)
		if (standable(cells, feet)) return feet
		val cellY = BlockPos.getY(feet)
		var best: Long? = null
		var bestDistance = Double.MAX_VALUE
		for (cx in kotlin.math.floor(x - BODY_HALF_WIDTH).toInt()..kotlin.math.floor(x + BODY_HALF_WIDTH).toInt()) {
			for (cz in kotlin.math.floor(z - BODY_HALF_WIDTH).toInt()..kotlin.math.floor(z + BODY_HALF_WIDTH).toInt()) {
				for (cy in cellY - 1..cellY) {
					if (!standable(cells, cx, cy, cz)) continue
					val carries = kotlin.math.abs(feetY(cells, cx, cy, cz) - y) < CARRIES
					val distance = (cx + 0.5 - x) * (cx + 0.5 - x) + (cz + 0.5 - z) * (cz + 0.5 - z) + if (carries) 0.0 else NOT_CARRYING
					if (distance < bestDistance) {
						bestDistance = distance
						best = BlockPos.asLong(cx, cy, cz)
					}
				}
			}
		}
		return best
	}

	/** A line of a moving body ([lineWalkable]) is checked this narrow over its first [MOVING_START] blocks. */
	private const val MOVING_HALF_WIDTH = 0.25
	private const val MOVING_START = 0.6

	/** A floor this close to the feet carries them; any that does beats one that does not ([standingCell]). */
	private const val CARRIES = 0.1
	private const val NOT_CARRYING = 100.0

	private val LEVEL_OFFSETS = intArrayOf(0, 1, -1)
	/** The standing body's height, a hair less so a touching ceiling leaves room. */
	private const val BODY_HEIGHT = 1.799

	const val LINE_STEP = 0.2
}
