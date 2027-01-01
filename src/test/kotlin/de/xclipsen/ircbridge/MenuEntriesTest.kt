package de.xclipsen.ircbridge

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class MenuEntriesTest {
	private fun names(config: BridgeConfig) = ModuleFavorites.of(config).map { it.name }

	@Test
	fun `favorites keep the order they were put in`() {
		val (first, second, third) = ConfigSection.entries
		val config = BridgeConfig()
		assertTrue(ModuleFavorites.toggle(config, first))
		ModuleFavorites.place(config, second, before = first)
		ModuleFavorites.place(config, third, before = null)
		assertEquals(listOf(second.name, first.name, third.name), names(config))
		ModuleFavorites.place(config, third, before = first)
		ModuleFavorites.place(config, third, before = third)
		assertEquals(listOf(second.name, third.name, first.name), names(config))
		assertFalse(ModuleFavorites.toggle(config, third))
		assertEquals(listOf(second.name, first.name), names(config))
	}

	@Test
	fun `normalize drops unknown and doubled modules, and a copy has a list of its own`() {
		val name = ConfigSection.entries.first().name
		assertEquals(listOf(name), ModuleFavorites.normalize(listOf(name.lowercase(), null, "gone", name)))
		assertEquals(emptyList<String>(), ModuleFavorites.normalize(null))
		val config = BridgeConfig().also { it.menuFavorites += name }
		config.copy().menuFavorites.clear()
		assertEquals(listOf(name), config.menuFavorites)
	}

	@Test
	fun `the search finds entries of the other tabs, those that start with it first`() {
		val config = BridgeConfig()
		config.waypointGroups = mutableListOf(
			XclipsenWaypointGroup().also { group ->
				group.name = "Mining spots"
				group.waypoints = mutableListOf(XclipsenWaypoint().also { it.name = "Old gold" }, XclipsenWaypoint().also { it.name = "" })
			},
		)
		config.espRules = mutableListOf(EspRule().also { it.name = "Gold Goblin" })
		config.activityProfiles = mutableListOf(ActivityProfile().also { it.name = "Dungeons" })
		val all = MenuEntries.all(config, emptyList())
		val gold = MenuEntries.find(all, " gold ")
		assertEquals(listOf("Gold Goblin", "Old gold"), gold.map { it.name })
		assertEquals("0:0", gold.last().key)
		assertEquals(config.espRules.single().id, gold.first().key)
		assertEquals(listOf("0:-1"), MenuEntries.find(all, "mining spots").map { it.key })
		assertEquals(listOf(XclipsenMenuTab.PROFILES), MenuEntries.find(all, "dungeons").map { it.tab })
		assertEquals(emptyList<MenuEntry>(), MenuEntries.find(all, "  "))
	}
}
