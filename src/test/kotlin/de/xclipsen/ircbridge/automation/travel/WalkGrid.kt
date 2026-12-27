package de.xclipsen.ircbridge.automation.travel

import de.xclipsen.ircbridge.automation.TransmissionFlags
import de.xclipsen.ircbridge.automation.WarpBlockInfo
import de.xclipsen.ircbridge.automation.WarpBlocks
import de.xclipsen.ircbridge.automation.WarpCells
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap
import net.minecraft.core.BlockPos

/** A small block world for the walk tests: air unless set; y below [bottom] reads as unknown. */
internal class WalkGrid(private val bottom: Int = 90) : WarpCells {
	private val blocks = Long2ObjectOpenHashMap<WarpBlockInfo>()

	override fun info(x: Int, y: Int, z: Int): WarpBlockInfo {
		if (y < bottom) return WarpBlocks.UNKNOWN_INFO
		return blocks.get(BlockPos.asLong(x, y, z)) ?: AIR
	}

	fun set(x: Int, y: Int, z: Int, info: WarpBlockInfo = STONE): WalkGrid {
		blocks.put(BlockPos.asLong(x, y, z), info)
		return this
	}

	fun clear(x: Int, y: Int, z: Int): WalkGrid {
		blocks.remove(BlockPos.asLong(x, y, z))
		return this
	}

	fun box(x0: Int, y0: Int, z0: Int, x1: Int, y1: Int, z1: Int, info: WarpBlockInfo = STONE): WalkGrid {
		for (x in minOf(x0, x1)..maxOf(x0, x1)) for (y in minOf(y0, y1)..maxOf(y0, y1)) for (z in minOf(z0, z1)..maxOf(z0, z1)) set(x, y, z, info)
		return this
	}

	fun carve(x0: Int, y0: Int, z0: Int, x1: Int, y1: Int, z1: Int): WalkGrid {
		for (x in minOf(x0, x1)..maxOf(x0, x1)) for (y in minOf(y0, y1)..maxOf(y0, y1)) for (z in minOf(z0, z1)..maxOf(z0, z1)) clear(x, y, z)
		return this
	}

	companion object {
		/** Surface of a source block. */
		private const val LIQUID_TOP = (8.0f / 9.0f).toDouble()

		val AIR = WarpBlockInfo(WarpBlocks.AIR, TransmissionFlags.PASSABLE, DoubleArray(0), "air")
		val STONE = WarpBlockInfo(
			WarpBlocks.SUPPORT or WarpBlocks.CLEARANCE_BLOCK, TransmissionFlags.FULL_CUBE, doubleArrayOf(0.0, 0.0, 0.0, 1.0, 1.0, 1.0), "stone",
		)
		val ICE = WarpBlockInfo(STONE.flags, STONE.aotv, STONE.boxes, "packed_ice", friction = 0.98)
		val SLAB = WarpBlockInfo(
			WarpBlocks.SUPPORT or WarpBlocks.CLEARANCE_BLOCK, TransmissionFlags.BOTTOM_SLAB or TransmissionFlags.LANDING_SHAPE,
			doubleArrayOf(0.0, 0.0, 0.0, 1.0, 0.5, 1.0), "slab",
		)
		/** Four snow layers: collision top 0.375, neither passable nor support for [WarpBlocks]. */
		val SNOW_4 = WarpBlockInfo(WarpBlocks.CLEARANCE_BLOCK, TransmissionFlags.PASSABLE, doubleArrayOf(0.0, 0.0, 0.0, 1.0, 0.375, 1.0), "snow")
		/** Stairs by the direction they rise to ([WalkCells.DIRECTIONS_X]): half a block over the cell, the high half on that side. */
		val STAIRS = Array(4) { stair(if (it == 0) 0.5 else 0.0, if (it == 2) 0.5 else 0.0, if (it == 1) 0.5 else 1.0, if (it == 3) 0.5 else 1.0) }
		val SOUL_SAND = WarpBlockInfo(STONE.flags, 0, doubleArrayOf(0.0, 0.0, 0.0, 1.0, 0.875, 1.0), "soul_sand", speedFactor = 0.4)
		val LAVA = WarpBlockInfo(WarpBlocks.ETHER_PASS or WarpBlocks.HARMFUL or WarpBlocks.LAVA, TransmissionFlags.PASSABLE, DoubleArray(0), "lava", LIQUID_TOP)
		val MAGMA = WarpBlockInfo(WarpBlocks.CLEARANCE_BLOCK or WarpBlocks.HARMFUL, STONE.aotv, STONE.boxes, "magma_block")
		val WATER = WarpBlockInfo(WarpBlocks.AIR or WarpBlocks.WATER, TransmissionFlags.PASSABLE, DoubleArray(0), "water", LIQUID_TOP)

		val VINE = WarpBlockInfo(WarpBlocks.AIR or WarpBlocks.CLIMB, TransmissionFlags.PASSABLE, DoubleArray(0), "vine")

		/** Ripe cocoa on a log to the west or east of it: a floor half as wide and deep as its cell. */
		val COCOA_WEST = cocoa(0.0625)
		val COCOA_EAST = cocoa(0.4375)

		private fun cocoa(x: Double) = WarpBlockInfo(
			WarpBlocks.SUPPORT or WarpBlocks.CLEARANCE_BLOCK, TransmissionFlags.LANDING_SHAPE, doubleArrayOf(x, 0.1875, 0.25, x + 0.5, 0.75, 0.75), "cocoa",
		)

		/** A bottom slab in a block of water, and a lily pad. */
		val WET_SLAB = WarpBlockInfo(SLAB.flags or WarpBlocks.WATER, SLAB.aotv, SLAB.boxes, "slab", LIQUID_TOP)
		val PAD = WarpBlockInfo(WarpBlocks.PASSABLE or WarpBlocks.CLEARANCE_BLOCK or WarpBlocks.SWIM_LID, 0, doubleArrayOf(0.0625, 0.0, 0.0625, 0.9375, 0.09375, 0.9375), "lily_pad")

		/** Stone floor (top at y 100) over x [x0]..[x1], z [z0]..[z1]; the walk cells are at y 100. */
		fun floor(x0: Int = -20, x1: Int = 40, z0: Int = -20, z1: Int = 20): WalkGrid = WalkGrid().box(x0, 99, z0, x1, 99, z1)

		/** A stair whose high part covers this much of the cell (a corner stair: a quarter). */
		fun stair(minX: Double, minZ: Double, maxX: Double, maxZ: Double) = WarpBlockInfo(
			WarpBlocks.SUPPORT or WarpBlocks.CLEARANCE_BLOCK, TransmissionFlags.LANDING_SHAPE,
			doubleArrayOf(0.0, 0.0, 0.0, 1.0, 0.5, 1.0, minX, 0.5, minZ, maxX, 1.0, maxZ), "stairs",
		)

		fun cell(x: Int, y: Int, z: Int): Long = BlockPos.asLong(x, y, z)
	}
}
