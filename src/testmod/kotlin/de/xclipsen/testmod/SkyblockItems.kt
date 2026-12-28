package de.xclipsen.testmod

import de.xclipsen.ircbridge.divan.DivanTools
import net.minecraft.ChatFormatting
import net.minecraft.core.component.DataComponents
import net.minecraft.nbt.CompoundTag
import net.minecraft.network.protocol.game.ClientboundSetHeldSlotPacket
import net.minecraft.network.chat.Component
import net.minecraft.server.level.ServerPlayer
import net.minecraft.world.entity.EquipmentSlot
import net.minecraft.world.item.Item
import net.minecraft.world.item.ItemStack
import net.minecraft.world.item.DyeColor
import net.minecraft.world.item.Items
import net.minecraft.world.item.component.CustomData
import net.minecraft.world.item.component.ItemLore

/** Hypixel-like SkyBlock items identified by their `custom_data.id`, as the real server does. */
object SkyblockItems {
	const val ASPECT_OF_THE_VOID = "ASPECT_OF_THE_VOID"
	const val COW_HELMET = "COW_HELMET"
	const val HELIX_CHOPPER = "MOONGLADE_HELIX_CHOPPER"
	const val MINING_DRILL = "DIVAN_DRILL"

	/** The Mithril Gourmand's drop (SkyBlock id per the item catalog). */
	const val TASTY_MITHRIL = "MITHRIL_GOURMAND"
	const val DEFAULT_TUNED_TRANSMISSION = 4
	private const val ASPECT_OF_THE_DRAGONS = "ASPECT_OF_THE_DRAGON"
	private const val LEECH_SWORD = "LEECH_SWORD"
	const val HEALING_MELON = "HEALING_MELON"
	const val HEALING_MELON_COST = 50
	const val HYPERION = "HYPERION"

	/** Of la's: with Ultimate Wise V. */
	const val WITHER_IMPACT_COST = 108
	const val WITHER_IMPACT_RANGE = 10
	const val WITHER_IMPACT_RADIUS = 6.0
	const val WITHER_IMPACT_DAMAGE = 234_005

	/** For the minibosses, and the boss of tier 5: 80 hits. */
	const val REAPER_FALCHION = "REAPER_SWORD"
	const val FALCHION_DAMAGE = 125_000
	const val FALCHION_SLOT = 4
	private val WITH_HYPERION = System.getenv("XCLIPSEN_SIM_WEAPON") == "hyperion"

	private const val FORAGING_SLOT = 0
	private const val DRILL_SLOT = 0
	private const val AOTV_SLOT = 2
	const val SWORD_SLOT = 0
	const val MELON_SLOT = 3

	fun skyblockId(stack: ItemStack): String =
		stack.get(DataComponents.CUSTOM_DATA)?.copyTag()?.getStringOr("id", "") ?: ""

	fun tunedTransmission(stack: ItemStack): Int =
		stack.get(DataComponents.CUSTOM_DATA)?.copyTag()?.getIntOr("tuned_transmission", 0) ?: 0

	fun hasCowHelmet(player: ServerPlayer): Boolean = skyblockId(player.getItemBySlot(EquipmentSlot.HEAD)) == COW_HELMET

	fun giveKit(player: ServerPlayer) {
		// Hypixel Speed stat from the sim settings (400 = four times the vanilla walking speed).
		SimPlayers.applySpeed(player)
		if (TestWorld.isDwarven) {
			giveMiningKit(player)
			return
		}
		player.inventory.setItem(FORAGING_SLOT, helixChopper())
		player.inventory.setItem(AOTV_SLOT, aspectOfTheVoid())
		setHelmet(player, true)
	}

	/** Dwarven Mines kit: the drill in the first slot (held) and the AOTV. */
	private fun giveMiningKit(player: ServerPlayer) {
		player.inventory.setItem(DRILL_SLOT, miningDrill())
		player.inventory.setItem(AOTV_SLOT, aspectOfTheVoid())
		player.inventory.setSelectedSlot(DRILL_SLOT)
		player.connection.send(ClientboundSetHeldSlotPacket(DRILL_SLOT))
	}

	/** For the mobs ([MobSimulation]): a sword, and the AOTV; in the [rift], where that does not work, the Healing Melon. */
	fun giveMobKit(player: ServerPlayer, rift: Boolean) {
		SimPlayers.applySpeed(player)
		for (slot in 0..8) player.inventory.setItem(slot, ItemStack.EMPTY)
		setHelmet(player, false)
		player.inventory.setItem(SWORD_SLOT, if (rift) leechSword() else if (WITH_HYPERION) hyperion() else aspectOfTheDragons())
		if (rift) player.inventory.setItem(MELON_SLOT, healingMelon()) else player.inventory.setItem(AOTV_SLOT, aspectOfTheVoid())
		if (!rift && SlayerSimulation.TIER > 0) player.inventory.setItem(FALCHION_SLOT, reaperFalchion())
		player.inventory.setSelectedSlot(SWORD_SLOT)
		player.connection.send(ClientboundSetHeldSlotPacket(SWORD_SLOT))
	}

	fun isMobSword(stack: ItemStack): Boolean = skyblockId(stack).let { it == ASPECT_OF_THE_DRAGONS || it == LEECH_SWORD || it == HYPERION }

	private fun reaperFalchion(): ItemStack = item(
		Items.DIAMOND_SWORD, "Reaper Falchion", ChatFormatting.DARK_PURPLE, CompoundTag().apply { putString("id", REAPER_FALCHION) },
		listOf("§7Heal §c10❤ §7per hit.", "§7Deal §a+200% §7damage to Zombies.", "", "§5§lEPIC SWORD"),
	)

	private fun hyperion(): ItemStack = item(
		Items.IRON_SWORD, "Heroic Hyperion", ChatFormatting.LIGHT_PURPLE, CompoundTag().apply { putString("id", HYPERION) },
		listOf("§6Ability: Wither Impact  §e§lRIGHT CLICK", "§7Teleport §a$WITHER_IMPACT_RANGE blocks§7 ahead of you", "§8Mana Cost: §3$WITHER_IMPACT_COST", "", "§d§lMYTHIC DUNGEON SWORD"),
	)

	private fun aspectOfTheDragons(): ItemStack = item(
		Items.DIAMOND_SWORD, "Aspect of the Dragons", ChatFormatting.GOLD, CompoundTag().apply { putString("id", ASPECT_OF_THE_DRAGONS) }, listOf("§6§lLEGENDARY SWORD"),
	)

	private fun leechSword(): ItemStack = item(
		Items.IRON_SWORD, "Leech Sword", ChatFormatting.GREEN, CompoundTag().apply { putString("id", LEECH_SWORD) }, listOf("§7Rift Damage: §5+3", "", "§a§lUNCOMMON SWORD"),
	)

	private fun healingMelon(): ItemStack = item(
		Items.MELON_SLICE, "Healing Melon", ChatFormatting.BLUE, CompoundTag().apply { putString("id", HEALING_MELON) },
		listOf("§6Ability: Succulence  §e§lRIGHT CLICK", "§7Heals for §c7❤§7.", "§8Mana Cost: §3$HEALING_MELON_COST", "", "§9§lRARE"),
	).apply {
		// It is used, not eaten.
		remove(DataComponents.FOOD)
		remove(DataComponents.CONSUMABLE)
	}

	fun tastyMithril(): ItemStack = item(
		Items.DYE.pick(DyeColor.CYAN),
		"Tasty Mithril",
		ChatFormatting.GREEN,
		CompoundTag().apply { putString("id", TASTY_MITHRIL) },
		listOf("§7Dropped by Mithril during the", "§7Mithril Gourmand.", "", "§a§lUNCOMMON"),
	)

	/**
	 * A drill like Hypixel's (a prismarine shard with "Breaking Power" in the lore, which the mod's mining features look
	 * for). The server mines with [SimSettings.MINING_SPEED], not with the lore's value.
	 */
	fun miningDrill(): ItemStack = item(
		Items.PRISMARINE_SHARD,
		"Divan's Drill",
		ChatFormatting.GOLD,
		CompoundTag().apply { putString("id", MINING_DRILL) },
		buildList {
			add("§8Breaking Power 10")
			add("")
			add("§7Mining Speed: §a+${String.format(java.util.Locale.ROOT, "%,d", SimSettings.MINING_SPEED.value)}")
			add("")
			if (SimSettings.PICKOBULUS_ABILITY.value) {
				add("§6Ability: Pickobulus  §e§lRIGHT CLICK")
				add("§7Throw your pickaxe to create an explosion mining all ores in a 3 block radius.")
				add("§8Cooldown: §a${SimSettings.PICKOBULUS_COOLDOWN.value}s")
				add("")
			}
			add("§6§lLEGENDARY DRILL")
		},
	)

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

	fun metalDetector(): ItemStack = item(
		Items.CLOCK,
		"Metal Detector",
		ChatFormatting.BLUE,
		CompoundTag().apply { putString("id", DivanTools.METAL_DETECTOR_ID) },
		listOf("§7Hold it in the Mines of Divan.", "", "§9§lRARE"),
	)

	/** One of the four tools the Keepers of the Mines of Divan take. */
	fun scavengedTool(id: String, material: String): ItemStack = item(
		Items.GOLDEN_AXE,
		"Scavenged $material Tool",
		ChatFormatting.BLUE,
		CompoundTag().apply { putString("id", id) },
		listOf("§9§lRARE"),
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

	private fun item(item: Item, name: String, color: ChatFormatting, customData: CompoundTag, lore: List<String>): ItemStack {
		val stack = ItemStack(item)
		stack.set(DataComponents.CUSTOM_NAME, Component.literal(name).withStyle { it.withColor(color).withItalic(false) })
		stack.set(DataComponents.CUSTOM_DATA, CustomData.of(customData))
		stack.set(DataComponents.LORE, ItemLore(lore.map { Component.literal(it).withStyle { style -> style.withItalic(false) } }))
		if (customData.contains("enchantments")) stack.set(DataComponents.ENCHANTMENT_GLINT_OVERRIDE, true)
		return stack
	}
}
