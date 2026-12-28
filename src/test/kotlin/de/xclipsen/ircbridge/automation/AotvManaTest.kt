package de.xclipsen.ircbridge.automation

import net.minecraft.network.chat.Component
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** [AotvMana]: what the action bar teaches, and that another account starts without it. */
class AotvManaTest {
	private fun bar(mana: Int) = AotvMana.onActionBar(Component.literal("§c1,200/1,200❤     §b$mana/1,362✎ Mana"))

	@AfterTest
	fun reset() = AotvMana.reset()

	@Test
	fun `a drop after a click is the warp's cost, forgotten on reset`() {
		bar(1000)
		AotvMana.beginCostObservation(true)
		bar(919)
		assertEquals(81, AotvMana.learnedCost(true))
		assertNull(AotvMana.learnedCost(false))
		assertEquals(919, AotvMana.currentMana())
		assertEquals(1362, AotvMana.maxMana)
		// A click whose answer never came must not teach the next account's first drop either.
		AotvMana.beginCostObservation(false)
		AotvMana.reset()
		assertNull(AotvMana.learnedCost(true))
		assertEquals(-1, AotvMana.currentMana())
		assertEquals(1.0, AotvMana.manaRegenPerTick())
		bar(800)
		assertNull(AotvMana.learnedCost(false))
	}

	@Test
	fun `a warp leaves the reserve`() {
		// Nothing shown yet: the server may say no, but it may not take what has to stay.
		assertTrue(AotvMana.affords(60))
		assertFalse(AotvMana.affords(60, reserve = 50))
		for ((mana, reserve, affords) in listOf(Triple(60, 0, true), Triple(59, 0, false), Triple(110, 50, true), Triple(109, 50, false))) {
			bar(mana)
			assertEquals(affords, AotvMana.affords(60, reserve), "$mana mana, $reserve to keep")
		}
	}

	@Test
	fun `the bar is behind a warp until it comes in again`() {
		assertFalse(AotvMana.isBehind(System.currentTimeMillis() + 1), "nothing shown at all")
		bar(100)
		assertTrue(AotvMana.isBehind(System.currentTimeMillis() + 1))
		assertFalse(AotvMana.isBehind(System.currentTimeMillis() - 1_000))
	}

	@Test
	fun `60 of 100 mana are back after half a minute`() {
		assertEquals(600.0, AotvMana.refillTicks(60), 1.0E-9)
		AotvMana.onActionBar(Component.literal("§b100/200✎ Mana"))
		assertEquals(300.0, AotvMana.refillTicks(60), 1.0E-9)
	}
}
