package de.xclipsen.ircbridge

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

class ModuleFilterTest {
	@Test
	fun `stored ids keep the categories of older configs`() {
		assertSame(ModuleFilter.of(ConfigCategory.MINING), ModuleFilter.fromId("mining"))
		assertEquals("GARDEN", ModuleFilter.normalizedId(" garden "))
		assertEquals("HERE", ModuleFilter.normalizedId("here"))
		assertEquals("", ModuleFilter.normalizedId("FORAGING"))
		assertEquals("", ModuleFilter.normalizedId(null))
		assertEquals(ModuleFilter.entries.size, ModuleFilter.entries.map { it.id }.distinct().size)
	}

	@Test
	fun `islands lead to the category of their modules`() {
		assertEquals(ConfigCategory.MINING, ModuleFilter.categoryFor(IslandType.CRYSTAL_HOLLOWS))
		assertEquals(ConfigCategory.GALATEA, ModuleFilter.categoryFor(IslandType.TORRHUS_CANYON))
		assertEquals(ConfigCategory.SAFARI, ModuleFilter.categoryFor(IslandType.SAFARI))
		assertNull(ModuleFilter.categoryFor(IslandType.HUB))
		assertNull(ModuleFilter.categoryFor(null))
	}

	@Test
	fun `every module has a summary that fits one line`() {
		for (section in ConfigSection.entries) {
			assertTrue(section.summary.length in 10..60, "${section.name}: ${section.summary}")
			assertTrue(!section.summary.endsWith("."), section.name)
		}
	}
}
