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
	fun `a portal belongs to the player its line names`() {
		assertTrue(MineshaftPortals.isPortalOf("§a[VIP§6+§a] Alex§a's Mineshaft Portal", "Alex"))
		assertTrue(MineshaftPortals.isPortalOf("Steve's Mineshaft Portal", "Steve"))
		assertFalse(MineshaftPortals.isPortalOf("[VIP] xSteve's Mineshaft Portal", "Steve"))
		assertFalse(MineshaftPortals.isPortalOf("[VIP] Steve's Crystal", "Steve"))
	}

	@Test
	fun `other hologram lines are no portal`() {
		assertFalse(MineshaftPortals.isPortalName("§e§lClick to enter!"))
		assertFalse(MineshaftPortals.isPortalName("Armor Stand"))
		assertFalse(MineshaftPortals.isPortalName("Glacite Mineshaft"))
	}
}
