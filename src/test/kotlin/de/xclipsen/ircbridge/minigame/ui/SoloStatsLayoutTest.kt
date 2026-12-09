package de.xclipsen.ircbridge.minigame.ui

import kotlin.test.Test
import kotlin.test.assertEquals

/** Pure layout maths of the solo stats row (UI test, not core harness). */
class SoloStatsLayoutTest {
	// ── Solo stats row: stats right-aligned in the canvas ────────────────────

	@Test
	fun `every stat is drawn when there is room`() {
		val widths = listOf(30, 40, 50)
		assertEquals(0, SoloToolbar.firstFittingStat(widths.size, right = 300, limit = 100, spacing = 10) { widths[it] })
	}

	@Test
	fun `stats are dropped from the left so the last one stays`() {
		val widths = listOf(30, 40, 50)
		// TIME (50) ends at 300 and starts at 250; BEST (40) starts at 200; SCORE would start at 160, left of 170.
		assertEquals(1, SoloToolbar.firstFittingStat(widths.size, right = 300, limit = 170, spacing = 10) { widths[it] })
		// A stat exactly at the limit still fits.
		assertEquals(1, SoloToolbar.firstFittingStat(widths.size, right = 300, limit = 200, spacing = 10) { widths[it] })
		assertEquals(2, SoloToolbar.firstFittingStat(widths.size, right = 300, limit = 201, spacing = 10) { widths[it] })
	}

	@Test
	fun `no stat is drawn when not even the last one fits`() {
		assertEquals(1, SoloToolbar.firstFittingStat(1, right = 100, limit = 80, spacing = 10) { 30 })
		assertEquals(0, SoloToolbar.firstFittingStat(0, right = 100, limit = 80, spacing = 10) { 30 })
	}
}
