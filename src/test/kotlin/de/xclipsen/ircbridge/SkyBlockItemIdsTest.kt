package de.xclipsen.ircbridge

import net.minecraft.nbt.CompoundTag
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class SkyBlockItemIdsTest {
	private fun item(id: String, build: CompoundTag.() -> Unit = {}): CompoundTag = CompoundTag().apply {
		putString("id", id)
		build()
	}

	private fun levels(vararg entries: Pair<String, Int>): CompoundTag =
		CompoundTag().apply { for ((name, level) in entries) putInt(name, level) }

	@Test
	fun `plain items keep their id`() {
		assertEquals("ENCHANTED_BONE", SkyBlockItemIds.priceId(item("ENCHANTED_BONE")))
		assertEquals("", SkyBlockItemIds.priceId(CompoundTag()))
	}

	@Test
	fun `pets by type and rarity`() {
		val yeti = item("PET") { putString("petInfo", """{"type":"BABY_YETI","tier":"LEGENDARY","exp":0.0}""") }
		assertEquals("BABY_YETI;4", SkyBlockItemIds.petId(yeti))
		assertEquals("BABY_YETI;4", SkyBlockItemIds.priceId(yeti))
		for (broken in listOf("", "{", """{"type":"BABY_YETI"}""", """{"type":"BABY_YETI","tier":"ODD"}""")) {
			val pet = item("PET") { putString("petInfo", broken) }
			assertNull(SkyBlockItemIds.petId(pet), broken)
			assertEquals("PET", SkyBlockItemIds.priceId(pet))
		}
	}

	@Test
	fun `books with one enchantment and runes`() {
		assertEquals("ENCHANTMENT_SMITE_6", SkyBlockItemIds.priceId(item("ENCHANTED_BOOK") { put("enchantments", levels("smite" to 6)) }))
		assertEquals("ENCHANTED_BOOK", SkyBlockItemIds.priceId(item("ENCHANTED_BOOK") { put("enchantments", levels("smite" to 6, "luck" to 5)) }))
		assertEquals("MUSIC_RUNE;1", SkyBlockItemIds.priceId(item("RUNE") { put("runes", levels("MUSIC" to 1)) }))
		// Another item's enchantments do not matter.
		assertEquals("ROGUE_SWORD", SkyBlockItemIds.priceId(item("ROGUE_SWORD") { put("enchantments", levels("smite" to 6)) }))
	}
}
