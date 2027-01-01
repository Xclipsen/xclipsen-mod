package de.xclipsen.ircbridge

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class EspSeenTargetsTest {
	private val seen = EspSeenTargets<Long>(expiryTicks = 100)

	private fun scan(tick: Int, vararg keys: Long): List<Boolean> {
		seen.startScan(tick)
		return keys.map { seen.mark("rule", it) }
	}

	@Test
	fun `a block that is still there after a long pause between two scans is not new`() {
		assertTrue(scan(0, 1L).single())
		assertFalse(scan(105, 1L).single())
		assertFalse(scan(900, 1L).single())
	}

	@Test
	fun `a target the scans missed for long is new again`() {
		scan(0, 1L, 2L)
		scan(60, 1L)
		assertFalse(scan(90, 2L).single())
		scan(200, 1L)
		assertTrue(scan(205, 2L).single())
	}

	@Test
	fun `a block that was gone in the last scan is new when it comes back long after`() {
		scan(0, 1L)
		scan(10)
		assertTrue(scan(5000, 1L).single())
	}

	@Test
	fun `rules know their own targets`() {
		scan(0, 1L)
		assertTrue(seen.mark("other", 1L))
		seen.clear()
		assertTrue(scan(1, 1L).single())
	}
}
