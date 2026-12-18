package de.xclipsen.testmod

import net.minecraft.ChatFormatting
import net.minecraft.core.component.DataComponents
import net.minecraft.nbt.CompoundTag
import net.minecraft.network.chat.Component
import net.minecraft.server.level.ServerPlayer
import net.minecraft.world.entity.EquipmentSlot
import net.minecraft.world.entity.EquipmentSlotGroup
import net.minecraft.world.entity.ai.attributes.AttributeModifier
import net.minecraft.world.entity.ai.attributes.Attributes
import net.minecraft.world.item.Item
import net.minecraft.world.item.ItemStack
import net.minecraft.world.item.Items
import net.minecraft.world.item.component.CustomData
import net.minecraft.world.item.component.ItemAttributeModifiers
import net.minecraft.world.item.component.ItemLore

/**
 * Hypixel-like SkyBlock items identified by their `custom_data.id`, as the real server does, and the two kits:
 *
 * | Kit | Hotbar slot 1 (index 0) | Slot 3 (index 2) | Helmet |
 * |---|---|---|---|
 * | Hideonleaf (`/hlt kit`, Galatea) | Moonglade Helix Chopper `MOONGLADE_HELIX_CHOPPER` | Aspect of the Void `ASPECT_OF_THE_VOID` | Cow Helmet `COW_HELMET` |
 * | Farm (`/hlt kit farm`, Hub) | Undead Sword `UNDEAD_SWORD` | Aspect of the Void `ASPECT_OF_THE_VOID` | unchanged |
 */
object SkyblockItems {
	const val ASPECT_OF_THE_VOID = "ASPECT_OF_THE_VOID"
	const val COW_HELMET = "COW_HELMET"
	const val HELIX_CHOPPER = "MOONGLADE_HELIX_CHOPPER"
	const val UNDEAD_SWORD = "UNDEAD_SWORD"
	const val DEFAULT_TUNED_TRANSMISSION = 4

	private const val FORAGING_SLOT = 0
	private const val AOTV_SLOT = 2

	/** Farm kit: the melee weapon in hotbar slot 1. */
	const val FARM_WEAPON_SLOT = 0

	/**
	 * Damage of one full hit with the farm kit's sword: the player's base 1 plus the sword's 9, never reduced by the
	 * attack cooldown (its attack speed is far above one hit per tick, like Hypixel's 1.8 combat). The ghouls' health is
	 * sized in these hits ([SimSettings.CRYPT_GHOUL_HITS]).
	 */
	const val FARM_WEAPON_DAMAGE = 10.0
	private const val FARM_WEAPON_ATTACK_SPEED_BONUS = 96.0

	fun skyblockId(stack: ItemStack): String =
		stack.get(DataComponents.CUSTOM_DATA)?.copyTag()?.getStringOr("id", "") ?: ""

	fun tunedTransmission(stack: ItemStack): Int =
		stack.get(DataComponents.CUSTOM_DATA)?.copyTag()?.getIntOr("tuned_transmission", 0) ?: 0

	fun hasCowHelmet(player: ServerPlayer): Boolean = skyblockId(player.getItemBySlot(EquipmentSlot.HEAD)) == COW_HELMET

	fun giveKit(player: ServerPlayer) {
		// Hypixel Speed stat from the sim settings (400 = four times the vanilla walking speed).
		SimPlayers.applySpeed(player)
		player.inventory.setItem(FORAGING_SLOT, helixChopper())
		player.inventory.setItem(AOTV_SLOT, aspectOfTheVoid())
		setHelmet(player, true)
	}

	/** Farm kit (hub world): the melee weapon in slot 1 and the AOTV in slot 3 as in the Hideonleaf kit. */
	fun giveFarmKit(player: ServerPlayer) {
		SimPlayers.applySpeed(player)
		player.inventory.setItem(FARM_WEAPON_SLOT, undeadSword())
		player.inventory.setItem(AOTV_SLOT, aspectOfTheVoid())
	}

	/** The kit of the running world (auto kit on join and respawn): the farm kit in the hub, else the Hideonleaf kit. */
	fun giveWorldKit(player: ServerPlayer) {
		if (TestWorld.isHub) giveFarmKit(player) else giveKit(player)
	}

	fun setHelmet(player: ServerPlayer, equipped: Boolean) {
		player.setItemSlot(EquipmentSlot.HEAD, if (equipped) cowHelmet() else ItemStack.EMPTY)
	}

	private fun aspectOfTheVoid(): ItemStack = item(
		Items.DIAMOND_SHOVEL,
		"Aspect of the Void",
		ChatFormatting.DARK_PURPLE,
		CompoundTag().apply {
			putString("id", ASPECT_OF_THE_VOID)
			putByte("ethermerge", 1)
			putInt("tuned_transmission", DEFAULT_TUNED_TRANSMISSION)
			// Hypixel stores enchantments in custom_data; Ultimate Wise V halves the ability mana costs.
			put("enchantments", CompoundTag().apply { putInt("ultimate_wise", 5) })
		},
		listOf(
			"§7Damage: §c+120",
			"",
			"§d§l§nUltimate Wise V",
			"§7Reduces the ability mana cost of this item by §a50%§7.",
			"",
			"§6Ability: Instant Transmission §e§lRIGHT CLICK",
			"§7Teleport §a12 blocks §7ahead of you.",
			"§8Mana Cost: §321",
			"",
			"§6Ability: Ether Transwarp §e§lSNEAK RIGHT CLICK",
			"§7Teleport to your targeted block up to §a61 blocks §7away.",
			"§8Mana Cost: §381",
			"",
			"§5§lEPIC SWORD",
		),
	)

	private fun cowHelmet(): ItemStack = item(
		Items.LEATHER_HELMET,
		"Cow Helmet",
		ChatFormatting.WHITE,
		CompoundTag().apply { putString("id", COW_HELMET) },
		listOf("§7Grants immunity to §fLevitation§7.", "", "§f§lCOMMON HELMET"),
	)

	/** Slot 1 foraging axe; the bot right-clicks Hideonleaf bullets with it. */
	private fun helixChopper(): ItemStack = item(
		Items.DIAMOND_AXE,
		"Moonglade Helix Chopper",
		ChatFormatting.GOLD,
		CompoundTag().apply { putString("id", HELIX_CHOPPER) },
		listOf("§7Sweep: §a+2", "§7Foraging Fortune: §6+50", "", "§6§lLEGENDARY AXE"),
	)

	/** Farm kit melee weapon; [FARM_WEAPON_DAMAGE] per hit with no attack cooldown. */
	private fun undeadSword(): ItemStack = item(
		Items.IRON_SWORD,
		"Undead Sword",
		ChatFormatting.WHITE,
		CompoundTag().apply { putString("id", UNDEAD_SWORD) },
		listOf(
			"§7Damage: §c+30",
			"",
			"§7Deals §a+100% §7damage to",
			"§7Skeletons, Zombies, Withers,",
			"§7and Zombie Pigmen.",
			"",
			"§f§lCOMMON SWORD",
		),
	).apply {
		set(
			DataComponents.ATTRIBUTE_MODIFIERS,
			ItemAttributeModifiers.builder()
				.add(
					Attributes.ATTACK_DAMAGE,
					AttributeModifier(Item.BASE_ATTACK_DAMAGE_ID, FARM_WEAPON_DAMAGE - 1.0, AttributeModifier.Operation.ADD_VALUE),
					EquipmentSlotGroup.MAINHAND,
				)
				.add(
					Attributes.ATTACK_SPEED,
					AttributeModifier(Item.BASE_ATTACK_SPEED_ID, FARM_WEAPON_ATTACK_SPEED_BONUS, AttributeModifier.Operation.ADD_VALUE),
					EquipmentSlotGroup.MAINHAND,
				)
				.build(),
		)
		set(DataComponents.UNBREAKABLE, net.minecraft.util.Unit.INSTANCE)
	}

	private fun item(item: Item, name: String, color: ChatFormatting, customData: CompoundTag, lore: List<String>): ItemStack {
		val stack = ItemStack(item)
		stack.set(DataComponents.CUSTOM_NAME, Component.literal(name).withStyle { it.withColor(color).withItalic(false) })
		stack.set(DataComponents.CUSTOM_DATA, CustomData.of(customData))
		stack.set(DataComponents.LORE, ItemLore(lore.map { Component.literal(it).withStyle { style -> style.withItalic(false) } }))
		if (customData.contains("enchantments")) stack.set(DataComponents.ENCHANTMENT_GLINT_OVERRIDE, true)
		return stack
	}
}
