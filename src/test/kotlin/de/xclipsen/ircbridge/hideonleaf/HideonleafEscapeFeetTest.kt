package de.xclipsen.ircbridge.hideonleaf

import de.xclipsen.ircbridge.automation.EtherwarpRays
import de.xclipsen.ircbridge.automation.TransmissionFlags
import de.xclipsen.ircbridge.automation.WarpBlockInfo
import de.xclipsen.ircbridge.automation.WarpBlocks
import de.xclipsen.ircbridge.automation.WarpCells
import de.xclipsen.ircbridge.automation.travel.Transmission
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class HideonleafEscapeFeetTest {
	@Test
	fun `a correction wins and the top bridges the gaps while falling`() {
		val correction = doubleArrayOf(-600.51, 114.21, 14.49)
		val pinned = HideonleafBot.EscapeFeet.inOpenShell(-600.5, 113.0, 14.5, true, 114.0, correction)
		assertTrue(pinned.server)
		assertEquals(correction[0], pinned.x)
		assertEquals(correction[1], pinned.y)
		assertEquals(correction[2], pinned.z)

		val falling = HideonleafBot.EscapeFeet.inOpenShell(-600.5, 113.06, 14.5, false, 114.0, null)
		assertTrue(falling.server)
		assertEquals(114.0, falling.y)
	}

	@Test
	fun `both Tangleburg escape rays that clear the leaves from the top are blocked from the floor`() {
		val air = WarpBlockInfo(WarpBlocks.AIR, TransmissionFlags.PASSABLE, DoubleArray(0))
		val leaf = WarpBlockInfo(
			WarpBlocks.SUPPORT or WarpBlocks.CLEARANCE_BLOCK, TransmissionFlags.FULL_CUBE, doubleArrayOf(0.0, 0.0, 0.0, 1.0, 1.0, 1.0),
		)
		// The north leaf beside the shell and the two shelves behind it, in the direction of the two clicks.
		val cells = WarpCells { x, y, z ->
			when {
				y <= 112 || x == -601 && z == 13 && y <= 114 -> leaf
				x == -602 && z == 14 && y == 113 -> leaf
				x == -603 && z == 12 && y == 113 -> leaf
				x == -604 && z == 12 && y <= 114 -> leaf
				x in -605..-604 && z == 11 && y <= 116 -> leaf
				else -> air
			}
		}
		val floor = HideonleafBot.EscapeFeet.inOpenShell(-600.5, 113.0, 14.5, true, 114.0, null)
		assertFalse(floor.server)
		assertEquals(113.0, floor.y)
		for (pitch in floatArrayOf(12f, 0f)) {
			val ray = EtherwarpRays.look(123.75f, pitch)
			fun predict(y: Double) = Transmission.predict(
				cells, floor.x, y, floor.z, EtherwarpRays.STAND_EYE_HEIGHT, ray[0], ray[1], ray[2], 12.0,
			)
			assertNotNull(predict(114.0), "top at pitch $pitch")
			assertNull(predict(floor.y), "floor at pitch $pitch")
		}
	}
}
