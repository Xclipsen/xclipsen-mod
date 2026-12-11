package de.xclipsen.ircbridge.hideonleaf

import de.xclipsen.ircbridge.automation.WarpBlockInfo
import de.xclipsen.ircbridge.automation.WarpBlocks
import de.xclipsen.ircbridge.automation.WarpCells
import de.xclipsen.ircbridge.automation.travel.TravelRays
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class HideonleafNoGoZonesTest {
	private val air = WarpBlockInfo(WarpBlocks.AIR, 0, DoubleArray(0))
	private val stone = WarpBlockInfo(WarpBlocks.SUPPORT or WarpBlocks.CLEARANCE_BLOCK, 0, doubleArrayOf(0.0, 0.0, 0.0, 1.0, 1.0, 1.0))

	@Test
	fun `nothing is standable or a landing on the Taurus island, the main island edge still is`() {
		// Stone up to y 119 everywhere: the feet stand at y 120.
		val floor = WarpCells { _, y, _ -> if (y <= 119) stone else air }
		assertTrue(TravelRays.isStandable(floor, -660, 120, 105, HideonleafNoGoZones))
		assertEquals(120, TravelRays.settle(floor, -660, 124, 105, noGo = HideonleafNoGoZones))
		assertFalse(TravelRays.isStandable(floor, -660, 120, 140, HideonleafNoGoZones))
		assertNull(TravelRays.settle(floor, -660, 124, 140, noGo = HideonleafNoGoZones))
		assertTrue(HideonleafNoGoZones.contains(-700, 127))
		assertFalse(HideonleafNoGoZones.contains(-698, 31))
		assertFalse(HideonleafNoGoZones.contains(-592, 96))
	}
}
