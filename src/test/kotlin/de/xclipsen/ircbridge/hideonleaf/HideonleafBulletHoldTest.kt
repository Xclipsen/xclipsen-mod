package de.xclipsen.ircbridge.hideonleaf

import de.xclipsen.ircbridge.HotbarSwapGuard
import de.xclipsen.ircbridge.automation.AutomationInput
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class HideonleafBulletHoldTest {
	@AfterTest
	fun reset() {
		AutomationInput.deactivate()
	}

	@Test
	fun `a fresh throw waits for the hold delay`() {
		assertNotNull(HideonleafBulletHold.waitReason(ticksSinceThrow = 2, delayTicks = 5, shulkerDistance = 2.5, minShulkerDistance = 1.5))
		assertNull(HideonleafBulletHold.waitReason(ticksSinceThrow = 5, delayTicks = 5, shulkerDistance = 2.5, minShulkerDistance = 1.5))
	}

	@Test
	fun `no hold near the shell even after the delay`() {
		assertNotNull(HideonleafBulletHold.waitReason(ticksSinceThrow = 40, delayTicks = 5, shulkerDistance = 1.4, minShulkerDistance = 1.5))
	}

	@Test
	fun `a bullet never seen at the shell needs no delay`() {
		assertNull(HideonleafBulletHold.waitReason(ticksSinceThrow = null, delayTicks = 20, shulkerDistance = 4.0, minShulkerDistance = 1.5))
		assertNull(HideonleafBulletHold.waitReason(ticksSinceThrow = 0, delayTicks = 0, shulkerDistance = 4.0, minShulkerDistance = 1.5))
	}

	@Test
	fun `delay ms round up to whole ticks`() {
		val saved = HideonleafMacroOptions.holdDelayMs
		try {
			HideonleafMacroOptions.holdDelayMs = 0
			assertTrue(HideonleafMacroOptions.holdDelayTicks() == 0)
			HideonleafMacroOptions.holdDelayMs = 250
			assertTrue(HideonleafMacroOptions.holdDelayTicks() == 5)
			HideonleafMacroOptions.holdDelayMs = 260
			assertTrue(HideonleafMacroOptions.holdDelayTicks() == 6)
		} finally {
			HideonleafMacroOptions.holdDelayMs = saved
		}
	}

	@Test
	fun `a hold lapses one tick after its last renewal and blocks clicks while it lasts`() {
		AutomationInput.activate()
		repeat(3) { HotbarSwapGuard.onStartTick() }
		assertTrue(AutomationInput.holdUse { null })
		assertTrue(AutomationInput.isHoldingUse)
		assertFalse(AutomationInput.canClickThisTick(), "no use click on top of a held key")
		HotbarSwapGuard.onStartTick()
		assertTrue(AutomationInput.isHoldingUse, "still held in the next tick's key handling")
		HotbarSwapGuard.onStartTick()
		assertFalse(AutomationInput.isHoldingUse, "not renewed: lapsed")
		assertTrue(AutomationInput.holdUse { null })
		AutomationInput.releaseUse()
		assertFalse(AutomationInput.isHoldingUse)
	}
}
