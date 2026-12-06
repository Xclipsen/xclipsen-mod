package de.xclipsen.ircbridge.minigame.ui

import kotlin.test.Test
import kotlin.test.assertEquals

/** Pure layout maths of the hub game list and the solo toolbar (UI test, not core harness). */
class HubAndSoloLayoutTest {
	// ── Hub list: section captions at the top edge ───────────────────────────

	private val captionHeight = 14
	private val rowHeight = 24

	/** VERSUS at 0 with 9 rows of 25 px below it, SOLO right after them. */
	private val captions = listOf(0, captionHeight + 9 * 25)

	private fun snap(scroll: Int, rowContentY: Int, viewport: Int = 200) =
		HubListScroll.snapCaption(scroll, captions, captionHeight, rowContentY, rowHeight, viewport)

	@Test
	fun `a caption cut above the first row of its section is shown completely`() {
		// Reveal left Tic-Tac-Toe (content y 14) 4 px below the top edge, so VERSUS was cut in half.
		assertEquals(0, snap(scroll = 10, rowContentY = 14))
		val soloFirst = captions[1] + captionHeight
		assertEquals(captions[1], snap(scroll = soloFirst - 4, rowContentY = soloFirst))
	}

	@Test
	fun `a caption cut above a later row is hidden completely`() {
		assertEquals(captions[1] + captionHeight, snap(scroll = captions[1] + 6, rowContentY = captions[1] + captionHeight + 3 * 25))
	}

	@Test
	fun `nothing changes when no caption is cut`() {
		assertEquals(0, snap(scroll = 0, rowContentY = 14))
		assertEquals(captionHeight, snap(scroll = captionHeight, rowContentY = 14))
		assertEquals(60, snap(scroll = 60, rowContentY = 89))
	}

	@Test
	fun `a snap that would push the revealed row out of view is skipped`() {
		// Showing VERSUS would move the row's bottom (38) below a 30 px viewport.
		assertEquals(10, snap(scroll = 10, rowContentY = 14, viewport = 30))
	}

	// ── Solo toolbar: stats next to the variant chips ────────────────────────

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
