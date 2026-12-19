package de.xclipsen.ircbridge

import net.minecraft.SharedConstants
import net.minecraft.server.Bootstrap
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Lore lines as the /commissions menu shows them (plain text, from a GUI scan of 2026-12-19). */
class CommissionMenuTest {
	init {
		SharedConstants.tryDetectVersion()
		Bootstrap.bootStrap()
	}

	private val description = listOf(
		"Commissions are tasks given directly",
		"by the king which give bountiful",
		"rewards.",
		"",
	)
	private val rewards = listOf(
		"",
		"Rewards",
		"- +825 HOTM Exp",
		"- 1,500 Glacite Powder",
		"- +22.5k Mining Exp",
		"- 6 Bits",
		"",
	)

	private fun lore(name: String, task: String, tail: List<String>) = description + listOf(name, task) + rewards + tail

	@Test
	fun `a commission in progress reads name and percentage`() {
		val commission = CommissionTracker.menuCommission(lore("Umber Collector", "Collect 1,500 Umber.", listOf("Progress", "70.8%")))
		assertEquals("Umber Collector", commission?.name)
		assertEquals(70.8, commission?.percent)
		assertEquals(false, commission?.done)
	}

	@Test
	fun `a commission at zero percent is not done`() {
		val commission = CommissionTracker.menuCommission(lore("Scrap Collector", "Obtain 1 Suspicious Scrap.", listOf("Progress", "0%")))
		assertEquals("Scrap Collector", commission?.name)
		assertEquals(0.0, commission?.percent)
		assertEquals(false, commission?.done)
	}

	@Test
	fun `a finished commission is done`() {
		val commission = CommissionTracker.menuCommission(lore("Corpse Looter", "Loot 2 Frozen Corpses.", listOf("COMPLETED!", "", "Click to claim rewards!")))
		assertEquals("Corpse Looter", commission?.name)
		assertTrue(commission?.done == true)
		assertEquals(100.0, commission?.percent)
	}

	@Test
	fun `an item without progress or name is not read`() {
		assertNull(CommissionTracker.menuCommission(lore("Mineshaft Explorer", "Enter 1 Mineshaft.", listOf("Progress"))))
		assertNull(CommissionTracker.menuCommission(listOf("Commissions are tasks given directly")))
	}
}
