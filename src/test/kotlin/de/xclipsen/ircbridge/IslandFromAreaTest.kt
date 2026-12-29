package de.xclipsen.ircbridge

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** The island by the tab list's "Area:" line, the only source while Hypixel's Mod API has not named it. */
class IslandFromAreaTest {
	@Test
	fun `the Golemforge is the old Gold Mine`() {
		assertEquals(IslandType.GOLD_MINES, LocationTracker.islandFromArea("Golemforge"))
		assertEquals(IslandType.GOLD_MINES, LocationTracker.islandFromArea("The Golemforge"))
		assertEquals(IslandType.GOLD_MINES, LocationTracker.islandFromArea("Gold Mine"))
	}

	@Test
	fun `other areas resolve as before`() {
		assertEquals(IslandType.HUB, LocationTracker.islandFromArea(" Hub "))
		assertEquals(IslandType.WINTER, LocationTracker.islandFromArea("Jerry’s Workshop"))
		assertEquals(IslandType.GALATEA, LocationTracker.islandFromArea("Moonglade Marsh"))
		assertEquals(IslandType.DWARVEN_MINES, LocationTracker.islandFromArea("Glacite Tunnels"))
		assertNull(LocationTracker.islandFromArea("Somewhere new"))
	}
}
