package de.xclipsen.ircbridge.spotify

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class NowPlayingParserTest {
	private val full = """
		{
		  "version": 1, "pid": 12345, "written_at_ms": 1766246400123,
		  "track": { "uri": "spotify:track:abc", "title": "Lichterkette", "artists": ["Mira Kale", "Ole Sand"], "album": "Nachtbus",
		             "duration_ms": 213000, "cover_file": "/tmp/cover.jpg", "cover_url": "https://i.scdn.co/image/x", "popularity": 7 },
		  "playback": { "playing": true, "position_ms": 12345, "position_at_ms": 1766246400100, "remote": false, "position_reliable": true },
		  "lyrics": { "state": "synced", "lines": [ { "at_ms": 0, "text": "" }, { "at_ms": 4200, "text": "First line" }, { "at_ms": 8600, "text": "Second" } ] },
		  "extra": { "ignored": true }
		}
	""".trimIndent()

	private fun parsed(json: String): NowPlayingParser.Parsed = assertIs<NowPlayingParser.Parsed>(NowPlayingParser.parse(json))

	private fun rejected(json: String): String = assertIs<NowPlayingParser.Rejected>(NowPlayingParser.parse(json)).reason

	private fun withLyrics(lines: String, state: String = "synced", reliable: Boolean = true): String = """
		{ "version": 1, "pid": 7, "track": { "title": "T", "artists": ["A"], "duration_ms": 60000 },
		  "playback": { "playing": true, "position_ms": 0, "position_at_ms": 0, "position_reliable": $reliable },
		  "lyrics": { "state": "$state", "lines": [ $lines ] } }
	""".trimIndent()

	@Test
	fun `parses the contract example and ignores unknown fields`() {
		val result = parsed(full)
		assertNull(result.warning)
		val snapshot = result.snapshot
		assertEquals(12345L, snapshot.pid)
		assertEquals(1766246400123L, snapshot.writtenAtMs)
		val track = assertNotNull(snapshot.track)
		assertEquals("spotify:track:abc", track.key)
		assertEquals("Lichterkette", track.title)
		assertEquals("Mira Kale, Ole Sand", track.artists)
		assertEquals("Nachtbus", track.album)
		assertEquals(213000L, track.durationMs)
		assertEquals("/tmp/cover.jpg", track.coverFile)
		assertTrue(snapshot.playback.playing)
		assertTrue(snapshot.playback.positionReliable)
		assertFalse(snapshot.playback.remote)
		assertEquals(LyricsState.SYNCED, snapshot.lyrics.state)
		assertEquals(listOf(LyricLine(0, ""), LyricLine(4200, "First line"), LyricLine(8600, "Second")), snapshot.lyrics.lines)
		assertTrue(snapshot.showsLyrics)
	}

	@Test
	fun `track may be null and optional track fields may be null`() {
		assertNull(parsed("""{ "version": 1, "pid": 3, "track": null }""").snapshot.track)
		val track = assertNotNull(parsed("""{ "version": 1, "pid": 3, "track": { "uri": null, "title": "X", "cover_file": null, "cover_url": null } }""").snapshot.track)
		assertNull(track.coverFile)
		assertEquals("X", track.title)
		assertTrue(track.key.startsWith("X"), "without a URI the key falls back to the metadata")
		val snapshot = parsed("""{ "version": 1, "pid": 3 }""").snapshot
		assertEquals(NowPlayingPlayback.STOPPED, snapshot.playback)
		assertEquals(LyricsState.NONE, snapshot.lyrics.state)
		// Spotifast without a track writes null playback and lyrics.
		val idle = parsed("""{ "version": 1, "pid": 3, "track": null, "playback": null, "lyrics": null }""")
		assertNull(idle.warning)
		assertEquals(NowPlayingPlayback.STOPPED, idle.snapshot.playback)
		assertEquals(NowPlayingLyrics.NONE, idle.snapshot.lyrics)
	}

	@Test
	fun `lyrics without lines are fine for none and loading`() {
		val track = """"track": { "uri": "spotify:track:x", "title": "X", "artists": [], "album": "", "duration_ms": 1000 }"""
		val playback = """"playback": { "playing": false, "position_ms": 0, "position_at_ms": 0, "remote": false, "position_reliable": true }"""
		for (state in listOf("none", "loading")) {
			val result = parsed("""{ "version": 1, "pid": 3, $track, $playback, "lyrics": { "state": "$state" } }""")
			assertNull(result.warning, state)
			assertEquals(LyricsState.of(state), result.snapshot.lyrics.state)
			assertTrue(result.snapshot.lyrics.lines.isEmpty())
			assertFalse(result.snapshot.showsLyrics)
		}
	}

	@Test
	fun `rejects other versions, broken JSON and files without a pid`() {
		assertEquals("unsupported version 2", rejected("""{ "version": 2, "pid": 3 }"""))
		assertEquals("missing version", rejected("""{ "pid": 3 }"""))
		assertEquals("missing pid", rejected("""{ "version": 1 }"""))
		assertEquals("missing pid", rejected("""{ "version": 1, "pid": "12" }"""))
		assertEquals("invalid JSON", rejected("""{ "version": 1, """))
		assertEquals("not a JSON object", rejected("""[1, 2]"""))
		assertEquals("invalid JSON", rejected("[".repeat(10_000)))
	}

	@Test
	fun `texts lose control characters, formatting codes and extra whitespace`() {
		assertEquals("Red Text", NowPlayingParser.sanitizeText("§cRed §lText§"))
		assertEquals("a b c", NowPlayingParser.sanitizeText("  a\tb\n\r c \u0000"))
		assertEquals("ab", NowPlayingParser.sanitizeText("a‮b​"))
		assertEquals("x y", NowPlayingParser.sanitizeText("x y"))
		assertEquals("emoji 🎵 ok", NowPlayingParser.sanitizeText("emoji 🎵 ok"))
		assertEquals("lone", NowPlayingParser.sanitizeText("lo\uD83Cne\uDFB5"))
	}

	@Test
	fun `texts are cut to the limit without splitting a surrogate pair`() {
		assertEquals(NowPlayingParser.MAX_TEXT_LENGTH, NowPlayingParser.sanitizeText("x".repeat(1_000)).length)
		val cut = NowPlayingParser.sanitizeText("abcd🎵", maxLength = 5)
		assertEquals("abcd", cut)
		val title = parsed("""{ "version": 1, "pid": 1, "track": { "title": "${"t".repeat(500)}" } }""").snapshot.track?.title
		assertEquals(NowPlayingParser.MAX_TEXT_LENGTH, title?.length)
	}

	@Test
	fun `lyrics are capped, gaps merged and an unordered set refused`() {
		val many = (0 until 500).joinToString(",") { """{ "at_ms": ${it * 100}, "text": "line $it" }""" }
		val capped = parsed(withLyrics(many))
		assertEquals(NowPlayingParser.MAX_LINES, capped.snapshot.lyrics.lines.size)
		assertEquals("lyrics cut to 400 lines", capped.warning)

		val gaps = parsed(withLyrics("""{ "at_ms": 0, "text": "" }, { "at_ms": 10, "text": " " }, { "at_ms": 20, "text": "Hi" }"""))
		assertEquals(listOf(LyricLine(0, ""), LyricLine(20, "Hi")), gaps.snapshot.lyrics.lines)

		val unordered = parsed(withLyrics("""{ "at_ms": 500, "text": "b" }, { "at_ms": 100, "text": "a" }"""))
		assertEquals(LyricsState.NONE, unordered.snapshot.lyrics.state)
		assertTrue(unordered.snapshot.lyrics.lines.isEmpty())
		assertEquals("lyrics not in time order", unordered.warning)

		val equalTimes = parsed(withLyrics("""{ "at_ms": 100, "text": "a" }, { "at_ms": 100, "text": "b" }"""))
		assertEquals(2, equalTimes.snapshot.lyrics.lines.size)

		val malformed = parsed(withLyrics("""{ "text": "no time" }, "nonsense", { "at_ms": -5, "text": "negative" }, { "at_ms": 10, "text": "ok" }"""))
		assertEquals(listOf(LyricLine(10, "ok")), malformed.snapshot.lyrics.lines)
		assertEquals("malformed lyric lines skipped", malformed.warning)
	}

	@Test
	fun `compact card unless synced lines with words follow a reliable position`() {
		val line = """{ "at_ms": 0, "text": "Words" }"""
		assertTrue(parsed(withLyrics(line)).snapshot.showsLyrics)
		assertFalse(parsed(withLyrics(line, state = "loading")).snapshot.showsLyrics)
		assertFalse(parsed(withLyrics(line, state = "none")).snapshot.showsLyrics)
		assertFalse(parsed(withLyrics(line, state = "karaoke")).snapshot.showsLyrics)
		assertFalse(parsed(withLyrics(line, reliable = false)).snapshot.showsLyrics)
		assertFalse(parsed(withLyrics("""{ "at_ms": 0, "text": "" }""")).snapshot.showsLyrics, "only gaps")
		assertFalse(parsed(withLyrics("")).snapshot.showsLyrics, "no lines")
		val noReliableField = """{ "version": 1, "pid": 7, "track": { "title": "T" }, "playback": { "playing": true },
			"lyrics": { "state": "synced", "lines": [ $line ] } }"""
		assertFalse(parsed(noReliableField).snapshot.showsLyrics, "a missing position_reliable counts as unreliable")
	}

	@Test
	fun `position is interpolated while playing and clamped to the track`() {
		val playing = NowPlayingPlayback(playing = true, positionMs = 10_000, positionAtMs = 1_000, remote = false, positionReliable = true)
		assertEquals(10_000L, playing.positionAt(1_000, 60_000))
		assertEquals(12_500L, playing.positionAt(3_500, 60_000))
		assertEquals(60_000L, playing.positionAt(500_000, 60_000))
		assertEquals(10_000L, playing.positionAt(500, 60_000), "a timestamp in the future adds nothing")
		assertEquals(509_000L, playing.positionAt(500_000, 0), "without a duration there is no upper bound")
		val paused = playing.copy(playing = false)
		assertEquals(10_000L, paused.positionAt(9_999_999, 60_000))
		assertEquals(0L, playing.copy(positionMs = -50).positionAt(1_000, 60_000))
		assertEquals(10_000L, playing.copy(positionAtMs = 0).positionAt(500_000, 60_000), "an unknown time stamp is not extrapolated")
	}

	@Test
	fun `a missing position time falls back to the write time`() {
		fun playback(written: String, positionAt: String) = parsed(
			"""{ "version": 1, "pid": 3, $written "track": { "title": "T", "duration_ms": 60000 },
			  "playback": { "playing": true, "position_ms": 5000, $positionAt "position_reliable": true } }""",
		).snapshot.playback
		assertEquals(2_000L, playback(""""written_at_ms": 1000,""", """"position_at_ms": 2000,""").positionAtMs)
		val fromWrite = playback(""""written_at_ms": 1000,""", "")
		assertEquals(1_000L, fromWrite.positionAtMs)
		assertEquals(8_000L, fromWrite.positionAt(4_000, 60_000))
		val unknown = playback("", "")
		assertEquals(0L, unknown.positionAtMs)
		assertEquals(5_000L, unknown.positionAt(1_766_246_400_000, 60_000), "no time stamp at all: the reported position stays")
	}
}
