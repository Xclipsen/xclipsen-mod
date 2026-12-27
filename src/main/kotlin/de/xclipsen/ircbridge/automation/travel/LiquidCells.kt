package de.xclipsen.ircbridge.automation.travel

import de.xclipsen.ircbridge.automation.WarpBlockInfo
import de.xclipsen.ircbridge.automation.WarpBlocks
import de.xclipsen.ircbridge.automation.WarpCells
import it.unimi.dsi.fastutil.longs.Long2LongOpenHashMap
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap
import net.minecraft.core.BlockPos
import net.minecraft.world.level.ChunkPos
import kotlin.math.abs
import kotlin.math.floor

/**
 * Water as ground for a walk and lava as its edge (pure, any thread), on top of [WalkCells], which knows dry floor only:
 * [kind] says how a body is in a cell, [move] how it gets from there to the next one, [climbs] where it gets out of a liquid,
 * [wayUp] how it comes out from under a lid, [LavaEdges] how near lava is. Only the surface counts: nobody walks under water,
 * but a body may sink from it to the [ground].
 */
internal object LiquidCells {
	/** A move into, through or out of water, beside those of [WalkCells]. A fall of more than a step into it is a [WalkCells.DROP]. */
	const val SWIM = 6

	const val NONE = 0
	/** Dry floor ([WalkCells.standable]). */
	const val DRY = 1
	/** On a lily pad: as good as dry floor. */
	const val PAD = 2
	/**
	 * The feet in water with a floor under them: a block of water, or a slab under water. A stair under water is [DRY]: only
	 * its lower half is wet, which costs up to 2 ticks a block on the way up and nothing on the level or down.
	 */
	const val WADE = 3
	/** Deep water, the head out. */
	const val FLOAT = 4

	fun kind(cells: WarpCells, x: Int, y: Int, z: Int): Int {
		val feet = cells.flags(x, y, z)
		if (WalkCells.standable(cells, x, y, z)) return if (feet and WarpBlocks.SWIM_LID != 0) PAD else if (wet(cells, x, y, z)) WADE else DRY
		if (!open(cells.flags(x, y + 1, z))) return NONE
		if (!WalkCells.passable(feet) || feet and WarpBlocks.WATER == 0 || feet and WarpBlocks.BUBBLES != 0) return NONE
		if (WalkCells.holds(cells, x, y - 1, z)) return WADE
		return if (cells.flags(x, y - 1, z) and WarpBlocks.WATER != 0 && open(cells.flags(x, y + 2, z))) FLOAT else NONE
	}

	fun kind(cells: WarpCells, cell: Long): Int = kind(cells, BlockPos.getX(cell), BlockPos.getY(cell), BlockPos.getZ(cell))

	/** The feet of a body in cell (x, y, z), which is one of the [kind]s, are in water: [WADE] or [FLOAT]. */
	fun wet(cells: WarpCells, x: Int, y: Int, z: Int): Boolean {
		if (cells.flags(x, y, z) and WarpBlocks.WATER != 0) return true
		val below = cells.info(x, y - 1, z)
		return below.flags and WarpBlocks.WATER != 0 && below.top > 0.0 && below.fluidHeight > below.top
	}

	fun wet(cells: WarpCells, cell: Long): Boolean = wet(cells, BlockPos.getX(cell), BlockPos.getY(cell), BlockPos.getZ(cell))

	/** The water of [wet] cell [cell] flows. */
	fun flows(cells: WarpCells, cell: Long): Boolean = brim(cells, cell).fluidHeight < SOURCE_HEIGHT

	/** The block of the water's surface: over a slab under water the feet cell itself is dry. */
	private fun brim(cells: WarpCells, cell: Long): WarpBlockInfo {
		val at = cells.info(BlockPos.getX(cell), BlockPos.getY(cell), BlockPos.getZ(cell))
		return if (at.fluidHeight > 0.0) at else cells.info(BlockPos.getX(cell), BlockPos.getY(cell) - 1, BlockPos.getZ(cell))
	}

	/** Height of the feet in cell [cell] of any [kind]: on the floor, or a little under the surface over deep water. */
	fun feetY(cells: WarpCells, cell: Long): Double {
		val x = BlockPos.getX(cell)
		val y = BlockPos.getY(cell)
		val z = BlockPos.getZ(cell)
		val floats = cells.flags(x, y, z) and WarpBlocks.WATER != 0 && !WalkCells.holds(cells, x, y - 1, z)
		return if (floats) y + cells.info(x, y, z).fluidHeight - JUMP_DEPTH else WalkCells.feetY(cells, x, y, z)
	}

	/** Height of the water's surface in cell [cell] of deep water ([FLOAT]). */
	fun surfaceY(cells: WarpCells, cell: Long): Double = feetY(cells, cell) + JUMP_DEPTH

	/**
	 * [WalkCells.move] for a body that gets wet too: from the ground into water beside it or as far below as a drop may be, through
	 * water at its height, out of it where a body [climbs], and off its edge (a waterfall) like off any other. Nothing leads under water.
	 */
	fun move(cells: WarpCells, x: Int, y: Int, z: Int, direction: Int, out: LongArray, physics: WalkPhysics): Int {
		val swims = wet(cells, x, y, z)
		if (swims) {
			val kind = leave(cells, x, y, z, direction, out, physics)
			if (kind != NONE || direction >= 4) return kind
		}
		val dry = WalkCells.move(cells, x, y, z, direction, out, physics)
		val kind = when {
			dry == WalkCells.NONE -> if (direction < 4) enter(cells, x, y, z, direction, out, physics) else NONE
			dry == WalkCells.WALK && wet(cells, out[0]) -> SWIM
			else -> dry
		}
		return when {
			!swims || kind == NONE -> kind
			BlockPos.getY(out[0]) >= y -> NONE
			else -> if (kind == WalkCells.WALK) SWIM else kind
		}
	}

	private fun enter(cells: WarpCells, x: Int, y: Int, z: Int, direction: Int, out: LongArray, physics: WalkPhysics): Int {
		val tx = x + WalkCells.DIRECTIONS_X[direction]
		val tz = z + WalkCells.DIRECTIONS_Z[direction]
		if (!open(cells.flags(tx, y + 1, tz))) return NONE
		var vines = 0
		for (ty in y downTo y - physics.maxDrop) {
			val flags = cells.flags(tx, ty, tz)
			if (!WalkCells.passable(flags) || flags and WarpBlocks.SWIM_LID != 0) return NONE
			vines = vines or (flags and WarpBlocks.CLIMB)
			if (flags and WarpBlocks.WATER == 0) continue
			if (kind(cells, tx, ty, tz) == NONE) return NONE
			out[0] = BlockPos.asLong(tx, ty, tz)
			if (WalkCells.feetY(cells, x, y, z) - ty - cells.info(tx, ty, tz).fluidHeight <= WalkCells.SLOPE_STEP) return SWIM
			// As off any edge: vines hold a falling body, and beside a deep fall nothing may hurt.
			val dx = WalkCells.DIRECTIONS_X[direction]
			val dz = WalkCells.DIRECTIONS_Z[direction]
			if (vines != 0 || y - ty > WalkPhysics.SHORT_DROP && !WalkCells.missHarmless(cells, tx, y, tz, dx, dz, physics.maxDrop)) return NONE
			return WalkCells.DROP
		}
		return NONE
	}

	private fun leave(cells: WarpCells, x: Int, y: Int, z: Int, direction: Int, out: LongArray, physics: WalkPhysics): Int {
		val dx = WalkCells.DIRECTIONS_X[direction]
		val dz = WalkCells.DIRECTIONS_Z[direction]
		val tx = x + dx
		val tz = z + dz
		if (direction >= 4) {
			if (!swims(cells, tx, y, tz) || !swims(cells, tx, y, z) || !swims(cells, x, y, tz)) return NONE
			out[0] = BlockPos.asLong(tx, y, tz)
			return SWIM
		}
		for (ty in y - 1..y + 2) {
			val to = kind(cells, tx, ty, tz)
			if (to == NONE) continue
			val level = ty == y && swims(cells, tx, ty, tz) || ty < y && wet(cells, tx, ty, tz) && open(cells.flags(tx, y + 1, tz))
			if (!level && (ty < y || !climbs(cells, x, y, z, tx, ty, tz, physics))) continue
			out[0] = BlockPos.asLong(tx, ty, tz)
			return SWIM
		}
		return NONE
	}

	/** Water with its surface in cell (x, y, z). */
	fun swims(cells: WarpCells, x: Int, y: Int, z: Int): Boolean = kind(cells, x, y, z).let { it == WADE || it == FLOAT }

	/** A body gets from ([ax], [az]) to ([bx], [bz]) in a straight line through water with its surface in cells of height [y], touching nothing else. */
	fun lineSwims(cells: WarpCells, ax: Double, az: Double, bx: Double, bz: Double, y: Int): Boolean =
		WalkCells.lineOver(ax, az, bx, bz) { x, z -> swims(cells, x, y, z) }

	/**
	 * The cell of a body at ([x], [y], [z]): [WalkCells.standingCell], or in water the one at the surface over it, however deep it
	 * is. Null under a lid ([wayUp]), in the air and on nothing a body stands on.
	 */
	fun standingCell(cells: WarpCells, x: Double, y: Double, z: Double): Long? {
		val dry = WalkCells.standingCell(cells, x, y, z)
		if (dry != null && abs(WalkCells.feetY(cells, dry) - y) < CARRIES) return dry
		val cx = floor(x).toInt()
		val cz = floor(z).toInt()
		var cy = floor(y).toInt()
		// The feet stand on mud under the water, lower than a block, or a floating body came out of it as it does again and again.
		if (cells.flags(cx, cy, cz) and WarpBlocks.WATER == 0) cy += if (cells.flags(cx, cy + 1, cz) and WarpBlocks.WATER != 0) 1 else -1
		if (cells.flags(cx, cy, cz) and WarpBlocks.WATER == 0) return dry
		while (cells.flags(cx, cy + 1, cz) and WarpBlocks.WATER != 0) cy++
		return if (kind(cells, cx, cy, cz) != NONE) BlockPos.asLong(cx, cy, cz) else if (kind(cells, cx, cy + 1, cz) == WADE) BlockPos.asLong(cx, cy + 1, cz) else dry
	}

	/**
	 * The cell of a body that sank to the ground from surface cell [cell], which is the same one where it [WADE]s; null where there is
	 * none for it: a dry cell, too deep to come up again in time, no floor, or a current that would carry the body off.
	 */
	fun ground(cells: WarpCells, cell: Long): Long? {
		val x = BlockPos.getX(cell)
		val top = BlockPos.getY(cell)
		val z = BlockPos.getZ(cell)
		if (!swims(cells, x, top, z)) return null
		var y = top
		while (!WalkCells.holds(cells, x, y - 1, z)) if (!deep(cells.flags(x, --y, z)) || top - y > MAX_GROUND) return null
		return BlockPos.asLong(x, y, z).takeIf { (y - 1..y + 1).all { still(cells, x, it, z) } }
	}

	/** The surface cell over [cell] when that is the [ground] under it, else null. */
	fun surface(cells: WarpCells, cell: Long): Long? {
		val x = BlockPos.getX(cell)
		val z = BlockPos.getZ(cell)
		var y = BlockPos.getY(cell)
		while (deep(cells.flags(x, y + 1, z)) && y - BlockPos.getY(cell) <= MAX_GROUND) y++
		return BlockPos.asLong(x, y, z).takeIf { ground(cells, it) == cell }
	}

	private fun deep(flags: Int): Boolean = WalkCells.passable(flags) && flags and WarpBlocks.WATER != 0 && flags and WarpBlocks.BUBBLES == 0

	/** What is in (x, y, z) pushes nobody: vanilla's `FlowingFluid.getFlow` finds no lower liquid beside it. */
	private fun still(cells: WarpCells, x: Int, y: Int, z: Int): Boolean {
		val height = cells.info(x, y, z).fluidHeight
		if (height <= 0.0) return true
		return (0 until 4).all { direction ->
			val sx = x + WalkCells.DIRECTIONS_X[direction]
			val sz = z + WalkCells.DIRECTIONS_Z[direction]
			val side = cells.info(sx, y, sz)
			if (side.fluidHeight > 0.0) abs(side.fluidHeight - height) < LEVEL else !WalkCells.passable(side.flags) || cells.info(sx, y - 1, sz).fluidHeight <= 0.0
		}
	}

	/** A body in the air at ([x], [y], [z]) comes down in water that [kind]s know, and touches nothing before. */
	fun below(cells: WarpCells, x: Double, y: Double, z: Double): Boolean {
		val cx = floor(x).toInt()
		val cz = floor(z).toInt()
		for (cy in floor(y).toInt() downTo floor(y).toInt() - MAX_PLUNGE) {
			val flags = cells.flags(cx, cy, cz)
			if (!WalkCells.passable(flags) || flags and WarpBlocks.SWIM_LID != 0) return false
			if (flags and WarpBlocks.WATER != 0) return kind(cells, cx, cy, cz) != NONE
		}
		return false
	}

	/** From cell (x, y, z) down to lava within [MAX_FALL] blocks there is nothing a body would stand or land on. */
	fun overLava(cells: WarpCells, x: Int, y: Int, z: Int): Boolean =
		fallEnd(cells, x, y, z)?.let { cells.flags(x, it, z) and WarpBlocks.LAVA != 0 } == true

	/** The height of the first block that ends a fall from cell (x, y, z) on, liquid or solid; null: none within [MAX_FALL] blocks. */
	fun fallEnd(cells: WarpCells, x: Int, y: Int, z: Int): Int? {
		for (height in y downTo y - MAX_FALL) {
			val flags = cells.flags(x, height, z)
			if (!WalkCells.passable(flags) || flags and (WarpBlocks.LAVA or WarpBlocks.WATER) != 0) return height
		}
		return null
	}

	/** Free and dry, and no lily pad that would hold a body down. */
	private fun open(flags: Int): Boolean = WalkCells.passable(flags) && flags and (WarpBlocks.WATER or WarpBlocks.SWIM_LID) == 0

	/**
	 * A body in the water or lava of surface cell (x, y, z) gets out onto the floor of cell (tx, ty, tz) beside it: with a step or,
	 * out of shallow water, a jump off the bottom, or else lifted by the game, which only does that for a body whose feet get
	 * near the top of the liquid's block. A low surface, as flowing water has, therefore lets it out less high or not at all.
	 */
	fun climbs(cells: WarpCells, x: Int, y: Int, z: Int, tx: Int, ty: Int, tz: Int, physics: WalkPhysics): Boolean {
		if (!WalkCells.standable(cells, tx, ty, tz)) return false
		val top = WalkCells.feetY(cells, tx, ty, tz)
		if ((y + 1..floor(top + BODY_HEIGHT).toInt()).any { !WalkCells.passable(cells.flags(x, it, z)) }) return false
		// Over a slab under water the feet cell itself is dry.
		val base = if (cells.info(x, y, z).fluidHeight > 0.0) y else y - 1
		val height = cells.info(x, base, z).fluidHeight
		if (WalkCells.holds(cells, x, y - 1, z)) {
			val bottom = WalkCells.feetY(cells, x, y, z)
			if (top <= bottom + physics.stepHeight) return true
			if (base + height <= bottom + JUMP_DEPTH) return top <= bottom + physics.jumpReach
		}
		return height >= LOWEST_LIFT && top <= base + height + if (height >= SOURCE_HEIGHT) LIFT_REACH else LOW_LIFT_REACH
	}

	/**
	 * The way to the nearest place where a body under water at (x, y, z) gets to the air, when something over it holds it down
	 * (a lily pad, a ledge): the feet cells at its height, its own first; null when there is none within [MAX_DIVE] blocks.
	 * The place over or under cell [to] comes before all others.
	 */
	fun wayUp(cells: WarpCells, x: Double, y: Double, z: Double, to: Long? = null): LongArray? {
		fun inWater(cx: Int, cy: Int, cz: Int) = cells.flags(cx, cy, cz).let { WalkCells.passable(it) && it and WarpBlocks.WATER != 0 }
		fun wayTo(wanted: (Long) -> Boolean) =
			way(BlockPos.containing(x, y, z).asLong(), MAX_DIVE, { wanted(it) && !lid(cells, BlockPos.getX(it), BlockPos.getY(it), BlockPos.getZ(it)) }) { _, cy, _, tx, tz ->
				if (inWater(tx, cy, tz) && inWater(tx, cy + 1, tz)) BlockPos.asLong(tx, cy, tz) else null
			}
		return to?.let { wayTo { cell -> BlockPos.getX(cell) == BlockPos.getX(it) && BlockPos.getZ(cell) == BlockPos.getZ(it) } } ?: wayTo { true }
	}

	/**
	 * Ticks until a body under water at ([x], [y], [z]) has its eyes out of it with the jump key held, out from under a lid at [pace]
	 * blocks a tick first ([wayUp]); rather too many than too few, null when it finds no air.
	 */
	fun ticksUp(cells: WarpCells, x: Double, y: Double, z: Double, pace: Double): Double? {
		val way = wayUp(cells, x, y, z) ?: return null
		val end = way.last()
		var top = BlockPos.getY(end)
		while (cells.flags(BlockPos.getX(end), top, BlockPos.getZ(end)) and WarpBlocks.WATER != 0) top++
		return (way.size - 1) / pace + (top - y - WalkCells.EYE_HEIGHT).coerceAtLeast(0.0) / RISE
	}

	/** Something right over the head of a body at ([x], [y], [z]) holds it down, if only over one side of it. */
	fun pressed(cells: WarpCells, x: Double, y: Double, z: Double): Boolean {
		val head = floor(y + BODY_HEIGHT + LEVEL).toInt()
		val half = WalkCells.BODY_HALF_WIDTH - LEVEL
		return (floor(x - half).toInt()..floor(x + half).toInt()).any { cx ->
			(floor(z - half).toInt()..floor(z + half).toInt()).any { cz -> cells.flags(cx, head, cz).let { !WalkCells.passable(it) || it and WarpBlocks.SWIM_LID != 0 } }
		}
	}

	/** Something over the water of the column holds a body with its feet in (x, y, z) down. */
	fun lid(cells: WarpCells, x: Int, y: Int, z: Int): Boolean {
		var cy = y + 1
		while (cells.flags(x, cy, z).let { WalkCells.passable(it) && it and WarpBlocks.WATER != 0 }) cy++
		return !open(cells.flags(x, cy, z))
	}

	/**
	 * The shortest way from cell [start], at most [reach] long, over what [side] gives as the cell to go to from (x, y, z)
	 * towards the column (tx, tz), to a cell that is the [end] of it; both ends included, null when there is none.
	 */
	inline fun way(start: Long, reach: Int, end: (Long) -> Boolean, side: (x: Int, y: Int, z: Int, tx: Int, tz: Int) -> Long?): LongArray? {
		val from = Long2LongOpenHashMap()
		from.put(start, start)
		var row = listOf(start)
		repeat(reach + 1) {
			val further = ArrayList<Long>()
			for (cell in row) {
				if (end(cell)) {
					val way = arrayListOf(cell)
					while (way.last() != start) way += from.get(way.last())
					return way.reversed().toLongArray()
				}
				val x = BlockPos.getX(cell)
				val y = BlockPos.getY(cell)
				val z = BlockPos.getZ(cell)
				for (direction in 0 until 4) {
					val to = side(x, y, z, x + WalkCells.DIRECTIONS_X[direction], z + WalkCells.DIRECTIONS_Z[direction]) ?: continue
					if (from.containsKey(to)) continue
					from.put(to, cell)
					further += to
				}
			}
			row = further
		}
		return null
	}

	private const val MAX_DIVE = 8
	/** From deeper than this the air of 15 s is up before a body has looked around there: 5 s of it are for the way down and up. */
	private const val MAX_GROUND = 11
	private const val LEVEL = 0.01
	/** The deepest fall into water that is looked for ([below]). */
	private const val MAX_PLUNGE = 60
	/** The deepest fall into lava that is looked for ([overLava]). */
	private const val MAX_FALL = 30
	private const val CARRIES = 0.1

	/** How far over the surface the top of a bank may lie: 0.75 above a shore level with the water's block, 0.875 is too high. */
	private const val LIFT_REACH = 0.87
	private const val SOURCE_HEIGHT = 0.88
	/** The same over flowing water and lava (0.78 down to 0.44 high); lower than that nothing is lifted. */
	private const val LOW_LIFT_REACH = 0.73
	private const val LOWEST_LIFT = 0.44

	/** Blocks per tick up with the jump key held. */
	const val RISE = 0.13

	/** Up to so much liquid over the feet the jump key is a full jump off the ground, with Jump Boost; above it only swims up. */
	const val JUMP_DEPTH = 0.4

	private const val BODY_HEIGHT = 1.799
}

/** How near the lava is that a push or a slip ends in; remembers the columns, so one of these goes with one search. */
internal class LavaEdges(private val cells: WarpCells) {
	/** Per chunk, what the last look down each column found. */
	private val chunks = Long2ObjectOpenHashMap<Columns>()
	private var chunk = Columns(Long.MIN_VALUE)

	/** Seen from any height with the head up to [top] and the feet down to [end], a fall in the column ends in the same place. */
	private class Columns(val key: Long) {
		val lava = BooleanArray(256)
		val top = IntArray(256) { Int.MIN_VALUE }
		val end = IntArray(256)
	}

	/** 1 or 2: a body standing in (x, y, z) falls into lava that many columns beside it, with nothing in between; 0: neither. */
	fun ring(x: Int, y: Int, z: Int): Int {
		if (!mayBeNear(x, z)) return 0
		if (beside(x, y, z)) return 1
		for (dx in -2..2) for (dz in -2..2) if (maxOf(abs(dx), abs(dz)) == 2 && endsInLava(x + dx, y, z + dz) && reaches(x, y, z, dx, dz)) return 2
		return 0
	}

	fun ring(cell: Long): Int = ring(BlockPos.getX(cell), BlockPos.getY(cell), BlockPos.getZ(cell))

	private fun mayBeNear(x: Int, z: Int): Boolean {
		for (chunkX in (x - 2 shr 4)..(x + 2 shr 4)) for (chunkZ in (z - 2 shr 4)..(z + 2 shr 4)) if (cells.mayHaveLava(chunkX, chunkZ)) return true
		return false
	}

	private fun beside(x: Int, y: Int, z: Int): Boolean {
		for (dx in -1..1) for (dz in -1..1) if ((dx != 0 || dz != 0) && endsInLava(x + dx, y, z + dz)) return true
		return false
	}

	/** Nowhere to stop or to land by a warp: feet in [cell] have something harmful beside them ([WalkCells.nearHarm]) or lava to fall into. */
	fun harms(cell: Long): Boolean {
		val x = BlockPos.getX(cell)
		val z = BlockPos.getZ(cell)
		return WalkCells.nearHarm(cells, cell) || mayBeNear(x, z) && beside(x, BlockPos.getY(cell), z)
	}

	/** A body gets to the column two away through one of those between. */
	private fun reaches(x: Int, y: Int, z: Int, dx: Int, dz: Int): Boolean {
		for (mx in -1..1) for (mz in -1..1) {
			if ((mx != 0 || mz != 0) && abs(dx - mx) <= 1 && abs(dz - mz) <= 1 && free(x + mx, y, z + mz)) return true
		}
		return false
	}

	private fun free(x: Int, y: Int, z: Int): Boolean = WalkCells.passable(cells.flags(x, y, z)) && WalkCells.passable(cells.flags(x, y + 1, z))

	private fun endsInLava(x: Int, y: Int, z: Int): Boolean {
		val key = ChunkPos.pack(x shr 4, z shr 4)
		if (key != chunk.key) chunk = chunks.computeIfAbsent(key, ::Columns)
		val column = (z and 15 shl 4) or (x and 15)
		if (y >= chunk.top[column] || y < chunk.end[column]) look(chunk, column, x, y, z)
		return chunk.lava[column]
	}

	private fun look(chunk: Columns, column: Int, x: Int, y: Int, z: Int) {
		val head = cells.flags(x, y + 1, z)
		val end = if (WalkCells.passable(head) && head and WarpBlocks.LAVA == 0) LiquidCells.fallEnd(cells, x, y, z) else y
		chunk.top[column] = y + 1
		chunk.end[column] = end ?: y
		chunk.lava[column] = head and WarpBlocks.LAVA != 0 || end != null && cells.flags(x, end, z) and WarpBlocks.LAVA != 0
	}
}
