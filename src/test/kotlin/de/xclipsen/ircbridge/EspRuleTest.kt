package de.xclipsen.ircbridge

import net.minecraft.SharedConstants
import net.minecraft.server.Bootstrap
import kotlin.math.PI
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class EspRuleTest {
	init {
		SharedConstants.tryDetectVersion()
		Bootstrap.bootStrap()
	}

	private val texture = "ab".repeat(32)

	private fun rule(kind: EspTargetKind, filter: String, name: String = ""): EspRule = EspRule.newRule(kind).also {
		it.filterValue = filter
		it.name = name
	}

	@Test
	fun `a rule without a name goes by its target`() {
		assertEquals("Goblins", EspRuleTemplate.GOBLINS.create().shownName())
		assertEquals("Players", EspRuleTemplate.PLAYERS.create().shownName())
		assertEquals("Titanium", EspRuleTemplate.TITANIUM.create().shownName())
		assertEquals("Polished Diorite", rule(EspTargetKind.BLOCK, "minecraft:polished_diorite").shownName())
		assertEquals("Every mob", rule(EspTargetKind.MOB, "").shownName())
		assertEquals(EspRule.UNNAMED, rule(EspTargetKind.BLOCK, "").shownName())
		assertEquals("Mine", rule(EspTargetKind.MOB, "minecraft:zombie", "Mine").shownName())
		assertNull(rule(EspTargetKind.MOB, "minecraft:zombie").validationError())
	}

	@Test
	fun `old default names become blank and own names stay`() {
		val names = EspRule.normalizeRules(
			listOf("New Mob Rule", "New Hypixel Mob Rule", "New ESP Rule", "New Mob Rule 2").map { rule(EspTargetKind.MOB, "", it) },
		).map(EspRule::name)
		assertEquals(listOf("", "", "", "New Mob Rule 2"), names)
	}

	@Test
	fun `the extras are off by default and survive normalizing`() {
		val fresh = EspRule()
		assertFalse(fresh.labelDetailsEnabled || fresh.nearestOnly || fresh.arrowEnabled || fresh.titleEnabled)
		fresh.labelDetailsEnabled = true
		fresh.nearestOnly = true
		fresh.arrowEnabled = true
		fresh.titleEnabled = true
		val kept = EspRule.normalizeRules(listOf(fresh)).single()
		assertTrue(kept.labelDetailsEnabled && kept.nearestOnly && kept.arrowEnabled && kept.titleEnabled)
	}

	@Test
	fun `another target keeps the look and the own name`() {
		val rule = rule(EspTargetKind.MOB, "minecraft:zombie", "Mine").also {
			it.colorHex = "#123456"
			it.maxDistance = 200
		}
		rule.retarget(rule(EspTargetKind.NAME, "Ghoul"))
		assertEquals(listOf("Mine", "Ghoul", "#123456", 200), listOf(rule.name, rule.filterValue, rule.colorHex, rule.maxDistance))
		rule.retarget(rule(EspTargetKind.BLOCK, "minecraft:stone"))
		assertEquals(EspRule.BLOCK_DEFAULT_DISTANCE, rule.maxDistance)
		assertNull(rule.validationError())
	}

	@Test
	fun `a name that came with the target goes with it`() {
		val rule = EspSuggestion(EspTargetKind.SKIN, texture).toRule("Bartender")
		assertEquals("Bartender", rule.shownName())
		rule.retarget(rule(EspTargetKind.MOB, "minecraft:zombie"))
		assertEquals("Zombie", rule.shownName())
	}

	@Test
	fun `an own name for a skin stays with another target, also after loading`() {
		val rule = EspSuggestion(EspTargetKind.SKIN, texture).toRule("Bartender")
		rule.name = "My NPC"
		val loaded = EspRule.normalizeRules(listOf(rule)).single()
		loaded.retarget(EspSuggestion(EspTargetKind.SKIN, "cd".repeat(32)).toRule("Guard"))
		assertEquals("My NPC", loaded.shownName())
		loaded.name = ""
		loaded.retarget(EspSuggestion(EspTargetKind.SKIN, texture).toRule("Bartender"))
		loaded.retarget(EspSuggestion(EspTargetKind.SKIN, "cd".repeat(32)).toRule("Guard"))
		assertEquals("Guard", loaded.shownName())
	}

	@Test
	fun `nearest only marks one target per rule`() {
		val near = EspRule().also { it.nearestOnly = true }
		val all = EspRule()
		val targets = listOf(near to 1, all to 2, near to 3, all to 4)
		assertEquals(listOf(1, 2, 4), EspMarks.marked(targets) { it.first }.map { it.second })
	}

	@Test
	fun `the label adds the health only where it is known`() {
		assertEquals("Crypt Ghoul 12m", EspMarks.label("Crypt Ghoul", 12.2, null, null))
		assertTrue(EspMarks.label("Crypt Ghoul", 3.0, 500.0, 2000.0).matches(Regex("Crypt Ghoul 500/2\\S* HP 3m")))
	}

	@Test
	fun `the arrow sits on the edge towards a target out of view`() {
		val arrow = EspEdgeArrow()
		assertFalse(arrow.place(0.0, 0.0, 10.0, 1.0, 1.0, 400, 200, 10))
		assertTrue(arrow.place(50.0, 0.0, 10.0, 1.0, 1.0, 400, 200, 10))
		assertEquals(390f to 100f, arrow.x to arrow.y)
		assertEquals(0f, arrow.angle, 1e-6f)
		assertTrue(arrow.place(0.0, 50.0, 10.0, 1.0, 1.0, 400, 200, 10))
		assertEquals(10f, arrow.y)
		assertEquals((-PI / 2).toFloat(), arrow.angle)
		assertTrue(arrow.place(0.0, 0.0, -10.0, 1.0, 1.0, 400, 200, 10))
		assertEquals(190f, arrow.y)
	}

	@Test
	fun `the finder ranks exact names, beginnings and words first`() {
		val names = listOf("Stone Bricks", "Redstone", "Stone", "Cobblestone", "Smooth Stone").map { EspFinder.Named("minecraft:${it.lowercase().replace(' ', '_')}", it) }
		assertEquals(listOf("Stone", "Stone Bricks", "Smooth Stone", "Redstone"), EspFinder.rank(names, " stone ", 4).map { it.name })
		assertEquals(listOf("Smooth Stone"), EspFinder.rank(names, "stone smo", 4).map { it.name })
		assertEquals(listOf("Smooth Stone"), EspFinder.rank(names, "smooth_stone", 4).map { it.name })
		assertTrue(EspFinder.rank(names, " ", 4).isEmpty())
	}

	@Test
	fun `what is around comes looked at first, then nearest, and holds still under the pointer`() {
		val things = listOf("far" to 9.0, "near" to 1.0, "seen" to 30.0)
		fun order(previous: List<Any>?) = EspFinder.aroundOrder(things, { it.first == "seen" }, { it.second }, { it.first }, previous).map { it.first }
		assertEquals(listOf("seen", "near", "far"), order(null))
		assertEquals(listOf("far", "near", "seen"), order(listOf("far", "near")))
	}
}
