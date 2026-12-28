package de.xclipsen.ircbridge.mobkill

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class MobSuggestionTest {
	private fun mob(tag: String?, type: String = "zombie", armor: List<String> = emptyList(), body: MobFacts.Body = MobFacts.Body.MOB) =
		MobFacts(listOfNotNull(tag), "minecraft:$type", armor.map { "minecraft:$it" }, body)

	@Test
	fun `mobs with a health label are grouped by name, the nearest kind first`() {
		val found = MobSuggestion.of(
			listOf(
				mob("[Lv30] Crypt Ghoul 2,000/2,000❤") to 12.0,
				mob("[Lv60] Golden Ghoul 45k/45k❤") to 9.0,
				mob("[Lv30] Crypt Ghoul 150/2,000❤") to 4.5,
			),
		)
		assertEquals(listOf("Crypt Ghoul", "Golden Ghoul"), found.map { it.label })
		assertEquals(listOf(2, 1), found.map { it.count })
		assertEquals(4.5, found[0].distance)
		assertEquals("Crypt Ghoul", found[0].rule.name)
		assertEquals("", found[0].rule.entityTypeId, "the name is enough")
	}

	@Test
	fun `a mob without a label goes by its type and what it wears`() {
		val found = MobSuggestion.of(
			listOf(
				mob(null, "zombie", listOf("golden_helmet", "golden_boots")) to 3.0,
				mob(null, "zombie") to 5.0,
				mob(null, "cave_spider") to 7.0,
			),
		)
		assertEquals(listOf("zombie in golden armor", "zombie", "cave spider"), found.map { it.label })
		assertEquals("minecraft:zombie", found[0].rule.entityTypeId)
		assertEquals(MobArmor.GOLDEN, found[0].rule.armor)
		assertEquals(MobArmor.ANY, found[1].rule.armor)
	}

	@Test
	fun `every suggestion is an entry for the mob it came from`() {
		val mobs = listOf(
			mob("[Lv30] ☠ Crypt Ghoul 2,000/2,000❤"), mob(null, "zombie", listOf("iron_chestplate")), mob("Splatter 1❤", "armor_stand", body = MobFacts.Body.ARMOR_STAND),
			mob("[Lv12] Fledgling 5/5❤", "player", body = MobFacts.Body.PLAYER_SHAPED),
		)
		for (facts in mobs) assertEquals(null, MobMatcher.mismatch(MobSuggestion.of(listOf(facts to 1.0)).single().rule, facts))
	}

	@Test
	fun `townspeople and decoration are none`() {
		val found = MobSuggestion.of(
			listOf(
				mob("CLICK", "villager") to 2.0,
				mob("Bartender", "player", body = MobFacts.Body.PLAYER_SHAPED) to 2.0,
				mob(null, "player", body = MobFacts.Body.PLAYER_SHAPED) to 2.0,
				mob("Fountain", "armor_stand", body = MobFacts.Body.ARMOR_STAND) to 2.0,
			),
		)
		assertTrue(found.isEmpty(), found.joinToString { it.label })
	}

	@Test
	fun `at most a screenful`() {
		val found = MobSuggestion.of(List(40) { mob("[Lv1] Mob $it 5/5❤") to 40.0 - it })
		assertEquals(MobSuggestion.MAX, found.size)
		assertEquals("Mob 39", found.first().label)
	}
}
