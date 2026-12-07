package de.xclipsen.ircbridge.hideonleaf

import de.xclipsen.ircbridge.hideonleaf.HideonleafMaxRuntime.Decision
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class HideonleafMaxRuntimeTest {
	private val minute = 60_000L

	@Test
	fun `no limit never stops`() {
		assertEquals(Decision.RUN, HideonleafMaxRuntime.decide(10_000 * minute, 0, safeToStop = true))
		assertEquals(Decision.RUN, HideonleafMaxRuntime.decide(10_000 * minute, -5, safeToStop = false))
		assertNull(HideonleafMaxRuntime.remainingMs(5 * minute, 0))
	}

	@Test
	fun `below the limit the run goes on, safe or not`() {
		assertEquals(Decision.RUN, HideonleafMaxRuntime.decide(30 * minute - 1, 30, safeToStop = true))
		assertEquals(Decision.RUN, HideonleafMaxRuntime.decide(0, 30, safeToStop = false))
	}

	@Test
	fun `at the limit it stops at once when it is safe`() {
		assertEquals(Decision.STOP, HideonleafMaxRuntime.decide(30 * minute, 30, safeToStop = true))
		assertEquals(Decision.STOP, HideonleafMaxRuntime.decide(30 * minute + 59_999, 30, safeToStop = true))
	}

	@Test
	fun `at the limit in a risky moment it winds down until a safe moment or the grace runs out`() {
		assertEquals(Decision.WIND_DOWN, HideonleafMaxRuntime.decide(30 * minute, 30, safeToStop = false))
		assertEquals(Decision.WIND_DOWN, HideonleafMaxRuntime.decide(30 * minute + HideonleafMaxRuntime.GRACE_MS - 1, 30, safeToStop = false))
		assertEquals(Decision.STOP, HideonleafMaxRuntime.decide(30 * minute + 20_000, 30, safeToStop = true))
		assertEquals(Decision.FORCE_STOP, HideonleafMaxRuntime.decide(30 * minute + HideonleafMaxRuntime.GRACE_MS, 30, safeToStop = false))
		assertEquals(60_000L, HideonleafMaxRuntime.GRACE_MS)
	}

	@Test
	fun `only standing still outside a risky state without the sneak is safe`() {
		assertTrue(HideonleafMaxRuntime.safeToStop(busy = false, standingStill = true, sneakHeld = false))
		assertFalse(HideonleafMaxRuntime.safeToStop(busy = true, standingStill = true, sneakHeld = false), "fight, escape, teleport ...")
		assertFalse(HideonleafMaxRuntime.safeToStop(busy = false, standingStill = false, sneakHeld = false), "mid-air or moving")
		assertFalse(HideonleafMaxRuntime.safeToStop(busy = false, standingStill = true, sneakHeld = true), "sneaking at an edge")
	}

	@Test
	fun `the time left counts down to zero`() {
		assertEquals(30 * minute, HideonleafMaxRuntime.remainingMs(0, 30))
		assertEquals(12 * minute + 30_000, HideonleafMaxRuntime.remainingMs(17 * minute + 30_000, 30))
		assertEquals(0L, HideonleafMaxRuntime.remainingMs(31 * minute, 30))
		assertEquals("45s", HideonleafMaxRuntime.remainingText(45_999))
		assertEquals("12m 05s", HideonleafMaxRuntime.remainingText(12 * minute + 5_000))
		assertEquals("2h 07m", HideonleafMaxRuntime.remainingText(127 * minute + 59_000))
		assertEquals("0s", HideonleafMaxRuntime.remainingText(-5))
	}

	@Test
	fun `the stop reason names the limit`() {
		assertEquals("max runtime reached (90 min)", HideonleafMaxRuntime.reason(90))
	}
}
