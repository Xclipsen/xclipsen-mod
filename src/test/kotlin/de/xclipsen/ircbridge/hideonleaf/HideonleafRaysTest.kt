package de.xclipsen.ircbridge.hideonleaf

import de.xclipsen.ircbridge.automation.WarpBlockInfo
import de.xclipsen.ircbridge.automation.WarpBlocks
import de.xclipsen.ircbridge.automation.WarpCells
import net.minecraft.core.BlockPos
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class HideonleafRaysTest {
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
		assertEquals(64.0, HideonleafRays.feetY(column(stone), 0, 64, 0))
		assertEquals(63.5, HideonleafRays.feetY(column(bottomSlab), 0, 64, 0))
		assertEquals(63.875, HideonleafRays.feetY(column(mud), 0, 64, 0))
	}

	@Test
	fun `a layer in the feet cell lifts the feet, air and plants do not`() {
		assertEquals(64.0625, HideonleafRays.feetY(column(stone, carpet), 0, 64, 0))
		assertEquals(63.5, HideonleafRays.feetY(column(bottomSlab, plant), 0, 64, 0))
		assertEquals(64.0, HideonleafRays.feetY(column(stone, plant), 0, 64, 0))
	}

	@Test
	fun `feet on a slab top are in the cell above the slab`() {
		val cells = column(bottomSlab)
		assertEquals(BlockPos.asLong(0, 64, 0), HideonleafRays.feetCell(cells, 0.5, 63.5, 0.5))
		assertEquals(63.5, HideonleafRays.feetY(cells, HideonleafRays.feetCell(cells, 0.5, 63.5, 0.5)))
	}

	@Test
	fun `nothing is standable or a landing on the Taurus island, the main island edge still is`() {
		// Stone up to y 119 everywhere: the feet stand at y 120.
		val floor = WarpCells { _, y, _ -> if (y <= 119) stone else air }
		assertTrue(HideonleafRays.isStandable(floor, -660, 120, 105))
		assertEquals(120, HideonleafRays.settle(floor, -660, 124, 105))
		assertFalse(HideonleafRays.isStandable(floor, -660, 120, 140))
		assertNull(HideonleafRays.settle(floor, -660, 124, 140))
		assertTrue(HideonleafNoGoZones.contains(-700, 127))
		assertFalse(HideonleafNoGoZones.contains(-698, 31))
		assertFalse(HideonleafNoGoZones.contains(-592, 96))
	}
}
