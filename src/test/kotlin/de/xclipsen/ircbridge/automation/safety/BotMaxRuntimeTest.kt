package de.xclipsen.ircbridge.automation.safety

import de.xclipsen.ircbridge.automation.safety.BotMaxRuntime.Decision
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class BotMaxRuntimeTest {
	private val minute = 60_000L

	@Test
	fun `no limit never stops`() {
		assertEquals(Decision.RUN, BotMaxRuntime.decide(10_000 * minute, 0, safeToStop = true))
		assertEquals(Decision.RUN, BotMaxRuntime.decide(10_000 * minute, -5, safeToStop = false))
		assertNull(BotMaxRuntime.remainingMs(5 * minute, 0))
	}

	@Test
	fun `below the limit the run goes on, safe or not`() {
		assertEquals(Decision.RUN, BotMaxRuntime.decide(30 * minute - 1, 30, safeToStop = true))
		assertEquals(Decision.RUN, BotMaxRuntime.decide(0, 30, safeToStop = false))
	}

	@Test
	fun `at the limit it stops at once when it is safe`() {
		assertEquals(Decision.STOP, BotMaxRuntime.decide(30 * minute, 30, safeToStop = true))
		assertEquals(Decision.STOP, BotMaxRuntime.decide(30 * minute + 59_999, 30, safeToStop = true))
	}

	@Test
	fun `at the limit in a risky moment it winds down until a safe moment or the grace runs out`() {
		assertEquals(Decision.WIND_DOWN, BotMaxRuntime.decide(30 * minute, 30, safeToStop = false))
		assertEquals(Decision.WIND_DOWN, BotMaxRuntime.decide(30 * minute + BotMaxRuntime.GRACE_MS - 1, 30, safeToStop = false))
		assertEquals(Decision.STOP, BotMaxRuntime.decide(30 * minute + 20_000, 30, safeToStop = true))
		assertEquals(Decision.FORCE_STOP, BotMaxRuntime.decide(30 * minute + BotMaxRuntime.GRACE_MS, 30, safeToStop = false))
		assertEquals(60_000L, BotMaxRuntime.GRACE_MS)
	}

	@Test
	fun `only standing still outside a risky state without the sneak is safe`() {
		assertTrue(BotMaxRuntime.safeToStop(busy = false, standingStill = true, sneakHeld = false))
		assertFalse(BotMaxRuntime.safeToStop(busy = true, standingStill = true, sneakHeld = false), "fight, escape, teleport ...")
		assertFalse(BotMaxRuntime.safeToStop(busy = false, standingStill = false, sneakHeld = false), "mid-air or moving")
		assertFalse(BotMaxRuntime.safeToStop(busy = false, standingStill = true, sneakHeld = true), "sneaking at an edge")
	}

	@Test
	fun `the time left counts down to zero`() {
		assertEquals(30 * minute, BotMaxRuntime.remainingMs(0, 30))
		assertEquals(12 * minute + 30_000, BotMaxRuntime.remainingMs(17 * minute + 30_000, 30))
		assertEquals(0L, BotMaxRuntime.remainingMs(31 * minute, 30))
		assertEquals("45s", BotMaxRuntime.remainingText(45_999))
		assertEquals("12m 05s", BotMaxRuntime.remainingText(12 * minute + 5_000))
		assertEquals("2h 07m", BotMaxRuntime.remainingText(127 * minute + 59_000))
		assertEquals("0s", BotMaxRuntime.remainingText(-5))
	}

	@Test
	fun `the stop reason names the limit`() {
		assertEquals("max runtime reached (90 min)", BotMaxRuntime.reason(90))
	}
}
