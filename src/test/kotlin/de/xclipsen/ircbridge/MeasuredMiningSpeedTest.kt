package de.xclipsen.ircbridge

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class MeasuredMiningSpeedTest {
	private val measured = MeasuredMiningSpeed()

	private fun breaks(count: Int, strength: Int, ticks: Double, family: String, atMs: Long = 0L, boosted: Boolean = false) =
		repeat(count) { measured.add(atMs, strength, ticks, family, boosted) }

	@Test
	fun `slow breaks tell the speed`() {
		breaks(2, 6000, 21.5, "glacite")
		assertNull(measured.current(1_000L, "glacite", boosted = false))
		breaks(1, 6000, 21.5, "glacite")
		assertEquals(8372.0, assertNotNull(measured.current(1_000L, "glacite", boosted = false)), 1.0)
		assertNull(measured.atLeast(1_000L, boosted = false))
	}

	@Test
	fun `quick Mithril breaks only show the least it can be`() {
		// Four server ticks at 8,344 Mining Speed plus three ticks of lag: read back exactly it would be 2,143.
		breaks(5, 500, 7.0, "mithril")
		assertNull(measured.current(1_000L, "mithril", boosted = false))
		assertNull(measured.session())
		assertEquals(2143.0, assertNotNull(measured.atLeast(1_000L, boosted = false)), 1.0)
	}

	@Test
	fun `the session keeps what was measured`() {
		breaks(3, 6000, 21.5, "glacite")
		breaks(3, 6000, 7.5, "glacite", boosted = true)
		breaks(3, 6000, 11.0, "glacite", boosted = true)
		assertNull(measured.current(60_000L, "glacite", boosted = false))
		assertTrue(assertNotNull(measured.session()) in 8_300.0..8_400.0)
		measured.clear()
		assertNull(measured.session())
	}

	@Test
	fun `breaks of the same ore come first`() {
		breaks(3, 6000, 20.0, "glacite")
		breaks(3, 5600, 28.0, "umber")
		assertEquals(9000.0, measured.current(0L, "glacite", boosted = false))
		assertEquals(6000.0, measured.current(0L, "umber", boosted = false))
	}
}
