package de.xclipsen.ircbridge

import net.minecraft.SharedConstants
import net.minecraft.server.Bootstrap
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Portal names as a world scan in the Glacite Tunnels showed them (2026-12-19). */
class MineshaftPortalsTest {
	init {
		SharedConstants.tryDetectVersion()
		Bootstrap.bootStrap()
	}

	@Test
	fun `a portal's name line counts, with rank and colour codes`() {
		assertTrue(MineshaftPortals.isPortalName("[VIP+] DrPP's Mineshaft Portal"))
		assertTrue(MineshaftPortals.isPortalName("§a[VIP§6+§a] DrPP§a's Mineshaft Portal"))
		assertTrue(MineshaftPortals.isPortalName("Steve's Mineshaft Portal"))
	}

	@Test
	fun `other hologram lines are no portal`() {
		assertFalse(MineshaftPortals.isPortalName("§e§lClick to enter!"))
		assertFalse(MineshaftPortals.isPortalName("Armor Stand"))
		assertFalse(MineshaftPortals.isPortalName("Glacite Mineshaft"))
	}
}
