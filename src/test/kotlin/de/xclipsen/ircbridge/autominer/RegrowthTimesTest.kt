package de.xclipsen.ircbridge.autominer

import kotlin.test.Test
import kotlin.test.assertEquals

class RegrowthTimesTest {
	@Test
	fun `the times per ore, without blocks that were never mined`() {
		val times = RegrowthTimes()
		assertEquals("none seen", times.statusText())
		times.mined(1, "umber", 0)
		times.mined(2, "umber", 10_000)
		times.mined(3, "glacite", 10_000)
		times.grew(3, 10_200)
		times.grew(4, 20_000)
		times.grew(1, 120_000)
		times.grew(2, 134_000)
		assertEquals("umber=120-124s(avg 122, 2x)", times.statusText())
		times.mined(5, "umber", 0)
		times.forgetMined()
		times.grew(5, 500_000)
		assertEquals("umber=120-124s(avg 122, 2x)", times.statusText())
	}
}
