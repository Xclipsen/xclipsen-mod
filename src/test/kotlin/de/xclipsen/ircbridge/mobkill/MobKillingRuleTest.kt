package de.xclipsen.ircbridge.mobkill

import com.google.gson.Gson
import de.xclipsen.ircbridge.EspNameMatchMode
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotSame
import kotlin.test.assertTrue

class MobKillingRuleTest {
	private fun rule(change: MobKillingRule.() -> Unit) = MobKillingRule().apply(change)

	@Test
	fun `normalize cleans the texts and brings the numbers into range`() {
		val raw = rule {
			id = "not a uuid"
			name = "  §cCrypt \u0007  Ghoul "
			entityTypeId = " ZOMBIE "
			armor = MobArmor.ITEM_ID
			armorItemFilter = " golden_helmet\n"
			priority = 99
			weaponSlot = 12
		}
		val clean = MobKillingRule.normalize(listOf(raw)).single()
		assertEquals("Crypt Ghoul", clean.name)
		assertEquals("minecraft:zombie", clean.entityTypeId)
		assertEquals("golden_helmet", clean.armorItemFilter)
		assertEquals(MobKillingRule.MAX_PRIORITY, clean.priority)
		assertEquals(9, clean.weaponSlot)
		assertNotEquals("not a uuid", clean.id)
		assertEquals(99, raw.priority, "the source stays as it is")

		val low = MobKillingRule.normalize(listOf(rule { priority = -3; weaponSlot = -1; name = "x".repeat(200) })).single()
		assertEquals(MobKillingRule.MIN_PRIORITY, low.priority)
		assertEquals(0, low.weaponSlot)
		assertEquals(MobKillingRule.MAX_TEXT_LENGTH, low.name.length)
	}

	@Test
	fun `normalize keeps good ids and gives a repeated one a new id`() {
		val first = MobKillingRule.named("Thrall")
		val clean = MobKillingRule.normalize(listOf(first, first, null))
		assertEquals(2, clean.size)
		assertEquals(first.id, clean[0].id)
		assertNotEquals(first.id, clean[1].id)
		assertNotSame(first, clean[0])
		assertEquals(clean.map { it.id }, MobKillingRule.normalize(clean).map { it.id }, "a clean list stays the same")
	}

	@Test
	fun `normalize takes a missing list and drops what is too much`() {
		assertTrue(MobKillingRule.normalize(null).isEmpty())
		val many = List(MobKillingRule.MAX_RULES + 5) { MobKillingRule.named("Mob $it") }
		assertEquals(many.take(MobKillingRule.MAX_RULES).map { it.name }, MobKillingRule.normalize(many).map { it.name })
	}

	@Test
	fun `a rule from a config with missing or empty fields still works`() {
		val read = Gson().fromJson(
			"""[{"name": null, "nameMatchMode": "UNKNOWN", "armor": null, "id": null, "entityTypeId": null, "armorItemFilter": null}, {"name": "Thrall"}]""",
			Array<MobKillingRule>::class.java,
		)
		val (empty, thrall) = MobKillingRule.normalize(read.toList())
		assertEquals(listOf("", "", ""), listOf(empty.name, empty.entityTypeId, empty.armorItemFilter))
		assertEquals(EspNameMatchMode.CONTAINS, empty.matchMode())
		assertEquals(MobArmor.ANY, empty.armorFilter())
		assertFalse(empty.hasFilter())
		assertTrue(empty.id.isNotBlank())
		assertTrue(thrall.enabled && thrall.hasFilter())
		assertEquals(MobKillingRule.DEFAULT_PRIORITY, thrall.priority)
		assertEquals(0, thrall.weaponSlot, "the module's weapon")
	}

	@Test
	fun `copy keeps every field`() {
		val rule = rule {
			enabled = false
			name = "Ghoul"
			nameMatchMode = EspNameMatchMode.EXACT
			entityTypeId = "minecraft:zombie"
			armor = MobArmor.ITEM_ID
			armorItemFilter = "golden"
			priority = 8
			weaponSlot = 4
		}
		val copy = rule.copy()
		assertNotSame(rule, copy)
		assertEquals(Gson().toJson(rule), Gson().toJson(copy))
	}

	@Test
	fun `a rule needs a name, a type or an armor`() {
		assertFalse(MobKillingRule().hasFilter())
		assertFalse(rule { name = "  " }.hasFilter())
		assertTrue(MobKillingRule.named("Thrall").hasFilter())
		assertTrue(rule { entityTypeId = "minecraft:zombie" }.hasFilter())
		assertTrue(rule { armor = MobArmor.GOLDEN }.hasFilter())
	}

	@Test
	fun `a rule without a name is called by its type`() {
		assertEquals("Thrall", MobKillingRule.named("Thrall").label())
		assertEquals("wither skeleton", rule { entityTypeId = "minecraft:wither_skeleton" }.label())
		assertEquals("Any mob", rule { armor = MobArmor.GOLDEN }.label())
	}

	@Test
	fun `the same mobs whatever the priority, weapon and case`() {
		val rule = MobKillingRule.named("Thrall")
		assertTrue(rule.sameMobs(MobKillingRule.named(" thrall ", priority = 9).also { it.weaponSlot = 3; it.enabled = false }))
		assertFalse(rule.sameMobs(MobKillingRule.named("Fledgling")))
		assertFalse(rule.sameMobs(MobKillingRule.named("Thrall").also { it.nameMatchMode = EspNameMatchMode.EXACT }))
		assertFalse(rule.sameMobs(MobKillingRule.named("Thrall").also { it.armor = MobArmor.IRON }))
	}

	@Test
	fun `the Rift Vampires template adds what the list lacks`() {
		val rules = mutableListOf(MobKillingRule.named("thrall", priority = 9))
		assertEquals(2, MobTemplate.RIFT_VAMPIRES.addTo(rules))
		assertEquals(listOf("thrall", "Fledgling", "Splatter"), rules.map { it.name })
		assertEquals(9, rules[0].priority, "an entry that is there stays as it is")
		assertTrue(rules[2].priority < rules[1].priority, "the Splatters come last")
		assertEquals(0, MobTemplate.RIFT_VAMPIRES.addTo(rules))
		assertEquals(3, rules.map { it.id }.distinct().size)
	}

	@Test
	fun `a template stops at the end of the list`() {
		val rules = MutableList(MobKillingRule.MAX_RULES - 1) { MobKillingRule.named("Mob $it") }
		assertEquals(1, MobTemplate.RIFT_VAMPIRES.addTo(rules))
		assertEquals(MobKillingRule.MAX_RULES, rules.size)
		assertEquals(0, MobTemplate.RIFT_VAMPIRES.addTo(rules))
	}
}
