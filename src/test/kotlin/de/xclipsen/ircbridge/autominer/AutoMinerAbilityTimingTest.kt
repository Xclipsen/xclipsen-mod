package de.xclipsen.ircbridge.autominer

import de.xclipsen.ircbridge.autominer.AutoMinerAbilityTiming.Outcome
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class AutoMinerAbilityTimingTest {
	private val margin = AutoMinerAbilityTiming.PREDICTED_READY_MARGIN_MS

	@Test
	fun `a ready the server confirmed is used at once, a predicted one only after the margin`() {
		assertTrue(AutoMinerAbilityTiming.mayUse(ready = true, confirmed = true, readySinceMs = 0L, now = 10_000L))
		assertFalse(AutoMinerAbilityTiming.mayUse(ready = true, confirmed = false, readySinceMs = 10_000L, now = 10_000L + margin - 1))
		assertTrue(AutoMinerAbilityTiming.mayUse(ready = true, confirmed = false, readySinceMs = 10_000L, now = 10_000L + margin))
		assertFalse(AutoMinerAbilityTiming.mayUse(ready = false, confirmed = true, readySinceMs = 0L, now = 10_000L))
		// A re-click the cooldown line scheduled goes at once once its time came.
		assertTrue(AutoMinerAbilityTiming.mayUse(ready = true, confirmed = false, readySinceMs = 10_000L, now = 10_000L, reclickDue = true))
	}

	@Test
	fun `only the use line counts as used, the cooldown line asks for another click`() {
		assertEquals(Outcome.USED, AutoMinerAbilityTiming.outcome(usedSinceClick = true, cooldownSeconds = null, ticksSinceClick = 3, timeoutTicks = 30))
		assertEquals(Outcome.USED, AutoMinerAbilityTiming.outcome(usedSinceClick = true, cooldownSeconds = 1.0, ticksSinceClick = 3, timeoutTicks = 30))
		assertEquals(Outcome.ON_COOLDOWN, AutoMinerAbilityTiming.outcome(usedSinceClick = false, cooldownSeconds = 1.0, ticksSinceClick = 3, timeoutTicks = 30))
		assertEquals(Outcome.WAIT, AutoMinerAbilityTiming.outcome(usedSinceClick = false, cooldownSeconds = null, ticksSinceClick = 30, timeoutTicks = 30))
		assertEquals(Outcome.FAILED, AutoMinerAbilityTiming.outcome(usedSinceClick = false, cooldownSeconds = null, ticksSinceClick = 31, timeoutTicks = 30))
	}

	@Test
	fun `the re-click comes right after the named seconds`() {
		assertEquals(2_000L + AutoMinerAbilityTiming.RECLICK_EXTRA_MS, AutoMinerAbilityTiming.reclickDelayMs(2.0))
		assertEquals(AutoMinerAbilityTiming.RECLICK_EXTRA_MS, AutoMinerAbilityTiming.reclickDelayMs(-1.0))
	}
}
