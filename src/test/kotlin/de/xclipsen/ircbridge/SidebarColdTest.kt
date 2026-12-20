package de.xclipsen.ircbridge

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** [LocationTracker]'s sidebar lines for the Commission Macro's way back: the Cold and the restart countdown. */
class SidebarColdTest {
	@Test
	fun `the cold line reads as a positive amount`() {
		// Hypixel's line as SkyHanni's regex tests show it: "Cold: §b-3❄", split between team prefix and suffix.
		assertEquals(3, LocationTracker.coldFromSidebarLine("Cold: §b-3❄"))
		assertEquals(87, LocationTracker.coldFromSidebarLine("§7Cold: §b-8§b7❄"))
		assertEquals(100, LocationTracker.coldFromSidebarLine("Cold: §b-100❄"))
		assertNull(LocationTracker.coldFromSidebarLine("§7⏣ §bGlacite T§bunnels"))
		assertNull(LocationTracker.coldFromSidebarLine("Heat: §c12♨"))
	}

	@Test
	fun `the restart countdown reads in seconds`() {
		assertEquals(65, LocationTracker.closingSecondsFromSidebarLine("§cServer closing: §f1:05"))
		assertEquals(9, LocationTracker.closingSecondsFromSidebarLine("Server closing: 0:09"))
		assertNull(LocationTracker.closingSecondsFromSidebarLine("§7Purse: §61,234"))
	}
}
