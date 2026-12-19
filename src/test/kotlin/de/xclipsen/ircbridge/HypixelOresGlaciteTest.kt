package de.xclipsen.ircbridge

import net.minecraft.SharedConstants
import net.minecraft.server.Bootstrap
import kotlin.test.Test
import kotlin.test.assertFalse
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
	fun `other Dwarven Mines names are not the Glacite Tunnels`() {
		assertFalse(HypixelOres.isGlaciteName("Dwarven Mines"))
		assertFalse(HypixelOres.isGlaciteName("Lava Springs"))
		assertFalse(HypixelOres.isGlaciteName("Dwarven Base Camp"))
		assertFalse(HypixelOres.isGlaciteName(""))
	}
}
