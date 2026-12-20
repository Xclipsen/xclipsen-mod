package de.xclipsen.ircbridge.spotify

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class SpotifyLyricsLayoutTest {
	/** Every character 6 px wide, like most of Minecraft's font. */
	private val measure: (String) -> Int = { it.length * 6 }

	private fun layout(vararg lines: Pair<Long, String>, durationMs: Long = 60_000L, width: Int = 60): LyricsLayout =
		LyricsLayout.build(lines.map { LyricLine(it.first, it.second) }, durationMs, width, measure)

	@Test
	fun `wraps at words, breaks long words and cuts with an ellipsis`() {
		assertEquals(listOf("one two", "three"), LyricsWrap.wrap("one two three", 42, 4, measure))
		assertEquals(listOf("abcde", "fghij", "k"), LyricsWrap.wrap("abcdefghijk", 30, 4, measure))
		assertEquals(emptyList(), LyricsWrap.wrap("", 30, 4, measure))
		val cut = LyricsWrap.wrap("aa bb cc dd ee", 12, 2, measure)
		assertEquals(2, cut.size)
		assertTrue(cut[1].endsWith(LyricsWrap.ELLIPSIS))
		assertTrue(cut.all { measure(it) <= 12 || it == LyricsWrap.ELLIPSIS }, "rows fit: $cut")
		assertEquals(listOf("🎵", "🎵"), LyricsWrap.wrap("🎵🎵", 12, 4, measure), "no split surrogate pairs")
	}

	@Test
	fun `layout stacks wrapped blocks and gaps with spacing`() {
		val built = layout(0L to "", 1_000L to "short", 2_000L to "a much longer line here")
		assertEquals(3, built.size)
		assertTrue(built.isGap(0))
		assertFalse(built.isGap(1))
		assertEquals(LyricsLayout.GAP_HEIGHT, built.height(0))
		assertEquals(LyricsLayout.ROW_HEIGHT, built.height(1))
		assertEquals(built.rows[2].size * LyricsLayout.ROW_HEIGHT, built.height(2))
		assertTrue(built.rows[2].size > 1)
		assertEquals(0, built.top(0))
		assertEquals(LyricsLayout.GAP_HEIGHT + LyricsLayout.LINE_SPACING, built.top(1))
		assertEquals(built.top(1) + LyricsLayout.ROW_HEIGHT + LyricsLayout.LINE_SPACING, built.top(2))
		assertEquals(built.top(1) + LyricsLayout.ROW_HEIGHT / 2f, built.center(1))
	}

	@Test
	fun `a late first line gets intro dots, an early one does not`() {
		val late = layout(5_000L to "first", 9_000L to "second")
		assertEquals(3, late.size)
		assertTrue(late.isGap(0))
		assertEquals(0, late.activeIndex(0))
		assertEquals(0.5f, late.fraction(0, 2_500), 1e-4f)
		val early = layout(800L to "first", 9_000L to "second")
		assertEquals(2, early.size)
		assertEquals(0, early.activeIndex(0), "before an early first line, that line is shown")
	}

	@Test
	fun `active line follows the lead and the user offset`() {
		val built = layout(0L to "", 4_200L to "one", 8_600L to "two")
		fun active(position: Long, offset: Int = 0) = built.activeIndex(SpotifyLyricsOptions.lyricsPosition(position, offset))
		assertEquals(0, active(4_099))
		assertEquals(1, active(4_100), "the built-in 100 ms lead lights the line early")
		assertEquals(1, active(8_499))
		assertEquals(2, active(8_500))
		assertEquals(1, active(3_700, offset = 500), "a positive offset shows lines earlier")
		assertEquals(0, active(4_500, offset = -500), "a negative offset later")
		assertEquals(2, active(59_000))
		assertEquals(1f, built.fraction(2, 60_000))
		assertEquals(0f, built.fraction(1, 4_200))
	}

	@Test
	fun `style alphas fade outwards and vanish beyond the view`() {
		for (lines in SpotifyLyricsOptions.VISIBLE_LINE_CHOICES) {
			val alphas = LyricsStyle.alphas(lines)
			assertEquals(1f, LyricsStyle.alphaAt(alphas, 0f))
			assertEquals(0f, LyricsStyle.alphaAt(alphas, (lines / 2 + 1).toFloat()), "$lines lines: one beyond the view is invisible")
			assertTrue(LyricsStyle.alphaAt(alphas, (lines / 2).toFloat()) > 0f, "$lines lines: the outermost visible line shows")
			assertEquals(0f, LyricsStyle.alphaAt(alphas, 20f))
		}
		val five = LyricsStyle.alphas(5)
		assertEquals(0.8f, LyricsStyle.alphaAt(five, 0.5f), 1e-4f)
		assertEquals(LyricsStyle.alphaAt(five, 1.5f), LyricsStyle.alphaAt(five, -1.5f))
		assertEquals(66, LyricsStyle.areaHeight(5))
		assertEquals(40, LyricsStyle.areaHeight(3))
		assertEquals(92, LyricsStyle.areaHeight(7))
	}

	@Test
	fun `options are clamped to their ranges and steps`() {
		assertEquals(0, SpotifyLyricsOptions.normalizeOffset(0))
		assertEquals(2_000, SpotifyLyricsOptions.normalizeOffset(9_999))
		assertEquals(-2_000, SpotifyLyricsOptions.normalizeOffset(-9_999))
		assertEquals(150, SpotifyLyricsOptions.normalizeOffset(160))
		assertEquals(-150, SpotifyLyricsOptions.normalizeOffset(-140))
		assertEquals(5, SpotifyLyricsOptions.normalizeVisibleLines(5))
		assertEquals(3, SpotifyLyricsOptions.normalizeVisibleLines(0))
		assertEquals(7, SpotifyLyricsOptions.normalizeVisibleLines(40))
		assertEquals(5, SpotifyLyricsOptions.normalizeVisibleLines(6), "a tie keeps the smaller choice")
		assertEquals("+250 ms", SpotifyLyricsOptions.offsetText(250))
		assertEquals("-50 ms", SpotifyLyricsOptions.offsetText(-50))
		assertEquals("0 ms", SpotifyLyricsOptions.offsetText(0))
	}

	@Test
	fun `times read as m ss and h mm ss`() {
		assertEquals("0:00", formatTime(0))
		assertEquals("0:09", formatTime(9_999))
		assertEquals("3:33", formatTime(213_000))
		assertEquals("1:02:03", formatTime(3_723_000))
		assertEquals("0:00", formatTime(-5))
	}

	@Test
	fun `the editor sample is a valid invented song`() {
		val text = File("src/main/resources/assets/xclipsen/data/spotify-lyrics-sample.txt").readText()
		val lines = SpotifyLyricsSample.parseLines(text)
		assertTrue(lines.size in 10..NowPlayingParser.MAX_LINES)
		assertEquals(lines.sortedBy { it.atMs }, lines, "ascending times")
		assertTrue(lines.first().text.isEmpty(), "starts with intro dots")
		assertTrue(lines.any { it.text.isEmpty() && it !== lines.first() }, "has an instrumental gap")
		assertTrue(lines.last().atMs < SpotifyLyricsSample.DURATION_MS)
		assertTrue(SpotifyLyricsSample.snapshot.showsLyrics)
		assertEquals(30_000L, SpotifyLyricsSample.positionAt(SpotifyLyricsSample.DURATION_MS * 3 + 30_000L))
	}
}
