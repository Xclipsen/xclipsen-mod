package de.xclipsen.ircbridge.automation.travel

import de.xclipsen.ircbridge.automation.WarpBlockInfo
import de.xclipsen.ircbridge.automation.WarpBlocks
import de.xclipsen.ircbridge.automation.WarpCells
import net.minecraft.core.BlockPos
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class TravelRaysTest {
	private val air = WarpBlockInfo(WarpBlocks.AIR, 0, DoubleArray(0))
	private val stone = WarpBlockInfo(WarpBlocks.SUPPORT or WarpBlocks.CLEARANCE_BLOCK, 0, doubleArrayOf(0.0, 0.0, 0.0, 1.0, 1.0, 1.0))
	private val bottomSlab = WarpBlockInfo(WarpBlocks.SUPPORT or WarpBlocks.CLEARANCE_BLOCK, 0, doubleArrayOf(0.0, 0.0, 0.0, 1.0, 0.5, 1.0))
	private val mud = WarpBlockInfo(WarpBlocks.SUPPORT or WarpBlocks.CLEARANCE_BLOCK, 0, doubleArrayOf(0.0, 0.0, 0.0, 1.0, 0.875, 1.0))
	private val carpet = WarpBlockInfo(WarpBlocks.PASSABLE, 0, doubleArrayOf(0.0, 0.0, 0.0, 1.0, 0.0625, 1.0))
	/** Grass, flowers: passable without any collision. */
	private val plant = WarpBlockInfo(WarpBlocks.PASSABLE or WarpBlocks.ETHER_PASS, 0, DoubleArray(0))

	/** [floor] at y 63 under (0, 0), stone around it; [feet] in the feet cell at y 64. */
	private fun column(floor: WarpBlockInfo, feet: WarpBlockInfo = air) = WarpCells { x, y, z ->
		when {
			x == 0 && z == 0 && y == 64 -> feet
			x == 0 && z == 0 && y == 63 -> floor
			y <= 63 -> stone
			else -> air
		}
	}

	@Test
	fun `the feet rest on the collision top of the block below`() {
		assertEquals(64.0, TravelRays.feetY(column(stone), 0, 64, 0))
		assertEquals(63.5, TravelRays.feetY(column(bottomSlab), 0, 64, 0))
		assertEquals(63.875, TravelRays.feetY(column(mud), 0, 64, 0))
	}

	@Test
	fun `a layer in the feet cell lifts the feet, air and plants do not`() {
		assertEquals(64.0625, TravelRays.feetY(column(stone, carpet), 0, 64, 0))
		assertEquals(63.5, TravelRays.feetY(column(bottomSlab, plant), 0, 64, 0))
		assertEquals(64.0, TravelRays.feetY(column(stone, plant), 0, 64, 0))
	}

	@Test
	fun `feet on a slab top are in the cell above the slab`() {
		val cells = column(bottomSlab)
		assertEquals(BlockPos.asLong(0, 64, 0), TravelRays.feetCell(cells, 0.5, 63.5, 0.5))
		assertEquals(63.5, TravelRays.feetY(cells, TravelRays.feetCell(cells, 0.5, 63.5, 0.5)))
	}

	@Test
	fun `nothing in a no-go column is standable or a landing, the columns beside it still are`() {
		// Stone up to y 119 everywhere: the feet stand at y 120.
		val floor = WarpCells { _, y, _ -> if (y <= 119) stone else air }
		val noGo = NoGoColumns { x, z -> x in -800..-500 && z in 118..500 }
		assertTrue(TravelRays.isStandable(floor, -660, 120, 105, noGo))
		assertEquals(120, TravelRays.settle(floor, -660, 124, 105, noGo = noGo))
		assertFalse(TravelRays.isStandable(floor, -660, 120, 140, noGo))
		assertNull(TravelRays.settle(floor, -660, 124, 140, noGo = noGo))
		assertTrue(TravelRays.isStandable(floor, -660, 120, 140, NoGoColumns.NONE))
		assertEquals(120, TravelRays.settle(floor, -660, 124, 140, noGo = NoGoColumns.NONE))
	}
}
