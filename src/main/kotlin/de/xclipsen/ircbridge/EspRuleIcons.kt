package de.xclipsen.ircbridge

import net.minecraft.client.Minecraft
import net.minecraft.core.registries.BuiltInRegistries
import net.minecraft.resources.Identifier
import net.minecraft.world.item.Item
import net.minecraft.world.item.ItemStack
import net.minecraft.world.item.Items
import net.minecraft.world.item.SpawnEggItem

/** The item that stands for an ESP target in the editor's lists, cached per target. */
internal class EspRuleIcons {
	private val cache = HashMap<String, ItemStack>()

	fun of(rule: EspRule): ItemStack? = of(rule.kind(), rule.filterValue)

	/** Null outside a world: item stacks need the components a world binds (e.g. on the title screen through Mod Menu). */
	fun of(kind: EspTargetKind, filter: String): ItemStack? {
		if (Minecraft.getInstance().level == null) return null
		val key = "${kind.name}|$filter"
		cache[key]?.let { return it }
		if (cache.size >= MAX_CACHED) cache.clear()
		return resolve(kind, filter).also { cache[key] = it }
	}

	private fun resolve(kind: EspTargetKind, filter: String): ItemStack {
		if (kind == EspTargetKind.SKIN) return if (EspSkins.isTextureId(filter)) EspSkins.headStack(filter) else ItemStack(kindItem(kind))
		if (kind == EspTargetKind.LOOKS_LIKE) return EspLook.parse(filter)?.let { EspLooks.icon(it) } ?: ItemStack(kindItem(kind))
		val id = Identifier.tryParse(filter)
		val item: Item? = when (kind) {
			EspTargetKind.HYPIXEL_MOB -> EspHypixelMobGroup.fromId(filter)?.let(::groupItem)
			EspTargetKind.MOB -> id?.takeIf(BuiltInRegistries.ENTITY_TYPE::containsKey)
				?.let { SpawnEggItem.byId(BuiltInRegistries.ENTITY_TYPE.getValue(it)).map { holder -> holder.value() }.orElse(null) }
			EspTargetKind.DROPPED_ITEM -> id?.takeIf(BuiltInRegistries.ITEM::containsKey)?.let { BuiltInRegistries.ITEM.getValue(it) }
			EspTargetKind.BLOCK -> id?.takeIf(BuiltInRegistries.BLOCK::containsKey)?.let { BuiltInRegistries.BLOCK.getValue(it).asItem() }
			EspTargetKind.DISPLAY -> id?.let {
				when {
					BuiltInRegistries.ITEM.containsKey(it) -> BuiltInRegistries.ITEM.getValue(it)
					BuiltInRegistries.BLOCK.containsKey(it) -> BuiltInRegistries.BLOCK.getValue(it).asItem()
					else -> null
				}
			}
			else -> null
		}
		return ItemStack(item?.takeIf { it != Items.AIR } ?: kindItem(kind))
	}

	private fun kindItem(kind: EspTargetKind): Item = when (kind.canonical()) {
		EspTargetKind.HYPIXEL_MOB -> Items.NETHER_STAR
		EspTargetKind.NAME -> Items.NAME_TAG
		EspTargetKind.MOB -> Items.ZOMBIE_HEAD
		EspTargetKind.PLAYER -> Items.PLAYER_HEAD
		EspTargetKind.DROPPED_ITEM -> Items.DIAMOND
		EspTargetKind.BLOCK -> Items.GRASS_BLOCK
		EspTargetKind.SKIN -> Items.PAINTING
		EspTargetKind.LOOKS_LIKE -> Items.SPYGLASS
		else -> Items.ITEM_FRAME
	}

	private fun groupItem(group: EspHypixelMobGroup): Item = when (group) {
		EspHypixelMobGroup.GOBLIN -> Items.GOLD_NUGGET
		EspHypixelMobGroup.PESTS -> Items.SILVERFISH_SPAWN_EGG
	}

	private companion object {
		const val MAX_CACHED = 512
	}
}
