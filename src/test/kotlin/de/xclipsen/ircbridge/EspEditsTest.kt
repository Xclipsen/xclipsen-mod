package de.xclipsen.ircbridge

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertSame

class EspEditsTest {
	private val mining = EspCategory.named("Mining")
	private val garden = EspCategory.named("Garden")
	private val categories = mutableListOf(mining, garden)
	private val rules = mutableListOf(rule("a"), rule("b", "Mining"), rule("c", "Mining"), rule("d", "Garden"))

	private fun rule(name: String, category: String = ""): EspRule = EspRule.newRule(EspTargetKind.NAME).also {
		it.name = name
		it.category = category
	}

	private fun named(name: String): EspRule = rules.first { it.name == name }

	private fun layout(): String = rules.joinToString(" ") { "${it.category.take(1)}${it.name}" }

	@Test
	fun `several rules move together and keep their order`() {
		EspEdits.move(rules, categories, listOf(named("a"), named("c")), garden, named("d"))
		assertEquals("Mb Ga Gc Gd", layout())
		EspEdits.move(rules, categories, listOf(named("d"), named("b")), null, null)
		assertEquals("d b Ga Gc", layout())
	}

	@Test
	fun `a moved category takes its rules along`() {
		EspEdits.moveCategories(rules, categories, listOf(garden), mining)
		assertEquals(listOf(garden, mining), categories)
		assertEquals("a Gd Mb Mc", layout())
	}

	@Test
	fun `undo brings deleted rules back and keeps what did not change`() {
		val state = EspEdits.stateOf(rules, categories)
		val kept = named("a")
		named("c").colorHex = "#123456"
		rules.remove(named("b"))
		assertEquals(listOf("b"), EspEdits.restore(state, rules, categories).map(EspRule::name))
		assertEquals("a Mb Mc Gd", layout())
		assertEquals(state, EspEdits.stateOf(rules, categories))
		assertSame(kept, rules[0])
		assertNotEquals("#123456", named("c").colorHex)
		assertSame(mining, categories[0])
	}

	@Test
	fun `opening a category is no edit and survives undo`() {
		val state = EspEdits.stateOf(rules, categories)
		mining.collapsed = true
		assertEquals(state, EspEdits.stateOf(rules, categories))
		mining.enabled = false
		EspEdits.restore(state, rules, categories)
		assertEquals(listOf(true to true, true to false), categories.map { it.enabled to it.collapsed })
	}
}
