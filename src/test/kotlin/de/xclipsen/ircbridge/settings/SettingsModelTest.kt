package de.xclipsen.ircbridge.settings

import de.xclipsen.ircbridge.BridgeConfig
import de.xclipsen.ircbridge.ConfigSection
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class SettingsModelTest {
	@Test
	fun `number settings store only parsed values in range`() {
		var stored = 3_500L
		val setting = NumberSetting(
			"Warp Delay (ms)", 500L, 30_000L, { stored }, { _, value -> stored = value },
			invalidMessage = "not a number", rangeMessage = "out of range",
		)
		val config = BridgeConfig()
		assertEquals("3500", setting.get(config))
		assertNull(setting.validate?.invoke(" 1,200 "))
		setting.set(config, " 1,200 ")
		assertEquals(1_200L, stored)
		assertEquals("not a number", setting.validate?.invoke("12a"))
		assertEquals("out of range", setting.validate?.invoke("400"))
		setting.set(config, "400")
		setting.set(config, "abc")
		assertEquals(1_200L, stored, "invalid edits keep the last valid value")
	}

	@Test
	fun `number settings use their parser and default messages`() {
		var stored = 400L
		val setting = NumberSetting("PB", 60L, 900L, { stored }, { _, value -> stored = value }, parse = { parseDurationSeconds(it)?.toLong() })
		setting.set(BridgeConfig(), "5:30")
		assertEquals(330L, stored)
		assertEquals("PB must be a number.", setting.validate?.invoke("5:75"))
		assertEquals("PB must be between 60 and 900.", setting.validate?.invoke("20:00"))
	}

	@Test
	fun `number settings step within their range`() {
		var stored = 398L
		val setting = NumberSetting("PB", 60L, 400L, { stored }, { _, value -> stored = value })
		assertEquals("399", setting.stepped(BridgeConfig(), 1))
		assertEquals("400", setting.stepped(BridgeConfig(), 10))
		assertEquals("60", setting.stepped(BridgeConfig(), -1_000))
		assertEquals(398L, stored)
	}

	@Test
	fun `sliders take several steps at once`() {
		var stored = 0.5
		val setting = SliderSetting("Opacity", 0.0, 1.0, 0.05, { stored }, { _, value -> stored = value })
		setting.stepBy(BridgeConfig(), -3)
		assertEquals(0.35, stored, 1e-9)
		setting.stepBy(BridgeConfig(), 100)
		assertEquals(1.0, stored, 1e-9)
		assertEquals(0.25f, setting.progressOf(0.25), 1e-6f)
		assertEquals(1f, setting.progressOf(7.0), 1e-6f)
	}

	@Test
	fun `every slider of a module has its default in a fresh config`() {
		val defaults = BridgeConfig()
		for (section in ConfigSection.entries) for (setting in ModuleSettingsRegistry.of(section)?.settings.orEmpty()) {
			if (setting !is SliderSetting) continue
			val value = setting.get(defaults)
			assertEquals(value, value.coerceIn(setting.min, setting.max), 1e-9, "$section: ${setting.label}")
		}
	}

	@Test
	fun `durations parse seconds and m-ss`() {
		assertEquals(90, parseDurationSeconds("90"))
		assertEquals(90, parseDurationSeconds(" 1:30 "))
		assertEquals(1_000, parseDurationSeconds("1_000"))
		assertNull(parseDurationSeconds(""))
		assertNull(parseDurationSeconds("-5"))
		assertNull(parseDurationSeconds("1:60"))
		assertNull(parseDurationSeconds("1:2:3"))
	}

	@Test
	fun `whole numbers accept separators`() {
		assertEquals(55_000L, parseWholeNumber("55,000"))
		assertEquals(7L, parseWholeNumber(" 7 "))
		assertNull(parseWholeNumber("7.5"))
	}

	@Test
	fun `search lists filter with the trimmed lower-case query`() {
		var stored = "b"
		val setting = SearchListSetting(
			"Mob", { listOf("Allay", "Bat", "Blaze") }, { it }, { option, query -> option.lowercase().contains(query) },
			{ stored }, { _, value -> stored = value },
		)
		val config = BridgeConfig()
		assertEquals(listOf("Allay", "Bat", "Blaze"), setting.filter(config, "  "))
		assertEquals(listOf("Bat", "Blaze"), setting.filter(config, " B "))
		assertEquals(emptyList(), setting.filter(config, "zombie"))
	}

	@Test
	fun `dropdowns cycle with wrap-around and return the new value`() {
		var stored = 2
		val setting = DropdownSetting("Mode", { listOf(0, 1, 2) }, Int::toString, { stored }, { _, value -> stored = value })
		assertEquals(0, setting.cycle(BridgeConfig(), 1))
		assertEquals(0, stored)
		assertEquals(2, setting.cycle(BridgeConfig(), -1))
	}
}
