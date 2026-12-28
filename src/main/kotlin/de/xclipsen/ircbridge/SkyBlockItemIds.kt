package de.xclipsen.ircbridge

import com.google.gson.JsonParser
import net.minecraft.core.component.DataComponents
import net.minecraft.nbt.CompoundTag
import net.minecraft.world.item.ItemStack
import java.util.Locale
import kotlin.jvm.optionals.getOrNull

/** SkyBlock item IDs, read from an item's custom data ("id", e.g. "ROYAL_PIGEON"). */
object SkyBlockItemIds {
	const val ROYAL_PIGEON = "ROYAL_PIGEON"
	private val PET_RARITIES = listOf("COMMON", "UNCOMMON", "RARE", "EPIC", "LEGENDARY", "MYTHIC")

	/** The SkyBlock ID of [stack], or "" for an empty stack or an item without one. Copies the custom data: not per frame. */
	fun of(stack: ItemStack): String =
		if (stack.isEmpty) "" else stack.get(DataComponents.CUSTOM_DATA)?.copyTag()?.let(::rawId).orEmpty()

	private fun rawId(tag: CompoundTag): String = tag.getString("id").orElse("").trim()

	/**
	 * The id the mod backend's price routes know the item with this custom data by, or "" without one: a pet
	 * "BABY_YETI;4" ([petId]), a book with one enchantment "ENCHANTMENT_SMITE_6" (books are traded on the Bazaar only), a
	 * rune "MUSIC_RUNE;1", anything else its SkyBlock ID.
	 */
	fun priceId(tag: CompoundTag): String {
		val id = rawId(tag)
		return when (id) {
			"PET" -> petId(tag)
			"ENCHANTED_BOOK" -> onlyEntry(tag, "enchantments") { name, level -> "ENCHANTMENT_${name}_$level" }
			"RUNE", "UNIQUE_RUNE" -> onlyEntry(tag, "runes") { name, level -> "${name}_RUNE;$level" }
			else -> null
		} ?: id
	}

	/** "BABY_YETI;4" from a pet's custom data: its type and rarity (0 common to 5 mythic), or null. */
	fun petId(tag: CompoundTag): String? {
		val info = tag.getString("petInfo").getOrNull()?.takeUnless(String::isBlank) ?: return null
		return runCatching {
			val json = JsonParser.parseString(info).asJsonObject
			val type = json.get("type")?.asString?.uppercase(Locale.ROOT) ?: return null
			val rarity = PET_RARITIES.indexOf(json.get("tier")?.asString?.uppercase(Locale.ROOT)).takeIf { it >= 0 } ?: return null
			"$type;$rarity"
		}.getOrNull()
	}

	/** [id] of the one name and level in the compound [key] ({smite: 6}); null unless there is exactly one. */
	private fun onlyEntry(tag: CompoundTag, key: String, id: (name: String, level: Int) -> String): String? {
		val entries = tag.getCompound(key).getOrNull()?.takeIf { it.size() == 1 } ?: return null
		val name = entries.keySet().first()
		return entries.getInt(name).getOrNull()?.let { id(name.uppercase(Locale.ROOT), it) }
	}
}
