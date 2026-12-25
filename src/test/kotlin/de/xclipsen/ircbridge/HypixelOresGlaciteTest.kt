package de.xclipsen.ircbridge

import net.minecraft.SharedConstants
import net.minecraft.server.Bootstrap
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class HypixelOresGlaciteTest {
	init {
		SharedConstants.tryDetectVersion()
		Bootstrap.bootStrap()
	}

	@Test
	fun `the Glacite Tunnels count by tab list area or sidebar zone`() {
		assertTrue(HypixelOres.isGlaciteName("Glacite Tunnels"))
		assertTrue(HypixelOres.isGlaciteName("Great Glacite Lake"))
		assertTrue(HypixelOres.isGlaciteName("Glacite Mineshafts"))
		assertTrue(HypixelOres.isGlaciteName("glacite tunnels"))
	}

	@Test
	fun `the sidebar zone loses the colour codes Hypixel puts into its halves`() {
		val zone = LocationTracker.zoneFromSidebarLine("\u00a77\u23e3 \u00a7bGlacite T\u00a7bunnels")
		assertEquals("Glacite Tunnels", zone)
		assertTrue(HypixelOres.isGlaciteName(zone.orEmpty()))
		assertNull(LocationTracker.zoneFromSidebarLine("\u00a77Purse: \u00a761,234"))
	}

	@Test
	fun `other Dwarven Mines names are not the Glacite Tunnels`() {
		assertFalse(HypixelOres.isGlaciteName("Dwarven Mines"))
		assertFalse(HypixelOres.isGlaciteName("Lava Springs"))
		assertFalse(HypixelOres.isGlaciteName("Dwarven Base Camp"))
		assertFalse(HypixelOres.isGlaciteName(""))
	}

	@Test
	fun `mined Glacite and gemstones vanish, the other ores turn into bedrock`() {
		for (family in listOf("glacite", HypixelOres.GEMSTONE_PREFIX + "lime")) assertTrue(HypixelOres.leavesAir(family, IslandType.DWARVEN_MINES))
		for (family in listOf("mithril", "titanium", "umber", "tungsten")) assertFalse(HypixelOres.leavesAir(family, IslandType.DWARVEN_MINES))
		assertTrue(HypixelOres.leavesAir("mithril", IslandType.CRYSTAL_HOLLOWS))
	}
}
