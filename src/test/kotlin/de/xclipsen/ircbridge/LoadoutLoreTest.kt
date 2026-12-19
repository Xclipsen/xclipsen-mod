package de.xclipsen.ircbridge

import kotlin.test.Test
import kotlin.test.assertEquals

class LoadoutLoreTest {
	@Test
	fun `the equip line wins`() {
		assertEquals(LoadoutLore.EQUIPPABLE, LoadoutLore.of(listOf("Armor: Shadow Assassin", "Left-click to equip!", "Right-click to edit!")))
	}

	@Test
	fun `a whole worn line marks the worn loadout`() {
		assertEquals(LoadoutLore.WORN, LoadoutLore.of(listOf("Armor: Shadow Assassin", "Currently equipped!")))
		assertEquals(LoadoutLore.WORN, LoadoutLore.of(listOf("EQUIPPED")))
		assertEquals(LoadoutLore.WORN, LoadoutLore.of(listOf(" This loadout is equipped. ")))
		assertEquals(LoadoutLore.WORN, LoadoutLore.of(listOf("Already equipped!")))
		assertEquals(LoadoutLore.WORN, LoadoutLore.of(listOf("Currently Selected!")))
		assertEquals(LoadoutLore.WORN, LoadoutLore.of(listOf("In use")))
	}

	@Test
	fun `equipped inside a longer line is not a worn loadout`() {
		assertEquals(LoadoutLore.OTHER, LoadoutLore.of(listOf("Click to save your currently equipped items!")))
		assertEquals(LoadoutLore.OTHER, LoadoutLore.of(listOf("Equipped pet: Griffin")))
		assertEquals(LoadoutLore.OTHER, LoadoutLore.of(listOf("Click to select!")))
	}

	@Test
	fun `equip line names match with a prefix on either side`() {
		assertEquals(true, LoadoutLore.namesMatch("Mining", "mining"))
		assertEquals(true, LoadoutLore.namesMatch("Mining", "Loadout 2: Mining"))
		assertEquals(true, LoadoutLore.namesMatch("Loadout 2: Mining", "Mining"))
		assertEquals(true, LoadoutLore.namesMatch("Anything", ""))
		assertEquals(false, LoadoutLore.namesMatch("Farming", "Mining"))
		assertEquals(false, LoadoutLore.namesMatch("", "Mining"))
		assertEquals(false, LoadoutLore.namesMatch("Loadout 12", "Loadout 1"))
		assertEquals(false, LoadoutLore.namesMatch("Loadout 1", "Loadout 12"))
		assertEquals(false, LoadoutLore.namesMatch("Mining 2", "Mining"))
		assertEquals(false, LoadoutLore.namesMatch("Farm Speed", "Farm"))
		assertEquals(false, LoadoutLore.namesMatch("Deep Mining", "Mining"))
		assertEquals(true, LoadoutLore.namesMatch("[3] Mining", "Mining"))
	}

	@Test
	fun `no lore is other`() {
		assertEquals(LoadoutLore.OTHER, LoadoutLore.of(emptyList()))
	}
}
