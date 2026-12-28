package de.xclipsen.ircbridge.automation

import de.xclipsen.ircbridge.automation.travel.BlockWorld
import net.minecraft.core.component.DataComponentMap
import net.minecraft.core.component.DataComponents
import net.minecraft.nbt.CompoundTag
import net.minecraft.network.chat.Component
import net.minecraft.world.item.ItemStack
import net.minecraft.world.item.Items
import net.minecraft.world.item.component.CustomData
import net.minecraft.world.item.component.ItemLore
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** [AotvItems]: the Aspect of the Leech is what transmits in the Rift, and is no AOTV. */
class AotvItemsTest {
	@Suppress("DEPRECATION")
	@BeforeTest
	fun boot() {
		BlockWorld.boot()
		Items.DIAMOND_SHOVEL.builtInRegistryHolder().let { if (!it.areComponentsBound()) it.bindComponents(DataComponentMap.EMPTY) }
	}

	private fun item(id: String, vararg lore: String, tuned: Int = 0): ItemStack = ItemStack(Items.DIAMOND_SHOVEL).also { stack ->
		stack.set(DataComponents.CUSTOM_DATA, CustomData.of(CompoundTag().apply {
			putString("id", id)
			if (tuned > 0) putInt("tuned_transmission", tuned)
		}))
		stack.set(DataComponents.LORE, ItemLore(lore.map { Component.literal(it) }))
	}

	@Test
	fun `every tier of the leech goes as far and costs as much as it does`() {
		for ((tier, range, mana) in listOf(Triple(1, 3.0, 60), Triple(2, 4.0, 60), Triple(3, 5.0, 50))) {
			val stack = item("ASPECT_OF_THE_LEECH_$tier")
			val leech = assertNotNull(AotvItems.leech(6, stack))
			assertEquals(6, leech.slot)
			assertFalse(leech.etherwarp)
			assertEquals(range, leech.transmissionRange)
			assertEquals(range, AotvItems.transmissionRange(stack))
			assertEquals(mana, leech.transmissionManaCost)
			assertTrue(AotvItems.transmits(stack))
			// Everything that asks for an AOTV gets none: the Leech does nothing outside the Rift, and has no etherwarp.
			assertFalse(AotvItems.isAotv(stack))
			assertFalse(AotvItems.hasEtherwarp(stack))
		}
	}

	@Test
	fun `the cost is the one its lore shows`() {
		val stack = item("ASPECT_OF_THE_LEECH_2", "Ability: Weird Transmission  RIGHT CLICK", "Teleport 4 blocks ahead.", "Mana Cost: 45")
		assertEquals(45, assertNotNull(AotvItems.leech(0, stack)).transmissionManaCost)
	}

	@Test
	fun `an AOTV and other items are no leech`() {
		val aotv = item("ASPECT_OF_THE_VOID", tuned = 4)
		assertTrue(AotvItems.isAotv(aotv) && AotvItems.transmits(aotv))
		assertNull(AotvItems.leech(0, aotv))
		assertEquals(12.0, AotvItems.transmissionRange(aotv))
		for (id in listOf("ASPECT_OF_THE_LEECH_4", "ASPECT_OF_THE_LEECH", "ASPECT_OF_THE_DRAGON", "")) assertFalse(AotvItems.transmits(item(id)), id)
		assertFalse(AotvItems.transmits(ItemStack.EMPTY))
	}
}
