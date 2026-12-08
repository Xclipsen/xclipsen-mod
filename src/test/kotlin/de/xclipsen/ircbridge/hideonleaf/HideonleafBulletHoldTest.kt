package de.xclipsen.ircbridge.hideonleaf

import de.xclipsen.ircbridge.HotbarSwapGuard
import de.xclipsen.ircbridge.automation.AutomationInput
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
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
	fun `no latch without a bullet`() {
		assertNotNull(HideonleafBulletHold.latchReason(shulkerDistance = null, holdDistance = 1.5))
	}

	@Test
	fun `a bullet still near the shell does not latch the hold`() {
		assertNotNull(HideonleafBulletHold.latchReason(shulkerDistance = 0.4, holdDistance = 1.5))
		assertNotNull(HideonleafBulletHold.latchReason(shulkerDistance = 1.49, holdDistance = 1.5))
	}

	@Test
	fun `the hold latches from the hold distance on`() {
		assertNull(HideonleafBulletHold.latchReason(shulkerDistance = 1.5, holdDistance = 1.5))
		assertNull(HideonleafBulletHold.latchReason(shulkerDistance = 6.0, holdDistance = 1.5))
		assertNotNull(HideonleafBulletHold.latchReason(shulkerDistance = 3.0, holdDistance = 4.0))
	}

	@Test
	fun `hold distance is kept within the slider range`() {
		assertEquals(HideonleafMacroOptions.MIN_HOLD_DISTANCE, HideonleafMacroOptions.holdDistanceOf(0.0))
		assertEquals(HideonleafMacroOptions.MAX_HOLD_DISTANCE, HideonleafMacroOptions.holdDistanceOf(9.0))
		assertEquals(2.3, HideonleafMacroOptions.holdDistanceOf(2.3))
		assertEquals(HideonleafMacroOptions.DEFAULT_HOLD_DISTANCE, HideonleafMacroOptions.holdDistanceOf(Double.NaN))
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

	@Test
	fun `fight distance is clamped to its slider range`() {
		assertEquals(HideonleafMacroOptions.MIN_FIGHT_DISTANCE, HideonleafMacroOptions.fightDistanceOf(1.0))
		assertEquals(HideonleafMacroOptions.MAX_FIGHT_DISTANCE, HideonleafMacroOptions.fightDistanceOf(20.0))
		assertEquals(7.2, HideonleafMacroOptions.fightDistanceOf(7.2))
		assertEquals(HideonleafMacroOptions.DEFAULT_FIGHT_DISTANCE, HideonleafMacroOptions.fightDistanceOf(Double.NaN))
	}
}
