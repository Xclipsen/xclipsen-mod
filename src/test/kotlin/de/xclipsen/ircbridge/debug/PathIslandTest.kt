package de.xclipsen.ircbridge.debug

import de.xclipsen.ircbridge.IslandType
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

/** What the name in `/xclipsen dev path island <name>` means ([islandTarget]). */
class PathIslandTest {
	@Test
	fun `an island by its name, or by the name of a warp with its place`() {
		assertEquals(IslandType.THE_END, islandTarget("the_end")?.island)
		assertNull(islandTarget("Hub")?.place)
		val camp = assertNotNull(islandTarget("basecamp"))
		assertEquals(IslandType.DWARVEN_MINES, camp.island)
		assertEquals("Glacite Tunnels, Dwarven Mines", camp.label)
		assertNull(islandTarget("unknown"))
		assertNull(islandTarget("moon"))
	}
}
