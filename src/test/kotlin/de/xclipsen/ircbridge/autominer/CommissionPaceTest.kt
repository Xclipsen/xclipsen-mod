package de.xclipsen.ircbridge.autominer

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class CommissionPaceTest {
	private val pace = CommissionPace()

	private fun mine(name: String, family: String, from: Int, to: Int, ticks: Int) {
		pace.tick(name, family, from, mining = true)
		repeat(ticks - 1) { pace.tick(name, family, from, mining = true) }
		pace.tick(name, family, to, mining = true)
	}

	@Test
	fun `recorded runs give the pace before the run shows its own`() {
		assertEquals(0.24, pace.ticksPerItem("tungsten", 8344.0), 1e-9)
		assertEquals(0.48, pace.ticksPerItem("tungsten", 4172.0), 1e-9)
		assertTrue(pace.ticksPerItem("umber", null) < pace.ticksPerItem("gemstone:blue", null))
	}

	@Test
	fun `the run's own progress replaces it`() {
		mine("Umber Collector", "umber", 1500, 1400, ticks = 50)
		assertEquals(0.32, pace.ticksPerItem("umber", 8344.0), 1e-9)
		mine("Umber Collector", "umber", 1400, 1300, ticks = 50)
		assertEquals(0.5, pace.ticksPerItem("umber", 8344.0), 0.02)
	}

	@Test
	fun `walking does not count, and a commission rolled again starts over`() {
		pace.tick("Umber Collector", "umber", 300, mining = true)
		repeat(500) { pace.tick("Umber Collector", "umber", 300, mining = false) }
		repeat(99) { pace.tick("Umber Collector", "umber", 300, mining = true) }
		pace.tick("Umber Collector", "umber", 100, mining = true)
		assertEquals(0.5, pace.ticksPerItem("umber", 8344.0), 1e-9)
		pace.tick("Umber Collector", "umber", 1500, mining = true)
		assertEquals(0.5, pace.ticksPerItem("umber", 8344.0), 1e-9)
	}
}
