package de.xclipsen.ircbridge.automation

import net.minecraft.network.chat.Component
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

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
}
