package de.xclipsen.ircbridge.loot

import com.google.gson.JsonParser
import net.minecraft.client.Minecraft
import net.minecraft.core.component.DataComponents
import net.minecraft.nbt.CompoundTag
import net.minecraft.network.chat.Component
import net.minecraft.network.chat.HoverEvent
import net.minecraft.world.entity.player.Inventory
import net.minecraft.world.item.ItemStack
import net.minecraft.world.item.component.CustomData
import java.util.Locale
import kotlin.jvm.optionals.getOrNull

/**
 * The SkyBlock sidebar as plain lines (team prefix + suffix of each score). Kept small and local on purpose: when the
 * shared sidebar helper exists, [lines] can point at it.
 */
internal object LootSidebar {
	fun lines(client: Minecraft): List<String> {
		val scoreboard = client.level?.scoreboard ?: return emptyList()
		val objective = scoreboard.getDisplayObjective(net.minecraft.world.scores.DisplaySlot.SIDEBAR) ?: return emptyList()
		return scoreboard.listPlayerScores(objective).mapNotNull { entry ->
			val team = scoreboard.getPlayersTeam(entry.owner) ?: return@mapNotNull null
			LootText.clean(team.playerPrefix.string + team.playerSuffix.string, 160).takeIf(String::isNotBlank)
		}
	}
}

/** Hover texts of a chat message ("[Sacks]" keeps its item list there). */
internal object LootHover {
	fun texts(message: Component, limit: Int = 8): List<String> {
		val result = ArrayList<String>(2)
		collect(message, result, limit, 0)
		return result
	}

	private fun collect(component: Component, into: MutableList<String>, limit: Int, depth: Int) {
		if (into.size >= limit || depth > 8) return
		(component.style.hoverEvent as? HoverEvent.ShowText)?.let { into += it.value().string }
		for (sibling in component.siblings) collect(sibling, into, limit, depth + 1)
	}
}

/**
 * SkyBlock item ids of stacks (custom data "id"), as the backend's price ids: pets become "TYPE;rarity" ("BABY_YETI;4"),
 * enchanted books with one enchantment "NAME;level" ("SMITE;6"), runes "NAME_RUNE;level". Reads are cached per
 * inventory slot by the custom data instance, so unchanged slots never copy their NBT again.
 */
internal object SkyBlockItems {
	private val PET_RARITIES = listOf("COMMON", "UNCOMMON", "RARE", "EPIC", "LEGENDARY", "MYTHIC")
	private val cachedData = arrayOfNulls<CustomData>(SLOT_CACHE)
	private val cachedIds = arrayOfNulls<String>(SLOT_CACHE)

	/** Per-id counts of the whole inventory (main, hotbar, armor, offhand); stacks without a SkyBlock id are skipped. */
	fun countInventory(inventory: Inventory): Map<String, InventoryDiff.Stack> {
		val counts = HashMap<String, InventoryDiff.Stack>()
		for (slot in 0 until minOf(inventory.containerSize, SLOT_CACHE)) {
			val stack = inventory.getItem(slot)
			if (stack.isEmpty) continue
			val id = idCached(slot, stack) ?: continue
			val previous = counts[id]
			counts[id] = if (previous == null) InventoryDiff.Stack(stack.count, stack.hoverName.string)
			else InventoryDiff.Stack(previous.count + stack.count, previous.name)
		}
		return counts
	}

	fun clearCache() {
		cachedData.fill(null)
		cachedIds.fill(null)
	}

	private fun idCached(slot: Int, stack: ItemStack): String? {
		val data = stack.get(DataComponents.CUSTOM_DATA) ?: return null
		if (cachedData[slot] !== data) {
			cachedData[slot] = data
			cachedIds[slot] = id(data.copyTag())
		}
		return cachedIds[slot]
	}

	/** The price id of a SkyBlock item's custom data, else null. */
	fun id(tag: CompoundTag): String? {
		val raw = tag.getString("id").getOrNull()?.trim()?.takeIf(String::isNotEmpty) ?: return null
		val id = when (raw) {
			"PET" -> petId(tag) ?: raw
			"ENCHANTED_BOOK" -> singleEntryId(tag, "enchantments", "") ?: raw
			"RUNE", "UNIQUE_RUNE" -> singleEntryId(tag, "runes", "_RUNE") ?: raw
			else -> raw
		}
		return id.takeIf(LootTotals.ITEM_KEY::matches)
	}

	private fun petId(tag: CompoundTag): String? {
		val info = tag.getString("petInfo").getOrNull()?.takeIf { it.isNotBlank() && it.length <= 4096 } ?: return null
		return runCatching {
			val json = JsonParser.parseString(info).asJsonObject
			val type = json.get("type")?.asString?.uppercase(Locale.ROOT) ?: return null
			val tier = json.get("tier")?.asString?.uppercase(Locale.ROOT) ?: return null
			val rarity = PET_RARITIES.indexOf(tier).takeIf { it >= 0 } ?: return null
			"$type;$rarity"
		}.getOrNull()
	}

	/** "SMITE;6" from {enchantments:{smite:6}}; null unless there is exactly one entry. */
	private fun singleEntryId(tag: CompoundTag, key: String, suffix: String): String? {
		val entries = tag.getCompound(key).getOrNull() ?: return null
		if (entries.size() != 1) return null
		val name = entries.keySet().first()
		val level = entries.getInt(name).getOrNull()?.takeIf { it in 1..99 } ?: return null
		return "${name.uppercase(Locale.ROOT)}$suffix;$level"
	}

	private const val SLOT_CACHE = 64
}
