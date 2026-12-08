package de.xclipsen.ircbridge.spotfarm

import de.xclipsen.ircbridge.EspHypixelMobGroup
import de.xclipsen.ircbridge.EspNameMatchMode
import de.xclipsen.ircbridge.EspRule
import de.xclipsen.ircbridge.EspTargetKind
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SpotFarmMatcherTest {
	private val golden = listOf("minecraft:golden_helmet", "minecraft:golden_chestplate", "minecraft:golden_leggings", "minecraft:golden_boots")
	private val chainmail = listOf("minecraft:chainmail_helmet", "minecraft:chainmail_chestplate", "minecraft:chainmail_leggings", "minecraft:chainmail_boots")
	private val rules = SpotFarmPresets.ghoulRules()

	private fun zombie(tag: String?, armor: List<String>) =
		SpotFarmMobFacts(names = listOfNotNull("Zombie", tag), typeId = "minecraft:zombie", armorIds = armor)

	@Test
	fun `golden and crypt ghouls match their rules by name, type and armor`() {
		assertEquals("Golden Ghoul", SpotFarmMatcher.match(rules, zombie("§8[§7Lv60§8] §cGolden Ghoul §a45k§f/§a45k§c❤", golden))?.label)
		assertEquals("Crypt Ghoul", SpotFarmMatcher.match(rules, zombie("[Lv30] Crypt Ghoul 2,000/2,000❤", chainmail))?.label)
	}

	@Test
	fun `a ghoul without its label or with the wrong armor does not match`() {
		assertNull(SpotFarmMatcher.match(rules, zombie(null, chainmail)))
		assertNull(SpotFarmMatcher.match(rules, zombie("[Lv30] Crypt Ghoul 2,000/2,000❤", golden.take(0))))
		assertNull(SpotFarmMatcher.match(rules, zombie("[Lv30] Crypt Ghoul 2,000/2,000❤", listOf("minecraft:leather_helmet"))))
	}

	@Test
	fun `the higher priority wins when two rules match`() {
		val loose = SpotFarmMobRule().also {
			it.label = "Any Zombie"
			it.entityTypeId = "minecraft:zombie"
			it.priority = 2
		}
		assertEquals("Golden Ghoul", SpotFarmMatcher.match(listOf(loose) + rules, zombie("[Lv60] Golden Ghoul 45k/45k❤", golden))?.label)
		assertEquals("Any Zombie", SpotFarmMatcher.match(listOf(loose) + rules, zombie("[Lv1] Zombie 100/100❤", emptyList()))?.label)
	}

	@Test
	fun `name modes compare the bare name case-insensitively`() {
		val facts = zombie("[Lv30] ☠ Crypt Ghoul 2,000/2,000❤", emptyList())
		assertTrue(SpotFarmMatcher.matchesName(EspNameMatchMode.EXACT, "crypt ghoul", facts))
		assertTrue(SpotFarmMatcher.matchesName(EspNameMatchMode.STARTS_WITH, "CRYPT", facts))
		assertTrue(SpotFarmMatcher.matchesName(EspNameMatchMode.CONTAINS, "ghoul", facts))
		assertTrue(!SpotFarmMatcher.matchesName(EspNameMatchMode.EXACT, "ghoul", facts))
	}

	@Test
	fun `armor filters count matching pieces`() {
		val rule = SpotFarmMobRule().also {
			it.entityTypeId = "minecraft:zombie"
			it.armor = SpotFarmArmor.IRON
			it.minArmorPieces = 2
		}
		assertNotNull(SpotFarmMatcher.armorMismatch(rule, listOf("minecraft:iron_helmet", "minecraft:leather_boots")))
		assertNull(SpotFarmMatcher.armorMismatch(rule, listOf("minecraft:iron_helmet", "minecraft:iron_boots")))
		rule.armor = SpotFarmArmor.NONE
		assertNull(SpotFarmMatcher.armorMismatch(rule, emptyList()))
		assertNotNull(SpotFarmMatcher.armorMismatch(rule, listOf("minecraft:iron_helmet")))
		rule.armor = SpotFarmArmor.ITEM_ID
		rule.armorItemFilter = "player_head"
		rule.minArmorPieces = 1
		assertNull(SpotFarmMatcher.armorMismatch(rule, listOf("minecraft:player_head")))
	}

	@Test
	fun `real players, armor stands and NPCs are never targets`() {
		val anyZombieName = SpotFarmMobRule().also { it.nameFilter = "Goblin" }
		val player = SpotFarmMobFacts(listOf("Goblin"), "minecraft:player", emptyList(), realPlayer = true)
		val npc = SpotFarmMobFacts(listOf("Goblin"), "minecraft:player", emptyList(), playerShaped = true)
		val stand = SpotFarmMobFacts(listOf("Goblin"), "minecraft:armor_stand", emptyList(), armorStand = true)
		assertNotNull(SpotFarmMatcher.mismatch(anyZombieName, player))
		assertNotNull(SpotFarmMatcher.mismatch(anyZombieName, npc))
		assertNotNull(SpotFarmMatcher.mismatch(anyZombieName, stand))
		val goblins = SpotFarmMobRule().also { it.hypixelMobGroup = EspHypixelMobGroup.GOBLIN.id }
		assertNull(SpotFarmMatcher.mismatch(goblins, SpotFarmMobFacts(listOf("[Lv25] Goblin 500/500❤"), "minecraft:player", emptyList(), playerShaped = true)))
	}

	@Test
	fun `a rule without any filter matches nothing`() {
		assertNotNull(SpotFarmMatcher.mismatch(SpotFarmMobRule(), zombie("[Lv1] Zombie 100/100❤", emptyList())))
	}

	@Test
	fun `hypixel mob groups match their whole-word names`() {
		val pests = SpotFarmMobRule().also { it.hypixelMobGroup = "pests" }
		assertNull(SpotFarmMatcher.mismatch(pests, SpotFarmMobFacts(listOf("[Lv1] ൠ Beetle 1/1❤"), "minecraft:silverfish", emptyList())))
		assertNotNull(SpotFarmMatcher.mismatch(pests, SpotFarmMobFacts(listOf("Beetlejuice"), "minecraft:silverfish", emptyList())))
	}

	@Test
	fun `custom esp rules import as farm rules`() {
		val name = EspRule.newRule(EspTargetKind.NAME).also {
			it.name = "Zealots"
			it.filterValue = "Zealot"
			it.nameMatchMode = EspNameMatchMode.EXACT
		}
		val imported = SpotFarmMobRule.fromEspRule(name)!!
		assertEquals("Zealot", imported.nameFilter)
		assertEquals(EspNameMatchMode.EXACT, imported.matchMode())
		val mob = EspRule.newRule(EspTargetKind.MOB).also { it.filterValue = "minecraft:enderman" }
		assertEquals("minecraft:enderman", SpotFarmMobRule.fromEspRule(mob)!!.entityTypeId)
		val group = EspRule.newRule(EspTargetKind.HYPIXEL_MOB).also { it.filterValue = "goblin" }
		assertEquals("goblin", SpotFarmMobRule.fromEspRule(group)!!.hypixelMobGroup)
		assertNull(SpotFarmMobRule.fromEspRule(EspRule.newRule(EspTargetKind.PLAYER)))
		val everyMob = EspRule.newRule(EspTargetKind.MOB).also { it.filterValue = "" }
		assertNull(SpotFarmMobRule.fromEspRule(everyMob), "an ESP rule for every mob must not farm every mob")
		assertTrue(!SpotFarmMobRule.importable(everyMob))
	}

	@Test
	fun `rule normalization bounds every field`() {
		val raw = SpotFarmMobRule().also {
			it.id = "not a uuid"
			it.label = "   "
			it.entityTypeId = "ZOMBIE"
			it.priority = 99
			it.minArmorPieces = 9
			it.weaponSlot = 0
			it.hypixelMobGroup = "nonsense"
		}
		val rule = SpotFarmMobRule.normalize(listOf(raw, raw)).also { assertEquals(2, it.size) }
		assertEquals("Mob", rule[0].label)
		assertEquals("minecraft:zombie", rule[0].entityTypeId)
		assertEquals(SpotFarmMobRule.MAX_PRIORITY, rule[0].priority)
		assertEquals(4, rule[0].minArmorPieces)
		assertEquals(1, rule[0].weaponSlot)
		assertEquals("", rule[0].hypixelMobGroup)
		assertTrue(rule[0].id != rule[1].id)
	}
}
