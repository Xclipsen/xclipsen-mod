package de.xclipsen.ircbridge

import net.minecraft.SharedConstants
import net.minecraft.server.Bootstrap
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class CommissionMiningFamilyTest {
	init {
		SharedConstants.tryDetectVersion()
		Bootstrap.bootStrap()
	}

	@Test
	fun `Mithril and Titanium commissions mine their ore, also the zone ones`() {
		assertEquals("mithril", CommissionTracker.miningFamily("Mithril Miner"))
		assertEquals("titanium", CommissionTracker.miningFamily("Titanium Everywhere"))
		assertEquals("titanium", CommissionTracker.miningFamily("Royal Mines Titanium"))
		assertEquals("mithril", CommissionTracker.miningFamily("Lava Springs Mithril"))
		assertEquals("mithril", CommissionTracker.miningFamily("Rampart's Quarry Mithril"))
	}

	@Test
	fun `collectors of the Glacite Tunnels mine their ore or gemstone`() {
		assertEquals("glacite", CommissionTracker.miningFamily("Glacite Collector"))
		assertEquals("umber", CommissionTracker.miningFamily("Umber Collector"))
		assertEquals("tungsten", CommissionTracker.miningFamily("Tungsten Collector"))
		assertEquals(HypixelOres.GEMSTONE_PREFIX + "orange", CommissionTracker.miningFamily("Amber Gemstone Collector"))
		assertEquals(HypixelOres.GEMSTONE_PREFIX + "black", CommissionTracker.miningFamily("Onyx Gemstone Collector"))
		assertEquals(HypixelOres.GEMSTONE_PREFIX + "blue", CommissionTracker.miningFamily("Aquamarine Gemstone Collector"))
	}

	@Test
	fun `other commissions mine nothing`() {
		for (name in listOf(
			"Goblin Slayer", "Hard Stone Miner", "Mineshaft Explorer", "Scrap Collector", "Corpse Looter", "Gemstone Collector",
			"Shiny Gemstone Collector", "Mithril Miner Extra", "Powder Ghast Puncher",
		)) {
			assertNull(CommissionTracker.miningFamily(name), name)
		}
	}

	@Test
	fun `a zone commission counts only in its zone, the others everywhere`() {
		val zoneOre = CommissionTracker.Commission("Royal Mines Titanium", 40.0, false, 10, CommissionTracker.Ore.TITANIUM, "Royal Mines", "titanium")
		val anywhere = CommissionTracker.Commission("Mithril Miner", 10.0, false, 350, CommissionTracker.Ore.MITHRIL, null, "mithril")
		assertTrue(CommissionTracker.countsIn(zoneOre, "Royal Mines"))
		assertTrue(CommissionTracker.countsIn(zoneOre, "royal mines"))
		assertFalse(CommissionTracker.countsIn(zoneOre, "Upper Mines"))
		assertFalse(CommissionTracker.countsIn(zoneOre, ""))
		assertTrue(CommissionTracker.countsIn(anywhere, "Upper Mines"))
		assertTrue(CommissionTracker.countsIn(anywhere, ""))
	}

	@Test
	fun `a commission read from the menu carries its family`() {
		val lore = listOf("Commissions are tasks given directly", "", "Umber Collector", "Collect 1,500 Umber.", "", "Progress", "70.8%")
		assertEquals("umber", CommissionTracker.menuCommission(lore)?.family)
	}
}
