package de.xclipsen.ircbridge

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class MobNametagTest {
	@Test
	fun `level, name and health of a plain Hypixel tag`() {
		val tag = MobNametag.parse("[Lv30] Crypt Ghoul 2,000/2,000❤")!!
		assertEquals("Crypt Ghoul", tag.name)
		assertEquals(30, tag.level)
		assertEquals(2_000.0, tag.health)
		assertEquals(2_000.0, tag.maxHealth)
		assertEquals(1.0, tag.healthFraction)
	}

	@Test
	fun `formatting codes and mob-type symbols are stripped`() {
		val tag = MobNametag.parse("§8[§7Lv60§8] §c☠ §cGolden Ghoul §a45k§f/§a45k§c❤")!!
		assertEquals("Golden Ghoul", tag.name)
		assertEquals(60, tag.level)
		assertEquals(45_000.0, tag.health)
		assertEquals(45_000.0, tag.maxHealth)
	}

	@Test
	fun `cyrillic and other symbol words are dropped, not name words`() {
		assertEquals("Dasher Spider", MobNametag.parse("[Lv4] Ж Dasher Spider 160/160❤")!!.name)
		assertEquals("Sea Emperor", MobNametag.parse("[Lv250] ♆ ⚓ Sea Emperor 1.2M/1.5M❤")!!.name)
		assertEquals("Automaton", MobNametag.parse("[Lv100] ⚙ Automaton 15k/15k❤")!!.name)
	}

	@Test
	fun `compact health with decimals and suffixes`() {
		val tag = MobNametag.parse("[Lv250] Sea Emperor 1.2M/1.5M❤")!!
		assertEquals(1_200_000.0, tag.health)
		assertEquals(1_500_000.0, tag.maxHealth)
		assertEquals(0.8, tag.healthFraction!!, 1e-9)
		assertEquals(3_000_000_000.0, MobNametag.compactNumber("3", "B"))
		assertEquals(1_250.0, MobNametag.compactNumber("1.25", "k"))
		assertNull(MobNametag.compactNumber("1.2.3", ""))
	}

	@Test
	fun `dead mob shows zero health`() {
		val tag = MobNametag.parse("[Lv30] Crypt Ghoul 0/2,000❤")!!
		assertEquals(0.0, tag.health)
		assertEquals(0.0, tag.healthFraction)
	}

	@Test
	fun `current health only, as on bosses`() {
		val tag = MobNametag.parse("☠ Revenant Horror 8.5M❤")!!
		assertEquals("Revenant Horror", tag.name)
		assertNull(tag.level)
		assertEquals(8_500_000.0, tag.health)
		assertNull(tag.maxHealth)
		assertNull(tag.healthFraction)
	}

	@Test
	fun `plain names without level or health`() {
		val tag = MobNametag.parse("  Zealot  ")!!
		assertEquals("Zealot", tag.name)
		assertNull(tag.level)
		assertNull(tag.health)
	}

	@Test
	fun `tags without a name are null`() {
		assertNull(MobNametag.parse(""))
		assertNull(MobNametag.parse(null))
		assertNull(MobNametag.parse("[Lv5] ☠ 100/100❤"))
	}
}
