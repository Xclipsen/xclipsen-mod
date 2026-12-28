package de.xclipsen.ircbridge.mobkill

import de.xclipsen.ircbridge.EspNameMatchMode
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

class MobMatcherTest {
	private val golden = listOf("minecraft:golden_helmet", "minecraft:golden_chestplate")

	private fun zombie(tag: String?, armor: List<String> = emptyList()) = MobFacts(listOfNotNull(tag), "minecraft:zombie", armor)

	private fun rule(change: MobKillingRule.() -> Unit) = MobKillingRule().apply(change)

	private fun matches(rule: MobKillingRule, facts: MobFacts) = MobMatcher.mismatch(rule, facts) == null

	@Test
	fun `a name matches the label without level, colours, symbols and health`() {
		val ghoul = zombie("§8[§7Lv30§8] §c☠ §cCrypt Ghoul §a1,200§f/§a2,000§c❤")
		assertEquals("Crypt Ghoul", ghoul.displayName)
		assertEquals(1_200.0, ghoul.nametag?.health)
		assertTrue(matches(MobKillingRule.named("crypt ghoul"), ghoul), "upper and lower case count the same")
		assertTrue(matches(MobKillingRule.named("  Ghoul "), ghoul))
		assertEquals("'Crypt Ghoul' is not 'Zealot'", MobMatcher.mismatch(MobKillingRule.named("Zealot"), ghoul))
		assertNotNull(MobMatcher.mismatch(MobKillingRule.named("2,000"), ghoul), "the health is no part of the name")
		assertNotNull(MobMatcher.mismatch(MobKillingRule.named("Lv30"), ghoul), "nor is the level")
	}

	@Test
	fun `the name modes`() {
		val ghoul = zombie("[Lv30] Crypt Ghoul 2,000/2,000❤")
		fun fits(name: String, mode: EspNameMatchMode?) = matches(MobKillingRule.named(name).also { it.nameMatchMode = mode }, ghoul)
		assertTrue(fits("ghoul", EspNameMatchMode.CONTAINS))
		assertTrue(fits("CRYPT", EspNameMatchMode.STARTS_WITH))
		assertTrue(!fits("ghoul", EspNameMatchMode.STARTS_WITH))
		assertTrue(fits("crypt ghoul", EspNameMatchMode.EXACT))
		assertTrue(!fits("crypt", EspNameMatchMode.EXACT))
		assertTrue(fits("ghoul", null), "a config without the mode reads as Contains")
	}

	@Test
	fun `every label above the mob counts, and its health is the mob's`() {
		val boss = MobFacts(listOf("Revenant Horror", "☠ Revenant Horror 380k❤", "02:41", "Spawned by: Steve"), "minecraft:zombie", emptyList())
		assertEquals(380_000.0, boss.nametag?.health)
		assertTrue(matches(MobKillingRule.named("Revenant Horror"), boss))
		assertEquals("Steve", boss.summoner)
		assertEquals("Steve", zombie("Steve's SLAYER BOSS").summoner, "Hypixel's label since 2026-10")
		assertNull(zombie("[Lv30] Crypt Ghoul 2,000/2,000❤").summoner)
	}

	@Test
	fun `a mob without a name goes by its type and armor`() {
		val rule = rule {
			entityTypeId = "minecraft:zombie"
			armor = MobArmor.GOLDEN
		}
		assertTrue(matches(rule, zombie(null, golden)))
		assertEquals("its armor (none) does not fit", MobMatcher.mismatch(rule, zombie(null)))
		assertNotNull(MobMatcher.mismatch(rule, zombie(null, listOf("minecraft:iron_helmet"))))
		assertEquals("minecraft:skeleton is not minecraft:zombie", MobMatcher.mismatch(rule, MobFacts(emptyList(), "minecraft:skeleton", golden)))
	}

	@Test
	fun `the armor filters`() {
		fun fits(filter: MobArmor?, worn: List<String>, item: String = "") = matches(
			rule {
				entityTypeId = "minecraft:zombie"
				armor = filter
				armorItemFilter = item
			},
			zombie(null, worn),
		)
		assertTrue(fits(MobArmor.ANY, golden) && fits(MobArmor.ANY, emptyList()) && fits(null, golden))
		assertTrue(fits(MobArmor.NONE, emptyList()) && !fits(MobArmor.NONE, golden))
		assertTrue(fits(MobArmor.GOLDEN, listOf("minecraft:leather_boots", "minecraft:golden_helmet")), "one piece is enough")
		for (material in MobArmor.entries.filter { it.materialPrefix != null }) {
			assertTrue(fits(material, listOf("minecraft:${material.materialPrefix}helmet")), material.label)
			assertTrue(!fits(material, listOf("minecraft:player_head")), material.label)
		}
		assertTrue(fits(MobArmor.ITEM_ID, listOf("minecraft:player_head"), " Player_Head "))
		assertTrue(!fits(MobArmor.ITEM_ID, golden, "player_head"))
		assertTrue(!fits(MobArmor.ITEM_ID, golden), "without an id it fits nothing")
	}

	@Test
	fun `all parts that are set must match`() {
		val rule = rule {
			name = "Ghoul"
			entityTypeId = "minecraft:zombie"
			armor = MobArmor.GOLDEN
		}
		val tag = "[Lv60] Golden Ghoul 45k/45k❤"
		assertTrue(matches(rule, zombie(tag, golden)))
		assertTrue(!matches(rule, zombie(tag)))
		assertTrue(!matches(rule, zombie("[Lv1] Zombie 100/100❤", golden)))
		assertTrue(!matches(rule, MobFacts(listOf(tag), "minecraft:skeleton", golden)))
	}

	@Test
	fun `an entry that asks for nothing kills nothing`() {
		assertEquals("the entry names no mob", MobMatcher.mismatch(MobKillingRule(), zombie("[Lv1] Zombie 100/100❤")))
	}

	@Test
	fun `players never match, NPCs and decoration only as mobs with health`() {
		val rule = MobKillingRule.named("Fledgling")
		fun facts(tag: String, body: MobFacts.Body) = MobFacts(listOf(tag), "minecraft:player", emptyList(), body)
		assertEquals("a player", MobMatcher.mismatch(rule, facts("[Lv1] Fledgling 20/20❤", MobFacts.Body.REAL_PLAYER)))
		assertNotNull(MobMatcher.mismatch(rule, facts("Fledgling", MobFacts.Body.PLAYER_SHAPED)), "an NPC of that name")
		assertTrue(matches(rule, facts("[Lv12] Fledgling 5/5❤", MobFacts.Body.PLAYER_SHAPED)))
		val splatter = MobKillingRule.named("Splatter")
		assertNotNull(MobMatcher.mismatch(splatter, facts("Splatter", MobFacts.Body.ARMOR_STAND)), "a sign or a statue")
		assertTrue(matches(splatter, facts("Splatter 1❤", MobFacts.Body.ARMOR_STAND)))
	}

	@Test
	fun `the highest priority that matches wins, then the first of the list`() {
		val any = MobKillingRule.named("Ghoul", priority = 3)
		val gold = MobKillingRule.named("Golden", priority = 7)
		val twin = MobKillingRule.named("Golden Ghoul", priority = 7)
		val facts = zombie("[Lv60] Golden Ghoul 45k/45k❤")
		assertSame(gold, MobMatcher.match(listOf(any, gold, twin), facts))
		assertSame(twin, MobMatcher.match(listOf(any, twin, gold), facts))
		gold.enabled = false
		twin.enabled = false
		assertSame(any, MobMatcher.match(listOf(any, gold, twin), facts), "a switched off entry does not count")
		assertNull(MobMatcher.match(listOf(gold, twin), facts))
		assertNull(MobMatcher.match(emptyList(), facts))
	}
}
