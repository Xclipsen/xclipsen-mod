package de.xclipsen.ircbridge.mobkill

import de.xclipsen.ircbridge.automation.AotvMana
import de.xclipsen.ircbridge.automation.travel.cross.blank
import de.xclipsen.ircbridge.mobkill.MobHealer.State
import net.minecraft.SharedConstants
import net.minecraft.client.Minecraft
import net.minecraft.client.player.LocalPlayer
import net.minecraft.core.component.DataComponentMap
import net.minecraft.core.component.DataComponents
import net.minecraft.nbt.CompoundTag
import net.minecraft.network.chat.Component
import net.minecraft.server.Bootstrap
import net.minecraft.world.entity.EntityEquipment
import net.minecraft.world.entity.LivingEntity
import net.minecraft.world.entity.ai.attributes.AttributeMap
import net.minecraft.world.entity.player.Inventory
import net.minecraft.world.entity.player.Player
import net.minecraft.world.item.Item
import net.minecraft.world.item.ItemStack
import net.minecraft.world.item.Items
import net.minecraft.world.item.component.CustomData
import net.minecraft.world.item.component.ItemLore
import kotlin.test.Test
import kotlin.test.assertEquals

/** What the healer says before it clicks; whether the click heals only the game can show. */
class MobHealerTest {
	init {
		SharedConstants.tryDetectVersion()
		Bootstrap.bootStrap()
	}

	private val client = blank<Minecraft>()
	private val player = HurtPlayer.create()
	private val healer = MobHealer()

	private fun start(slot: Int = MELON_SLOT) = healer.start(player, slot)

	private fun tick(slot: Int = MELON_SLOT, below: Double = 0.5): State = healer.tick(client, player, slot, below)

	private fun mana(now: Int) = AotvMana.onActionBar(Component.literal("20/20❤     $now/500✎ Mana"))

	@Test
	fun `it heals once the health is below the share`() {
		player.inventory.setItem(MELON_SLOT, item("HEALING_MELON"))
		mana(500)
		start()
		player.hearts = 20.0f
		assertEquals(State.FINE, tick())
		assertEquals(State.FINE, tick(below = 1.0), "nothing to heal")
		player.hearts = 10.5f
		assertEquals(State.FINE, tick())
		player.hearts = 10.0f
		assertEquals(State.BUSY, tick())
	}

	@Test
	fun `without a heal item in the settings the health does not matter`() {
		start(slot = -1)
		player.hearts = 1.0f
		assertEquals(State.FINE, tick(slot = -1))
	}

	@Test
	fun `an item that is used up or gone`() {
		player.inventory.setItem(MELON_SLOT, item("HEALING_MELON"))
		mana(500)
		start()
		player.hearts = 4.0f
		player.inventory.setItem(MELON_SLOT, ItemStack.EMPTY)
		player.hearts = 20.0f
		assertEquals(State.FINE, tick(), "only once it is needed")
		player.hearts = 4.0f
		assertEquals(State.NO_ITEM, tick())
		player.inventory.setItem(MELON_SLOT, item("ROGUE_SWORD"))
		assertEquals(State.NO_ITEM, tick(), "another item came into its slot")
	}

	@Test
	fun `without the mana for the item it says so`() {
		player.inventory.setItem(MELON_SLOT, item("HEALING_MELON"))
		player.hearts = 4.0f
		start()
		mana(MobHealer.DEFAULT_MANA - 1)
		assertEquals(State.NO_MANA, tick())
		mana(MobHealer.DEFAULT_MANA)
		assertEquals(State.BUSY, tick())
		player.inventory.setItem(MELON_SLOT, item("HEALING_MELON", "Ability: Heal  RIGHT CLICK", "Mana Cost: 120"))
		assertEquals(State.NO_MANA, tick())
	}

	@Test
	fun `the mana an item takes`() {
		assertEquals(50, MobHealer.manaCost(item("HEALING_MELON")))
		assertEquals(80, MobHealer.manaCost(item("WAND", "Heals 60/s for 7s.", "Mana Cost: 80", "Cooldown: 1s")))
		assertEquals(1_200, MobHealer.manaCost(item("WAND", "Mana Cost: 1,200")))
		player.inventory.setItem(MELON_SLOT, item("WAND", "Mana Cost: 80"))
		start()
		assertEquals(80, healer.cost, "what a warp must leave")
		start(slot = -1)
		assertEquals(0, healer.cost, "no heal item, nothing to keep")
	}

	private fun item(id: String, vararg lore: String): ItemStack = ItemStack(bound(Items.PAPER)).also { stack ->
		stack.set(DataComponents.CUSTOM_DATA, CustomData.of(CompoundTag().apply { putString("id", id) }))
		if (lore.isNotEmpty()) stack.set(DataComponents.LORE, ItemLore(lore.map { Component.literal(it) }))
	}

	/** A server's data gives items their components; the healer needs none of them. */
	@Suppress("DEPRECATION")
	private fun bound(item: Item): Item = item.also { if (!it.builtInRegistryHolder().areComponentsBound()) it.builtInRegistryHolder().bindComponents(DataComponentMap.EMPTY) }

	private companion object {
		const val MELON_SLOT = 3
	}
}

/** A player that was never constructed, with the health and the inventory the healer reads (as the cross walk's `CrossPlayer`). */
private class HurtPlayer private constructor() : LocalPlayer(none(), none(), none(), none(), none(), none(), false, none(), none()) {
	var hearts = 20.0f

	override fun getHealth(): Float = hearts

	companion object {
		@Suppress("UNCHECKED_CAST")
		private fun <T> none(): T = null as T

		fun create(): HurtPlayer = blank<HurtPlayer>().also {
			put(it, LivingEntity::class.java, "attributes", AttributeMap(createAttributes().build()))
			put(it, Player::class.java, "inventory", Inventory(it, EntityEquipment()))
			it.hearts = 20.0f
		}

		private fun put(target: Any, owner: Class<*>, field: String, value: Any?) = owner.getDeclaredField(field).apply { isAccessible = true }.set(target, value)
	}
}
