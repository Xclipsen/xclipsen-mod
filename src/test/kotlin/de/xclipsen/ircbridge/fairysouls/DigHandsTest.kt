package de.xclipsen.ircbridge.fairysouls

import de.xclipsen.ircbridge.automation.travel.BlockWorld
import net.minecraft.core.component.DataComponentMap
import net.minecraft.core.component.DataComponents
import net.minecraft.nbt.CompoundTag
import net.minecraft.network.chat.Component
import net.minecraft.world.item.Item
import net.minecraft.world.item.ItemStack
import net.minecraft.world.item.Items
import net.minecraft.world.item.component.CustomData
import net.minecraft.world.item.component.ItemLore
import net.minecraft.world.level.block.Block
import net.minecraft.world.level.block.Blocks
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** Which slot of the hotbar breaks what. */
class DigHandsTest {
	@BeforeTest
	fun boot() = BlockWorld.boot()

	@Suppress("DEPRECATION")
	private fun item(item: Item, id: String = "", vararg lore: String): ItemStack {
		item.builtInRegistryHolder().let { if (!it.areComponentsBound()) it.bindComponents(DataComponentMap.EMPTY) }
		return ItemStack(item).also { stack ->
			stack.set(DataComponents.CUSTOM_DATA, CustomData.of(CompoundTag().apply { putString("id", id) }))
			stack.set(DataComponents.LORE, ItemLore(lore.map { Component.literal(it) }))
		}
	}

	private val aotv get() = item(Items.DIAMOND_SHOVEL, "ASPECT_OF_THE_VOID", "Ability: Instant Transmission  RIGHT CLICK")
	private val sword get() = item(Items.IRON_SWORD, "HYPERION", "Ability: Wither Impact  RIGHT CLICK")
	private val drill get() = item(Items.PRISMARINE_SHARD, "TITANIUM_DRILL_4", "Breaking Power 9", "Ability: Pickobulus  RIGHT CLICK")
	private val pickaxe get() = item(Items.DIAMOND_PICKAXE, "DIAMOND_PICKAXE", "Breaking Power 4")
	private val shovel get() = item(Items.IRON_SHOVEL, "IRON_SHOVEL")

	private fun tool(block: Block, vararg hotbar: ItemStack) = DigHands.tool(hotbar.toList(), block.defaultBlockState())

	@Test
	fun `the kind that suits the block, and of several the strongest`() {
		assertEquals(3, tool(Blocks.PACKED_ICE, sword, aotv, pickaxe, drill, shovel))
		assertEquals(2, tool(Blocks.CRACKED_STONE_BRICKS, sword, aotv, pickaxe, shovel))
		assertEquals(4, tool(Blocks.GRAVEL, sword, aotv, pickaxe, drill, shovel))
		assertEquals(1, tool(Blocks.OAK_LOG, sword, item(Items.IRON_AXE, "IRON_AXE")))
	}

	@Test
	fun `never the one that teleports, nor one with an ability that is not made for mining`() {
		// The AOTV is a shovel.
		assertNull(tool(Blocks.GRAVEL, sword, aotv, pickaxe))
		assertNull(tool(Blocks.GRAVEL, item(Items.IRON_SHOVEL, "ANY_SPADE", "Ability: Echo  RIGHT CLICK")))
		assertNull(tool(Blocks.OAK_LOG, item(Items.IRON_AXE, "ANY_AXE", "Ability: Throw  LEFT CLICK")))
	}

	@Test
	fun `leaves break by hand`() {
		assertNull(tool(Blocks.JUNGLE_LEAVES, sword, aotv, pickaxe, shovel))
		assertNull(tool(Blocks.GRAVEL, ItemStack.EMPTY))
	}

	@Test
	fun `both kinds of Superboom TNT, and no other TNT`() {
		assertEquals(1, DigHands.boom(listOf(sword, item(Items.TNT, "SUPERBOOM_TNT"))))
		assertEquals(0, DigHands.boom(listOf(item(Items.TNT, "INFINITE_SUPERBOOM_TNT"))))
		assertNull(DigHands.boom(listOf(item(Items.TNT), item(Items.TNT, "TNT"), ItemStack.EMPTY)))
	}
}
