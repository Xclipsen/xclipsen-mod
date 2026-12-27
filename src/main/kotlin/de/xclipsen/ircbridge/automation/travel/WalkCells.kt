package de.xclipsen.ircbridge.automation.travel

import de.xclipsen.ircbridge.automation.WarpBlockInfo
import de.xclipsen.ircbridge.automation.WarpBlocks
import de.xclipsen.ircbridge.automation.WarpCells
import it.unimi.dsi.fastutil.doubles.DoubleArrayList
import net.minecraft.core.BlockPos
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

/**
 * Where a player can stand and how they get from one standing cell to the next on foot (pure, any thread): the rules of
 * the commission walker's search ([WalkSearch]), smoothing ([WalkPath]) and steering ([WalkFollower]). Blocks come from
 * the shared [WarpCells] classification ([WarpBlocks], the Hideonleaf planner's), so a live level
 * ([de.xclipsen.ircbridge.automation.EtherwarpRays.levelCells]) and a test grid read the same way.
 *
 * A standing cell is the feet cell: feet and head passable, a block below that holds the player ([holds]: collision top
 * 0.5..1, so slabs count, or a low block such as three or four snow layers, top 0.2..0.5), nothing harmful (lava, fire, magma, powder snow, cobwebs, cactus, ...) and no water in the body. Unknown
 * (unloaded) cells never count. Moves go to the eight neighbour columns:
 * - [WALK]: the body walks there by itself: up as long as no single rise on the way is higher than the step height
 *   ([WalkPhysics.stepHeight]: vanilla 0.6, a full block with the Autostep talisman), with room above the head. A stair
 *   entered from its low side is two rises of half a block, from any other side one of a whole block ([floorUnder]).
 *   Down as deep as one block ([SLOPE_STEP]): stairs and slopes are run down;
 * - [JUMP]: a rise the body does not step up, at most [WalkPhysics.jumpReach] (one block with vanilla gravity, none with
 *   the Gravity Talisman's), orthogonal only, with room above the head before the jump;
 * - [DROP]: off an edge onto the first floor below in the next column, deeper than a slope's step and at most
 *   [WalkPhysics.maxDrop] blocks lower, orthogonal only, the column free from the head height down. Deeper than
 *   [WalkPhysics.SHORT_DROP] only where a miss does no harm either ([missHarmless]);
 * - diagonal steps only on level ground (within vanilla's step) with both cells they cut past standable at the same
 *   height, so the body never clips a corner or drifts over a hole there;
 * - [CORNER], where none of these leads there ([corner]): over the corner at which two floors touch, holes beside it,
 *   and straight over the [gap] between two narrow floors ([crosses]).
 *
 * The player's attributes come in as [WalkPhysics] (read live by the walker); tests and the body moves use vanilla's.
 */
internal object WalkCells {
	const val NONE = 0
	const val WALK = 1
	const val JUMP = 2
	const val DROP = 3
	/** Beside [LiquidCells.SWIM]. */
	const val CORNER = 7

	/** A low floor ([holds]) is a solid block whose top lies below this; [WarpBlocks] gives it no flag of its own. */
	private const val LOW_FLOOR_TOP = 0.5
	private const val LOW_FLOOR_EXCLUDED =
		WarpBlocks.PASSABLE or WarpBlocks.UNKNOWN or WarpBlocks.HARMFUL or WarpBlocks.WATER or WarpBlocks.TALL

	/** Vanilla step height: feet heights within this count as level for diagonals and straight body lines ([lineClear]). */
	const val STEP_HEIGHT = WalkPhysics.VANILLA_STEP_HEIGHT

	/** A floor up to this much lower is the next step of a slope, run down without a stop; a deeper one is a [DROP]. */
	const val SLOPE_STEP = 1.0

	/** Eye height of a standing player. */
	const val EYE_HEIGHT = 1.62

	/** Half the player's width, and the margin the smoothed line keeps beyond it. */
	const val BODY_HALF_WIDTH = 0.3
	const val LINE_MARGIN = 0.08

	val DIRECTIONS_X = intArrayOf(1, -1, 0, 0, 1, 1, -1, -1)
	val DIRECTIONS_Z = intArrayOf(0, 0, 1, -1, 1, -1, 1, -1)

	fun passable(flags: Int): Boolean = flags and (WarpBlocks.PASSABLE or WarpBlocks.UNKNOWN) == WarpBlocks.PASSABLE

	/** The cell above a head that goes up to [height] there is free that far: under a top slab its lower half. */
	private fun room(cells: WarpCells, x: Int, y: Int, z: Int, height: Double): Boolean {
		val info = cells.info(x, y, z)
		return passable(info.flags) || info.flags and (WarpBlocks.UNKNOWN or WarpBlocks.HARMFUL) == 0 && height <= y + info.bottom
	}

	/** Feet and head at (x, y, z) are free, dry and harmless, and the block below or a lily pad holds the player. */
	fun standable(cells: WarpCells, x: Int, y: Int, z: Int): Boolean {
		val feet = cells.flags(x, y, z)
		val head = cells.flags(x, y + 1, z)
		val below = cells.flags(x, y - 1, z)
		if ((feet or head or below) and (WarpBlocks.UNKNOWN or WarpBlocks.HARMFUL) != 0) return false
		if ((feet or head) and WarpBlocks.WATER != 0) return false
		if (feet and WarpBlocks.PASSABLE == 0 || head and WarpBlocks.PASSABLE == 0) return false
		return holds(cells, x, y - 1, z) || feet and WarpBlocks.SWIM_LID != 0 && below and WarpBlocks.WATER != 0
	}

	/** The height of feet that stand in cell (x, y, z) ([feetY]), NaN where they cannot ([standable]). */
	fun standing(cells: WarpCells, x: Int, y: Int, z: Int): Double = if (standable(cells, x, y, z)) feetY(cells, x, y, z) else Double.NaN

	/** Cells that remember [standing], for lines looked at again and again ([lineWalkable]). */
	interface Remembered : WarpCells {
		fun standing(x: Int, y: Int, z: Int): Double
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

	/** The floor of standing cell [cell] is a stair. */
	fun stair(cells: WarpCells, cell: Long): Boolean = cells.info(BlockPos.getX(cell), BlockPos.getY(cell) - 1, BlockPos.getZ(cell)).stepped

	fun feetY(cells: WarpCells, cell: Long): Double = feetY(cells, BlockPos.getX(cell), BlockPos.getY(cell), BlockPos.getZ(cell))

	/**
	 * Floor height of standing cell (x, y, z) under a body whose middle is at ([px], [pz]): [feetY], but on a stair only as
	 * high as the part of it the body stands over (or is nearest to).
	 */
	private fun floorUnder(cells: WarpCells, x: Int, y: Int, z: Int, px: Double, pz: Double, middle: Double = feetY(cells, x, y, z)): Double {
		val below = cells.info(x, y - 1, z)
		if (!below.stepped) return middle
		return y - 1 + below.topUnder(
			(px - BODY_HALF_WIDTH - x).coerceAtMost(1.0 - TOUCH), (pz - BODY_HALF_WIDTH - z).coerceAtMost(1.0 - TOUCH),
			(px + BODY_HALF_WIDTH - x).coerceAtLeast(TOUCH), (pz + BODY_HALF_WIDTH - z).coerceAtLeast(TOUCH),
		)
	}

	/**
	 * How far (blocks) the middle of a body has nothing under it on the straight way from standing cell (x, [y], z) to the one at
	 * (x + [dx], [y], z + [dz]) beside it: more than 0 where both floors are narrow ([WarpBlockInfo.narrow]) and end more than the
	 * body's width from each other, as two cocoa pods that face each other do.
	 */
	private fun gap(cells: WarpCells, x: Int, y: Int, z: Int, dx: Int, dz: Int): Double {
		val from = cells.info(x, y - 1, z)
		if (!from.narrow) return 0.0
		val to = cells.info(x + dx, y - 1, z + dz)
		return if (to.narrow) 1.0 - reach(from, dx, dz) - reach(to, -dx, -dz) - 2.0 * BODY_HALF_WIDTH else 0.0
	}

	/** How far (blocks) a narrow floor goes from the middle of its cell towards ([dx], [dz]), as wide as the body on it. */
	private fun reach(info: WarpBlockInfo, dx: Int, dz: Int): Double {
		var reach = -0.5
		val boxes = info.boxes
		for (at in boxes.indices step 6) {
			val across = if (dx != 0) 2 else 0
			if (boxes[at + across] >= 0.5 + BODY_HALF_WIDTH || boxes[at + across + 3] <= 0.5 - BODY_HALF_WIDTH) continue
			reach = max(
				reach,
				when {
					dx > 0 -> boxes[at + 3] - 0.5
					dx < 0 -> 0.5 - boxes[at]
					dz > 0 -> boxes[at + 5] - 0.5
					else -> 0.5 - boxes[at + 2]
				},
			)
		}
		return reach
	}

	/**
	 * A step over a [gap] between two narrow floors: the body falls for one tick at most and steps up onto the next one where a
	 * tick of its run is as long as the gap ([WalkSteering] sees that it is), and a slip into it does no harm.
	 */
	private fun crosses(cells: WarpCells, x: Int, y: Int, z: Int, dx: Int, dz: Int, gap: Double, physics: WalkPhysics): Boolean =
		gap <= physics.runSpeed && harmlessBelow(cells, x, y, z, physics) && harmlessBelow(cells, x + dx, y, z + dz, physics)

	/**
	 * The highest single rise of a body that walks straight from the middle of standing cell (x, [y], z) to the middle of the
	 * one at (x + [dx], [ty], z + [dz]) beside it: half a block onto a stair from its low side.
	 */
	private fun riser(cells: WarpCells, x: Int, y: Int, z: Int, dx: Int, dz: Int, ty: Int): Double {
		var highest = 0.0
		var level = feetY(cells, x, y, z)
		for (sample in 1..RISER_SAMPLES) {
			val along = sample.toDouble() / RISER_SAMPLES
			val px = x + 0.5 + dx * along
			val pz = z + 0.5 + dz * along
			var floor = Double.NEGATIVE_INFINITY
			if (along < 0.5 + BODY_HALF_WIDTH) floor = floorUnder(cells, x, y, z, px, pz)
			if (along > 0.5 - BODY_HALF_WIDTH) floor = max(floor, floorUnder(cells, x + dx, ty, z + dz, px, pz))
			highest = max(highest, floor - level)
			level = floor
		}
		return highest
	}

	/**
	 * The kind of the step up from standing cell (x, y, z) onto the one at height [ty] beside it, [rise] blocks higher: walked
	 * where every single rise on it is within the step height, else jumped, or neither.
	 */
	private fun stepUp(cells: WarpCells, x: Int, y: Int, z: Int, dx: Int, dz: Int, ty: Int, rise: Double, physics: WalkPhysics): Int {
		if (!room(cells, x, y + 2, z, feetY(cells, x, y, z) + rise + BODY_HEIGHT)) return NONE
		if (rise <= physics.stepHeight + EPSILON) return WALK
		val stairs = cells.info(x + dx, ty - 1, z + dz).stepped || cells.info(x, y - 1, z).stepped
		if (stairs && riser(cells, x, y, z, dx, dz, ty) <= physics.stepHeight + EPSILON) return WALK
		return if (rise <= physics.jumpReach && passable(cells.flags(x, y + 2, z))) JUMP else NONE
	}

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
			if (gap(cells, x, y, z, dx, 0) > 0.0 || gap(cells, x, y, z, 0, dz) > 0.0 || gap(cells, tx, y, z, 0, dz) > 0.0 || gap(cells, x, y, tz, dx, 0) > 0.0) return NONE
			out[0] = BlockPos.asLong(tx, y, tz)
			return WALK
		}
		if (standable(cells, tx, y, tz)) {
			val rise = feetY(cells, tx, y, tz) - feet
			val gap = gap(cells, x, y, z, dx, dz)
			val kind = when {
				rise > STEP_HEIGHT + EPSILON -> stepUp(cells, x, y, z, dx, dz, y, rise, physics)
				rise < -SLOPE_STEP - EPSILON -> DROP
				gap > 0.0 -> if (crosses(cells, x, y, z, dx, dz, gap, physics)) CORNER else NONE
				else -> WALK
			}
			if (kind != NONE) out[0] = BlockPos.asLong(tx, y, tz)
			return kind
		}
		// One up onto the block in front, with room above the head here.
		if (standable(cells, tx, y + 1, tz)) {
			val kind = stepUp(cells, x, y, z, dx, dz, y + 1, feetY(cells, tx, y + 1, tz) - feet, physics)
			if (kind != NONE) out[0] = BlockPos.asLong(tx, y + 1, tz)
			return kind
		}
		// Down: the column in front is free at feet and head height and the fall stops on the first support below. Nothing falls through water there, however thin.
		val beside = cells.flags(tx, y, tz)
		if (!passable(beside) || beside and WarpBlocks.WATER != 0 || !room(cells, tx, y + 1, tz, feet + BODY_HEIGHT)) return NONE
		var vines = beside and WarpBlocks.CLIMB
		for (drop in 1..physics.maxDrop + 1) {
			val ty = y - drop
			val flags = cells.flags(tx, ty, tz)
			if (passable(flags) && flags and WarpBlocks.WATER == 0) {
				vines = vines or (flags and WarpBlocks.CLIMB)
				continue
			}
			// The first non-passable block below stops the fall: land on it, or nothing (water, harm, a fence, unknown).
			if (drop == 1) return NONE
			val landing = ty + 1
			if (!standable(cells, tx, landing, tz)) return NONE
			val falls = feet - feetY(cells, tx, landing, tz) > SLOPE_STEP + EPSILON
			// Vines hold a falling body.
			if (falls && (vines != 0 || !wholeFloor(cells, tx, ty, tz))) return NONE
			if (y - landing > WalkPhysics.SHORT_DROP && !missHarmless(cells, tx, y, tz, dx, dz, physics.maxDrop)) return NONE
			out[0] = BlockPos.asLong(tx, landing, tz)
			return if (falls) DROP else WALK
		}
		return NONE
	}

	/**
	 * The diagonal step from standing cell (x, y, z) in [direction] (4..7) that [move] does not know: over the corner where its
	 * floor touches the next one, level, or a step up or down. The body, 0.6 wide, has one of the two under it all the way as
	 * long as it crosses within 0.4 blocks of the corner. Up more than the step height it jumps ([JUMP]). Only where
	 * two steps do not lead around it, and where a slip does no harm.
	 */
	fun corner(cells: WarpCells, x: Int, y: Int, z: Int, direction: Int, out: LongArray, physics: WalkPhysics): Int {
		val tx = x + DIRECTIONS_X[direction]
		val tz = z + DIRECTIONS_Z[direction]
		val ty = (y + 1 downTo y - 1).firstOrNull { standable(cells, tx, it, tz) } ?: return NONE
		if (!standable(cells, x, y, z)) return NONE
		val rise = feetY(cells, tx, ty, tz) - feetY(cells, x, y, z)
		if (rise > physics.jumpReach && rise > physics.stepHeight + EPSILON || rise < -SLOPE_STEP - EPSILON) return NONE
		// Room above the head where the body rises, and where it comes in over the lower floor.
		if (ty > y && !passable(cells.flags(x, y + 2, z)) || ty < y && !passable(cells.flags(tx, y + 1, tz))) return NONE
		if (!besideCorner(cells, tx, z, y, ty, physics) || !besideCorner(cells, x, tz, y, ty, physics)) return NONE
		val target = BlockPos.asLong(tx, ty, tz)
		val alongX = if (DIRECTIONS_X[direction] > 0) 0 else 1
		val alongZ = if (DIRECTIONS_Z[direction] > 0) 2 else 3
		if (leads(cells, x, y, z, alongX, alongZ, target, out, physics) || leads(cells, x, y, z, alongZ, alongX, target, out, physics)) return NONE
		out[0] = target
		return if (rise > physics.stepHeight + EPSILON) JUMP else CORNER
	}

	/** Two steps, in direction [first] and then in [second], lead from standing cell (x, y, z) to [target]. */
	private fun leads(cells: WarpCells, x: Int, y: Int, z: Int, first: Int, second: Int, target: Long, out: LongArray, physics: WalkPhysics): Boolean {
		if (move(cells, x, y, z, first, out, physics) == NONE) return false
		val beside = out[0]
		return move(cells, BlockPos.getX(beside), BlockPos.getY(beside), BlockPos.getZ(beside), second, out, physics) != NONE && out[0] == target
	}

	/** Column ([x], [z]) beside a [corner] between feet cells at heights [a] and [b] leaves the body room, and a slip into it does no harm. */
	private fun besideCorner(cells: WarpCells, x: Int, z: Int, a: Int, b: Int, physics: WalkPhysics): Boolean {
		val high = maxOf(a, b)
		return passable(cells.flags(x, high, z)) && passable(cells.flags(x, high + 1, z)) && harmlessBelow(cells, x, high, z, physics)
	}

	/** A body that slips off its floor beside or past the narrow blocks of column ([x], [z]) lands dry and unharmed, no deeper than a safe fall from [y]. */
	private fun harmlessBelow(cells: WarpCells, x: Int, y: Int, z: Int, physics: WalkPhysics): Boolean {
		val deepest = y - physics.freeFall.toInt().coerceAtLeast(1)
		var at = y
		while (at > deepest && cells.info(x, at - 1, z).let { passable(it.flags) || it.narrow }) at--
		return (at..y + 1).none { cells.flags(x, it, z) and (WarpBlocks.HARMFUL or WarpBlocks.WATER) != 0 } && holds(cells, x, at - 1, z)
	}

	/** The block at (x, y, z) holds a body all over the cell: no ladder, sign or pole that a deep fall would miss. */
	private fun wholeFloor(cells: WarpCells, x: Int, y: Int, z: Int): Boolean =
		cells.info(x, y, z).topUnder(FLOOR_MARGIN, FLOOR_MARGIN, 1.0 - FLOOR_MARGIN, 1.0 - FLOOR_MARGIN, whole = true) > 0.0

	/**
	 * A fall off an edge at height [y] towards ([dx], [dz]) that comes down up to [MISS_AHEAD] blocks further than column
	 * ([x], [z]), or one beside it, ends on ground too: no lava, fire, cobweb, cactus or unloaded block on the way down
	 * or under it, and nothing deeper than [maxDrop]. What a wall as high as the feet hides is out of reach.
	 */
	fun missHarmless(cells: WarpCells, x: Int, y: Int, z: Int, dx: Int, dz: Int, maxDrop: Int): Boolean {
		for (side in -1..1) for (ahead in 0..MISS_AHEAD) {
			if (side == 0 && ahead == 0) continue
			val cx = x + dx * ahead + dz * side
			val cz = z + dz * ahead + dx * side
			var at = y
			// Water breaks the fall: wet feet, no harm.
			while (at >= y - maxDrop - 1 && cells.flagsBeside(cx, at, cz).let { passable(it) && it and WarpBlocks.WATER == 0 }) at--
			if (at < y - maxDrop - 1 || cells.flagsBeside(cx, at, cz) and (WarpBlocks.HARMFUL or WarpBlocks.UNKNOWN) != 0) return false
			if (at >= y) break
		}
		return true
	}

	private fun level(a: Double, b: Double): Boolean = kotlin.math.abs(a - b) <= STEP_HEIGHT

	/**
	 * Extra cost (blocks) of standing in (x, y, z) beyond the distance: next to a wall (the run scrapes it), next to an
	 * edge (a column without ground within a block below, or a [gap]: a corner cut drops the player), next to something harmful
	 * (once per cell, however many sides; twice where a wall across from it leaves no room to keep away). Keeps paths in the
	 * middle of a tunnel. A body that [swims] falls off no edge.
	 */
	fun penalty(cells: WarpCells, x: Int, y: Int, z: Int, swims: Boolean = false, floor: WarpBlockInfo = cells.info(x, y - 1, z)): Double {
		var penalty = 0.0
		var harm = 0
		var opposite = 0
		val narrow = !swims && floor.narrow
		for (direction in 0 until 4) {
			val nx = x + DIRECTIONS_X[direction]
			val nz = z + DIRECTIONS_Z[direction]
			val feet = cells.flags(nx, y, nz)
			val head = cells.flags(nx, y + 1, nz)
			if ((feet or head or cells.flags(nx, y - 1, nz)) and WarpBlocks.HARMFUL != 0) {
				harm = harm or (1 shl direction)
				continue
			}
			if (!passable(feet) || !passable(head)) {
				opposite = opposite or (1 shl (direction xor 1))
				penalty += WALL_PENALTY
				continue
			}
			if (narrow && gap(cells, x, y, z, DIRECTIONS_X[direction], DIRECTIONS_Z[direction]) > 0.0) penalty += EDGE_PENALTY
			if (swims || !passable(cells.flags(nx, y - 1, nz))) continue
			// Open above and below: ground within one more block, else an edge.
			if (passable(cells.flags(nx, y - 2, nz))) penalty += EDGE_PENALTY
		}
		return if (harm == 0) penalty else if (harm and opposite == 0) penalty + HARM_PENALTY else penalty + 2 * HARM_PENALTY
	}

	/** What a way costs more (blocks) for each cell like (x, y, z) on it: its [penalty], and the time a slow floor takes ([WalkMotion.slowness]). */
	fun extra(cells: WarpCells, x: Int, y: Int, z: Int, swims: Boolean = false): Double {
		val floor = cells.info(x, y - 1, z)
		return penalty(cells, x, y, z, swims, floor) + slowness(cells, x, y, z, floor)
	}

	/** [WalkMotion.slowness] in the middle of standing cell (x, y, z); none in water, which has its own price ([WaterWay]). */
	fun slowness(cells: WarpCells, x: Int, y: Int, z: Int, floor: WarpBlockInfo = cells.info(x, y - 1, z)): Double =
		if (WalkMotion.isQuick(floor) || cells.flags(x, y, z) and WarpBlocks.WATER != 0) 0.0 else WalkMotion.slowness(cells, x, feetY(cells, x, y, z), z)

	fun slowness(cells: WarpCells, cell: Long): Double = slowness(cells, BlockPos.getX(cell), BlockPos.getY(cell), BlockPos.getZ(cell))

	/** Something harmful (lava, fire, …) at or right beside feet cell [cell], diagonals and the floor included: no place to stop. */
	fun nearHarm(cells: WarpCells, cell: Long): Boolean {
		for (dx in -1..1) for (dz in -1..1) for (dy in -1..1) {
			if (cells.flags(BlockPos.getX(cell) + dx, BlockPos.getY(cell) + dy, BlockPos.getZ(cell) + dz) and WarpBlocks.HARMFUL != 0) return true
		}
		return false
	}

	const val WALL_PENALTY = 0.12
	const val EDGE_PENALTY = 0.5
	/** Enough to walk along the other side of a path. With more a way over a rim looks longer than a detour or the world that is not loaded. */
	const val HARM_PENALTY = 1.5

	/**
	 * Whether a body walking the straight line between feet points ([ax], [az]) and ([bx], [bz]) at cell height [y] only
	 * covers standable columns whose feet lie within [STEP_HEIGHT] of [feet]: the 0.6-wide body plus [LINE_MARGIN] is
	 * sampled every [LINE_STEP] blocks.
	 */
	fun lineClear(cells: WarpCells, ax: Double, az: Double, bx: Double, bz: Double, y: Int, feet: Double): Boolean =
		lineOver(ax, az, bx, bz) { x, z -> standable(cells, x, y, z) && level(feet, feetY(cells, x, y, z)) }

	/** [covers] holds for every column a body walking the straight line between ([ax], [az]) and ([bx], [bz]) covers, [LINE_MARGIN] included. */
	inline fun lineOver(ax: Double, az: Double, bx: Double, bz: Double, covers: (x: Int, z: Int) -> Boolean): Boolean {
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
				val cx = floor(px + if (corner and 1 == 0) -half else half).toInt()
				val cz = floor(pz + if (corner and 2 == 0) -half else half).toInt()
				val column = BlockPos.asLong(cx, 0, cz)
				if (column == lastColumn) continue
				lastColumn = column
				if (!covers(cx, cz)) return false
			}
		}
		return true
	}

	/**
	 * Whether a body walks the straight line from the feet at ([ax], [feet], [az]) in cell height [y] to ([bx], [bz]) by
	 * itself: like [lineClear], but the feet follow the ground up steps within [stepUp] (slabs, snow, stairs from their low
	 * side; the Autostep talisman's full blocks) with head room where it rises, and down steps within [stepDown]
	 * ([SLOPE_STEP] runs down stairs and slopes). Every column under the body (plus [LINE_MARGIN]) must hold it that close to
	 * the feet, and a floor deeper than a step beside it only for as long as the body crosses its edge ([EDGE_CROSSING]): the
	 * line never runs along an edge, over a jump or something harmful. With [endY] it must end on that cell height.
	 * [moving]: the line starts at a body under way, which may touch a wall there, so its first blocks are checked without the
	 * margin. [ground] gets the feet height at even distances, both ends included. Over a gap between narrow floors
	 * ([WarpBlockInfo.narrow]) it leads where the body has nothing under it for at most [leap] blocks. With slow floors
	 * ([WalkMotion.slowness]) it takes no longer than [most] blocks of other ground.
	 */
	fun lineWalkable(
		cells: WarpCells, ax: Double, az: Double, bx: Double, bz: Double, y: Int, feet: Double,
		endY: Int = Int.MIN_VALUE, stepUp: Double = STEP_HEIGHT, moving: Boolean = false, stepDown: Double = STEP_HEIGHT,
		ground: DoubleArrayList? = null, climb: Double = Double.MAX_VALUE, leap: Double = 0.0, most: Double = Double.MAX_VALUE,
	): Boolean {
		val dx = bx - ax
		val dz = bz - az
		val length = kotlin.math.sqrt(dx * dx + dz * dz)
		val ux = if (length > 0.0) dx / length else 0.0
		val uz = if (length > 0.0) dz / length else 0.0
		val samples = (length / LINE_STEP).toInt() + 1
		var level = feet
		var cellY = y
		var lastMin = Long.MIN_VALUE
		var lastMax = Long.MIN_VALUE
		// Stairs under the body: how high they hold it changes within a cell.
		var parts = false
		// Narrow floors under it, and up to where on the line (blocks) floors carry it.
		var narrow = false
		var carried = Double.NEGATIVE_INFINITY
		var edge = false
		var beside = 0.0
		var climbed = 0.0
		// Floors under it that may slow it, and what it takes with them.
		var slow = false
		var taken = length
		for (sample in 0..samples) {
			val t = sample.toDouble() / samples
			val px = ax + dx * t
			val pz = az + dz * t
			val half = if (moving && length * t < MOVING_START) MOVING_HALF_WIDTH else BODY_HALF_WIDTH + LINE_MARGIN
			val minX = floor(px - half).toInt()
			val maxX = floor(px + half).toInt()
			val minZ = floor(pz - half).toInt()
			val maxZ = floor(pz + half).toInt()
			val min = BlockPos.asLong(minX, 0, minZ)
			val max = BlockPos.asLong(maxX, 0, maxZ)
			// The same columns hold the body as high as before, except on stairs.
			if (parts || min != lastMin || max != lastMax) {
				lastMin = min
				lastMax = max
				parts = false
				narrow = false
				slow = false
				var top = Double.NEGATIVE_INFINITY
				var low = Double.POSITIVE_INFINITY
				var topY = cellY
				for (x in minX..maxX) for (z in minZ..maxZ) {
					var columnY = NO_FLOOR
					var floor = 0.0
					levelFloor(cells, x, z, cellY, level, stepUp, stepDown, px, pz) { found, height ->
						columnY = found
						floor = height
					}
					if (columnY == NO_FLOOR) return false
					val below = cells.info(x, columnY - 1, z)
					if (below.stepped) parts = true
					if (below.narrow) narrow = true
					if (!WalkMotion.isQuick(below)) slow = true
					if (floor > top) {
						top = floor
						topY = columnY
					}
					if (floor < low) low = floor
				}
				// The body rests on the highest floor under it: its head needs room over the lower columns too.
				val head = floor(top + BODY_HEIGHT).toInt()
				for (x in minX..maxX) for (z in minZ..maxZ) for (y in topY + 1..head) if (!room(cells, x, y, z, top + BODY_HEIGHT)) return false
				if (low >= top - STEP_HEIGHT || top < level - STEP_HEIGHT) beside = 0.0
				edge = low < top - STEP_HEIGHT
				if (top > level) climbed += top - level
				if (climbed > climb) return false
				level = top
				cellY = topY
			}
			val way = length * t
			if (!narrow) carried = way
			while (carried < way) {
				val start = carried == Double.NEGATIVE_INFINITY
				val first = if (start) -leap else carried
				val last = if (start) 0.0 else max(carried + leap + LEAP_MARGIN, way)
				val further = carriedTo(cells, ax, az, ux, uz, first, last, carried, cellY, level, stepUp, stepDown)
				if (further <= carried) return false
				carried = further
			}
			if (edge) {
				beside += length / samples
				if (beside > EDGE_CROSSING) return false
			}
			if (slow && sample > 0 && most < Double.MAX_VALUE) {
				taken += length / samples * WalkMotion.slowness(cells, floor(px).toInt(), level, floor(pz).toInt())
				if (taken > most) return false
			}
			ground?.add(level)
		}
		if (endY == Int.MIN_VALUE) return true
		levelFloor(cells, floor(bx).toInt(), floor(bz).toInt(), cellY, level, stepUp, stepDown, bx, bz) { found, _ -> return found == endY }
		return false
	}

	/**
	 * Up to where (blocks) on the line from ([ax], [az]) towards ([ux], [uz]) the floors within a step of [feet] carry a body that
	 * comes over them between [first] and [last]; [carried] where none does so any further.
	 */
	private fun carriedTo(
		cells: WarpCells, ax: Double, az: Double, ux: Double, uz: Double, first: Double, last: Double, carried: Double,
		y: Int, feet: Double, stepUp: Double, stepDown: Double,
	): Double {
		var end = carried
		val minX = floor(ax + min(ux * first, ux * last) - BODY_HALF_WIDTH).toInt()
		val maxX = floor(ax + max(ux * first, ux * last) + BODY_HALF_WIDTH).toInt()
		val minZ = floor(az + min(uz * first, uz * last) - BODY_HALF_WIDTH).toInt()
		val maxZ = floor(az + max(uz * first, uz * last) + BODY_HALF_WIDTH).toInt()
		for (x in minX..maxX) for (z in minZ..maxZ) for (columnY in y - 1..y + 2) {
			val boxes = cells.info(x, columnY - 1, z).boxes
			for (at in boxes.indices step 6) {
				val west = x + boxes[at] - BODY_HALF_WIDTH
				val east = x + boxes[at + 3] + BODY_HALF_WIDTH
				val north = z + boxes[at + 2] - BODY_HALF_WIDTH
				val south = z + boxes[at + 5] + BODY_HALF_WIDTH
				val to = min(leaves(ax, ux, west, east), leaves(az, uz, north, south))
				if (to <= end) continue
				val from = -min(leaves(ax, -ux, west, east), leaves(az, -uz, north, south))
				if (from > last || from >= to) continue
				val over = max(from, first)
				if (!levelAt(cells, x, z, columnY, feet, stepUp, stepDown, ax + ux * over, az + uz * over).isNaN()) end = to
			}
		}
		return end
	}

	/** How far (blocks) from [at] a line that goes [by] along one axis for each block leaves [low]..[high] on it. */
	private fun leaves(at: Double, by: Double, low: Double, high: Double): Double = when {
		by > 0.0 -> (high - at) / by
		by < 0.0 -> (low - at) / by
		at > low && at < high -> Double.POSITIVE_INFINITY
		else -> Double.NEGATIVE_INFINITY
	}

	/**
	 * The standing cell height of column ([x], [z]) whose floor under a body in the middle of ([px], [pz]) lies at most
	 * [stepUp] above and [stepDown] below [feet], near [y], if there is one: [found] gets it and the height of that floor.
	 */
	private inline fun levelFloor(
		cells: WarpCells, x: Int, z: Int, y: Int, feet: Double, stepUp: Double, stepDown: Double, px: Double, pz: Double, found: (Int, Double) -> Unit,
	) {
		for (columnY in y - 1..y + 2) {
			val floor = levelAt(cells, x, z, columnY, feet, stepUp, stepDown, px, pz)
			if (floor.isNaN()) continue
			found(columnY, floor)
			return
		}
	}

	/** The height of the floor of cell ([x], [y], [z]) as in [levelFloor], NaN without one so close to the feet. */
	private fun levelAt(cells: WarpCells, x: Int, z: Int, y: Int, feet: Double, stepUp: Double, stepDown: Double, px: Double, pz: Double): Double {
		val middle = if (cells is Remembered) cells.standing(x, y, z) else standing(cells, x, y, z)
		if (middle.isNaN()) return Double.NaN
		val floor = floorUnder(cells, x, y, z, px, pz, middle)
		return if (floor - feet in -stepDown - EPSILON..stepUp + EPSILON) floor else Double.NaN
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
		for (cx in floor(x - BODY_HALF_WIDTH).toInt()..floor(x + BODY_HALF_WIDTH).toInt()) {
			for (cz in floor(z - BODY_HALF_WIDTH).toInt()..floor(z + BODY_HALF_WIDTH).toInt()) {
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

	private const val NO_FLOOR = Int.MIN_VALUE

	/** Blocks along a line on which a floor deeper than a step may lie under the body beside the one that holds it. */
	private const val EDGE_CROSSING = 1.2
	private const val RISER_SAMPLES = 20
	/** A gap between two narrow floors may be this much (blocks) longer than what the body gets over. */
	private const val LEAP_MARGIN = 0.02
	const val MISS_AHEAD = 2
	/** A floor may leave this much of its cell open at the sides (a chest). */
	private const val FLOOR_MARGIN = 0.1
	private const val EPSILON = 1.0E-6
	/** A body beside a stair counts as standing over this much of it. */
	private const val TOUCH = 0.01
	/** The standing body's height, a hair less so a touching ceiling leaves room. */
	private const val BODY_HEIGHT = 1.799

	const val LINE_STEP = 0.2
}
