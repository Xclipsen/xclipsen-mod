package de.xclipsen.ircbridge.hideonleaf

import de.xclipsen.ircbridge.HotbarSwapGuard
import de.xclipsen.ircbridge.automation.AutomationInput
import kotlin.random.Random
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class HideonleafBulletAttackTest {
	@AfterTest
	fun reset() {
		AutomationInput.deactivate()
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
	fun `click distance is clamped to its slider range`() {
		assertEquals(HideonleafMacroOptions.MIN_CLICK_DISTANCE, HideonleafMacroOptions.clickDistanceOf(0.5))
		assertEquals(HideonleafMacroOptions.MAX_CLICK_DISTANCE, HideonleafMacroOptions.clickDistanceOf(9.0))
		assertEquals(2.7, HideonleafMacroOptions.clickDistanceOf(2.7))
		assertEquals(HideonleafMacroOptions.DEFAULT_CLICK_DISTANCE, HideonleafMacroOptions.clickDistanceOf(Double.NaN))
	}

	@Test
	fun `every spam gap is a 6 to 8 cps gap`() {
		val random = Random(7)
		repeat(1000) {
			val gap = HideonleafBulletAttack.gapTicks(random)
			assertTrue(gap in 2.5..(20.0 / 6.0), "gap $gap")
		}
	}

	@Test
	fun `steady spam averages 6 to 8 clicks a second and never clicks two ticks in a row`() {
		val random = Random(11)
		val spam = HideonleafBulletAttack.Spam()
		val clicks = ArrayList<Long>()
		for (tick in 0L until 2000L) {
			if (spam.due(tick)) {
				clicks.add(tick)
				spam.onClick(tick, HideonleafBulletAttack.gapTicks(random))
			}
		}
		val cps = clicks.size / 100.0
		assertTrue(cps in 6.5..7.5, "cps $cps")
		assertTrue(clicks.zipWithNext().all { (a, b) -> b - a in 2L..4L }, "gaps ${clicks.zipWithNext().map { (a, b) -> b - a }.toSet()}")
	}

	@Test
	fun `after a pause the next gap counts from the click`() {
		val spam = HideonleafBulletAttack.Spam()
		assertTrue(spam.due(0))
		spam.onClick(0, 3.0)
		assertFalse(spam.due(2))
		assertTrue(spam.due(3))
		spam.onClick(50, 3.0)
		assertFalse(spam.due(52))
		assertTrue(spam.due(53))
		spam.retry(54)
		assertTrue(spam.due(54))
	}
}
