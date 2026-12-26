package de.xclipsen.ircbridge.automation.travel

import de.xclipsen.ircbridge.automation.WarpBlocks
import de.xclipsen.ircbridge.automation.WarpCells
import it.unimi.dsi.fastutil.longs.Long2ByteOpenHashMap
import it.unimi.dsi.fastutil.longs.Long2LongOpenHashMap
import net.minecraft.core.BlockPos
import kotlin.math.abs
import kotlin.math.floor

/**
 * Water as ground for a walk and lava as its edge (pure, any thread), on top of [WalkCells], which knows dry floor only:
 * [kind] says how a body is in a cell, [climbs] where it gets out of a liquid, [wayUp] how it comes out from under a lid,
 * [LavaEdges] how near lava is. Only the surface counts: nobody walks under water.
 */
internal object LiquidCells {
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
		val below = cells.info(x, y - 1, z)
		if (WalkCells.standable(cells, x, y, z)) return if (below.flags and WarpBlocks.WATER != 0 && below.fluidHeight > below.top) WADE else DRY
		if (!open(cells.flags(x, y + 1, z))) return NONE
		val feet = cells.flags(x, y, z)
		if (feet and WarpBlocks.SWIM_LID != 0) return if (below.flags and WarpBlocks.WATER != 0) PAD else NONE
		if (!WalkCells.passable(feet) || feet and WarpBlocks.WATER == 0 || feet and WarpBlocks.BUBBLES != 0) return NONE
		if (WalkCells.holds(cells, x, y - 1, z)) return WADE
		return if (below.flags and WarpBlocks.WATER != 0 && open(cells.flags(x, y + 2, z))) FLOAT else NONE
	}

	fun kind(cells: WarpCells, cell: Long): Int = kind(cells, BlockPos.getX(cell), BlockPos.getY(cell), BlockPos.getZ(cell))

	/** Free and dry, and no lily pad that would hold a body down. */
	private fun open(flags: Int): Boolean = WalkCells.passable(flags) && flags and (WarpBlocks.WATER or WarpBlocks.SWIM_LID) == 0

	/**
	 * A body in the water or lava of surface cell (x, y, z) gets out onto the dry cell (tx, ty, tz) beside it: with a step or,
	 * out of shallow water, a jump off the bottom, or else lifted by the game, which only does that for a body whose feet get
	 * near the top of the liquid's block. A low surface, as flowing water has, therefore lets it out less high or not at all.
	 */
	fun climbs(cells: WarpCells, x: Int, y: Int, z: Int, tx: Int, ty: Int, tz: Int, physics: WalkPhysics): Boolean {
		val to = kind(cells, tx, ty, tz)
		if (to != DRY && to != PAD) return false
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
	 */
	fun wayUp(cells: WarpCells, x: Double, y: Double, z: Double): LongArray? {
		fun inWater(cx: Int, cy: Int, cz: Int) = cells.flags(cx, cy, cz).let { WalkCells.passable(it) && it and WarpBlocks.WATER != 0 }
		return way(BlockPos.containing(x, y, z).asLong(), MAX_DIVE, { !lid(cells, BlockPos.getX(it), BlockPos.getY(it), BlockPos.getZ(it)) }) { _, cy, _, tx, tz ->
			if (inWater(tx, cy, tz) && inWater(tx, cy + 1, tz)) BlockPos.asLong(tx, cy, tz) else null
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

	/** How far over the surface the top of a bank may lie: 0.75 above a shore level with the water's block, 0.875 is too high. */
	private const val LIFT_REACH = 0.87
	private const val SOURCE_HEIGHT = 0.88
	/** The same over flowing water and lava (0.78 down to 0.44 high); lower than that nothing is lifted. */
	private const val LOW_LIFT_REACH = 0.73
	private const val LOWEST_LIFT = 0.44

	/** Up to so much liquid over the feet the jump key is a full jump off the ground, with Jump Boost; above it only swims up. */
	const val JUMP_DEPTH = 0.4

	private const val BODY_HEIGHT = 1.799
}

/** How near the lava is that a push or a slip ends in; remembers the columns, so one of these goes with one search. */
internal class LavaEdges(private val cells: WarpCells) {
	private val columns = Long2ByteOpenHashMap()

	/** 1 or 2: a body standing in (x, y, z) falls into lava that many columns beside it, with nothing in between; 0: neither. */
	fun ring(x: Int, y: Int, z: Int): Int {
		for (dx in -1..1) for (dz in -1..1) if ((dx != 0 || dz != 0) && endsInLava(x + dx, y, z + dz)) return 1
		for (dx in -2..2) for (dz in -2..2) if (maxOf(abs(dx), abs(dz)) == 2 && endsInLava(x + dx, y, z + dz) && reaches(x, y, z, dx, dz)) return 2
		return 0
	}

	fun ring(cell: Long): Int = ring(BlockPos.getX(cell), BlockPos.getY(cell), BlockPos.getZ(cell))

	/** A body gets to the column two away through one of those between. */
	private fun reaches(x: Int, y: Int, z: Int, dx: Int, dz: Int): Boolean {
		for (mx in -1..1) for (mz in -1..1) {
			if ((mx != 0 || mz != 0) && abs(dx - mx) <= 1 && abs(dz - mz) <= 1 && free(x + mx, y, z + mz)) return true
		}
		return false
	}

	private fun free(x: Int, y: Int, z: Int): Boolean = WalkCells.passable(cells.flags(x, y, z)) && WalkCells.passable(cells.flags(x, y + 1, z))

	private fun endsInLava(x: Int, y: Int, z: Int): Boolean {
		val key = BlockPos.asLong(x, y, z)
		val known = columns.get(key)
		if (known != UNSEEN) return known == LAVA
		val found = look(x, y, z)
		columns.put(key, if (found) LAVA else SAFE)
		return found
	}

	private fun look(x: Int, y: Int, z: Int): Boolean {
		val head = cells.flags(x, y + 1, z)
		if (head and WarpBlocks.LAVA != 0) return true
		if (!WalkCells.passable(head)) return false
		for (depth in 0..MAX_FALL) {
			val flags = cells.flags(x, y - depth, z)
			if (flags and WarpBlocks.LAVA != 0) return true
			if (!WalkCells.passable(flags) || flags and WarpBlocks.WATER != 0) return false
		}
		return false
	}

	private companion object {
		const val UNSEEN: Byte = 0
		const val SAFE: Byte = 1
		const val LAVA: Byte = 2
		const val MAX_FALL = 30
	}
}
