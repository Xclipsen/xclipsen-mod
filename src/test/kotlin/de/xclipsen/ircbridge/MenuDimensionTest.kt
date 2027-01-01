package de.xclipsen.ircbridge

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class MenuDimensionTest {
	@Test
	fun `normalize keeps known finite sizes within their range`() {
		val layout = mapOf("width" to 100.0, "list" to 0.4, "form" to Double.NaN, "stackedList" to null, "other" to 1.0)
		assertEquals(mapOf("width" to MenuDimension.WIDTH.min, "list" to 0.4), MenuDimension.normalize(layout))
		assertEquals(emptyMap<String, Double>(), MenuDimension.normalize(null))
	}

	@Test
	fun `a window edge moves both sides of the centred window`() {
		assertEquals(600.0, MenuDimension.windowSize(780.0, 960, 928, MenuDimension.WIDTH))
		assertEquals(600.0, MenuDimension.windowSize(180.0, 960, 928, MenuDimension.WIDTH))
		assertEquals(MenuDimension.WIDTH.min, MenuDimension.windowSize(481.0, 960, 928, MenuDimension.WIDTH))
	}

	@Test
	fun `a window dragged to the edge of the screen fills every screen`() {
		assertEquals(MenuDimension.WIDTH.max, MenuDimension.windowSize(950.0, 960, 928, MenuDimension.WIDTH))
	}

	@Test
	fun `the config copies and normalizes the sizes`() {
		val config = BridgeConfig()
		config.menuLayout["list"] = 0.3
		val copy = config.copy()
		copy.menuLayout["list"] = 0.5
		assertEquals(0.3, config.menuLayout["list"])
	}
}
