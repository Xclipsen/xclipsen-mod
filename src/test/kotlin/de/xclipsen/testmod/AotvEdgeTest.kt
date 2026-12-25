package de.xclipsen.testmod

import kotlin.test.Test
import kotlin.test.assertEquals

/** [AotvSimulation.nextAxis]: which cell the simulated etherwarp goes on into, also exactly at a block edge. */
class AotvEdgeTest {
	private fun axis(x: Double, y: Double, z: Double, touch: Double, strays: (Int) -> Boolean = { true }) = AotvSimulation.nextAxis(x, y, z, touch, strays)

	@Test
	fun `the nearest plane comes first`() {
		assertEquals(0, axis(0.1, 0.2, 0.3, 0.001))
		assertEquals(1, axis(0.2, 0.1, 0.3, 0.001))
		assertEquals(2, axis(0.3, 0.2, 0.1, 0.001))
	}

	@Test
	fun `switched off an edge is passed like the bot does it, x before y before z`() {
		assertEquals(0, axis(0.1, 0.1, 0.1, 0.0))
		assertEquals(1, axis(0.2, 0.1, 0.1, 0.0))
	}

	@Test
	fun `at an edge the ray may take the other cell`() {
		assertEquals(2, axis(0.1, 0.5, 0.1, 0.001))
		assertEquals(0, axis(0.1005, 0.5, 0.1, 0.001))
		assertEquals(0, axis(0.1, 0.5, 0.1, 0.001) { false })
		// Asked for the cell beside the usual one only.
		assertEquals(0, axis(0.1, 0.1, 0.5, 0.001) { it != 1 })
	}
}
