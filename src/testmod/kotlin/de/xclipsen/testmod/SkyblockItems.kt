package de.xclipsen.testmod

import net.minecraft.ChatFormatting
import net.minecraft.core.component.DataComponents
import net.minecraft.nbt.CompoundTag
import net.minecraft.network.chat.Component
import net.minecraft.server.level.ServerPlayer
import net.minecraft.world.entity.EquipmentSlot
import net.minecraft.world.item.Item
import net.minecraft.world.item.ItemStack
import net.minecraft.world.item.Items
import net.minecraft.world.item.component.CustomData
import net.minecraft.world.item.component.ItemLore

/** Hypixel-like SkyBlock items identified by their `custom_data.id`, as the real server does. */
object SkyblockItems {
	const val ASPECT_OF_THE_VOID = "ASPECT_OF_THE_VOID"
	const val COW_HELMET = "COW_HELMET"
	const val HELIX_CHOPPER = "MOONGLADE_HELIX_CHOPPER"

	/** Sim-only: the Nether Star that opens [SimMenu]. */
	const val SIM_MENU = "XCLIPSEN_SIM_MENU"
	const val DEFAULT_TUNED_TRANSMISSION = 4

	private const val FORAGING_SLOT = 0
	private const val AOTV_SLOT = 2
	private const val SIM_MENU_SLOT = 8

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
		player.inventory.setItem(SIM_MENU_SLOT, simMenuStar())
		setHelmet(player, true)
	}

	/** The settings star stays reachable without the kit: put into slot 9 (or anywhere free) when it is missing. */
	fun ensureSimMenuStar(player: ServerPlayer) {
		val inventory = player.inventory
		if ((0 until inventory.containerSize).any { skyblockId(inventory.getItem(it)) == SIM_MENU }) return
		if (inventory.getItem(SIM_MENU_SLOT).isEmpty) inventory.setItem(SIM_MENU_SLOT, simMenuStar()) else inventory.add(simMenuStar())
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
	private fun simMenuStar(): ItemStack = item(
		Items.NETHER_STAR,
		"Sim Settings",
		ChatFormatting.GREEN,
		CompoundTag().apply { putString("id", SIM_MENU) },
		listOf("§7Speed, Jump Boost, flight, trees,", "§7time and more for the test world.", "", "§eRight-click to open"),
	)

	private fun helixChopper(): ItemStack = item(
		Items.DIAMOND_AXE,
		"Moonglade Helix Chopper",
		ChatFormatting.GOLD,
		CompoundTag().apply { putString("id", HELIX_CHOPPER) },
		listOf("§7Sweep: §a+2", "§7Foraging Fortune: §6+50", "", "§6§lLEGENDARY AXE"),
	)

	private fun item(item: Item, name: String, color: ChatFormatting, customData: CompoundTag, lore: List<String>): ItemStack {
		val stack = ItemStack(item)
		stack.set(DataComponents.CUSTOM_NAME, Component.literal(name).withStyle { it.withColor(color).withItalic(false) })
		stack.set(DataComponents.CUSTOM_DATA, CustomData.of(customData))
		stack.set(DataComponents.LORE, ItemLore(lore.map { Component.literal(it).withStyle { style -> style.withItalic(false) } }))
		if (customData.contains("enchantments")) stack.set(DataComponents.ENCHANTMENT_GLINT_OVERRIDE, true)
		return stack
	}
}
