package de.xclipsen.ircbridge.spotify

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class SpotifyPauseTimerTest {
	private val fade = 300L

	@Test
	fun `playing shows the card undimmed`() {
		val timer = SpotifyPauseTimer()
		timer.update("a", playing = true, pausedAtMs = 0L, nowMs = 1_000L, fadeMs = fade)
		assertFalse(timer.paused)
		assertEquals(1f, timer.visibility(1_000L, fade))
		assertEquals(0f, timer.dimAmount(1_000L, fade))
	}

	@Test
	fun `a pause dims after a moment and hides after 30 seconds`() {
		val timer = SpotifyPauseTimer()
		val delay = SpotifyPauseTimer.DIM_DELAY_MS
		timer.update("a", playing = true, pausedAtMs = 0L, nowMs = 1_000L, fadeMs = fade)
		timer.update("a", playing = false, pausedAtMs = 0L, nowMs = 2_000L, fadeMs = fade)
		assertTrue(timer.paused)
		assertFalse(timer.showsPaused(2_000L + delay - 1L))
		assertEquals(0f, timer.dimAmount(2_000L + delay - 1L, fade))
		assertTrue(timer.showsPaused(2_000L + delay))
		assertEquals(1f, timer.dimAmount(2_000L + delay + fade, fade))
		assertEquals(1f, timer.visibility(31_999L, fade))
		assertEquals(1f, timer.visibility(32_000L, fade), "the fade-out starts at 30 s")
		val fading = timer.visibility(32_150L, fade)
		assertTrue(fading > 0f && fading < 1f)
		assertTrue(timer.isHidden(32_000L + fade, fade))
		// Later updates while paused keep the original pause time.
		timer.update("a", playing = false, pausedAtMs = 0L, nowMs = 40_000L, fadeMs = fade)
		assertTrue(timer.isHidden(40_000L, fade))
	}

	@Test
	fun `without animations the card hides exactly at 30 seconds`() {
		val timer = SpotifyPauseTimer()
		timer.update("a", playing = false, pausedAtMs = 0L, nowMs = 10_000L, fadeMs = 0L)
		assertEquals(0f, timer.dimAmount(10_000L, 0L))
		assertEquals(1f, timer.dimAmount(10_000L + SpotifyPauseTimer.DIM_DELAY_MS, 0L))
		assertFalse(timer.isHidden(39_999L, 0L))
		assertTrue(timer.isHidden(40_000L, 0L))
	}

	@Test
	fun `play after the hide fades the card back in, before it just undims`() {
		val hidden = SpotifyPauseTimer()
		hidden.update("a", playing = false, pausedAtMs = 0L, nowMs = 1L, fadeMs = fade)
		hidden.update("a", playing = true, pausedAtMs = 0L, nowMs = 60_000L, fadeMs = fade)
		assertFalse(hidden.paused)
		assertEquals(0f, hidden.visibility(60_000L, fade))
		assertEquals(1f, hidden.visibility(60_000L + fade, fade))
		assertEquals(1f, hidden.dimAmount(60_000L, fade))
		assertEquals(0f, hidden.dimAmount(60_000L + fade, fade))

		val brief = SpotifyPauseTimer()
		brief.update("a", playing = false, pausedAtMs = 0L, nowMs = 1_000L, fadeMs = fade)
		brief.update("a", playing = true, pausedAtMs = 0L, nowMs = 5_000L, fadeMs = fade)
		assertEquals(1f, brief.visibility(5_000L, fade), "never hidden, so no fade-in")
	}

	@Test
	fun `a song paused long before is hidden right away`() {
		val timer = SpotifyPauseTimer()
		timer.update("a", playing = false, pausedAtMs = 100_000L, nowMs = 200_000L, fadeMs = fade)
		assertEquals(100_000L, timer.pausedSinceMs)
		assertTrue(timer.isHidden(200_000L, fade))
		val future = SpotifyPauseTimer()
		future.update("a", playing = false, pausedAtMs = 900_000L, nowMs = 200_000L, fadeMs = fade)
		assertEquals(200_000L, future.pausedSinceMs, "a time stamp from the future is not trusted")
	}

	@Test
	fun `a new track starts fresh`() {
		val timer = SpotifyPauseTimer()
		timer.update("a", playing = false, pausedAtMs = 0L, nowMs = 1_000L, fadeMs = fade)
		assertTrue(timer.isHidden(50_000L, fade))
		timer.update("b", playing = false, pausedAtMs = 0L, nowMs = 50_000L, fadeMs = fade)
		assertEquals(50_000L, timer.pausedSinceMs)
		assertFalse(timer.isHidden(50_000L, fade))
		timer.update("c", playing = true, pausedAtMs = 0L, nowMs = 51_000L, fadeMs = fade)
		assertFalse(timer.paused)
		assertEquals(1f, timer.visibility(51_000L, fade))
		assertEquals(0f, timer.dimAmount(51_000L, fade))
	}

	@Test
	fun `a short pause while the next song loads never dims`() {
		val timer = SpotifyPauseTimer()
		timer.update("a", playing = true, pausedAtMs = 0L, nowMs = 1_000L, fadeMs = fade)
		// Spotifast: the next track, not playing yet while it loads.
		timer.update("b", playing = false, pausedAtMs = 5_000L, nowMs = 5_000L, fadeMs = fade)
		assertEquals(0f, timer.dimAmount(5_300L, fade))
		assertFalse(timer.showsPaused(5_300L))
		timer.update("b", playing = true, pausedAtMs = 0L, nowMs = 5_400L, fadeMs = fade)
		assertEquals(0f, timer.dimAmount(5_400L, fade), "no undim from a dim that never showed")
		assertEquals(1f, timer.visibility(5_400L, fade))

		// Resumed in the middle of the dim fade: the undim starts from there.
		timer.update("b", playing = false, pausedAtMs = 0L, nowMs = 10_000L, fadeMs = fade)
		val resumeAt = 10_000L + SpotifyPauseTimer.DIM_DELAY_MS + fade / 3
		val dimmed = timer.dimAmount(resumeAt, fade)
		assertTrue(dimmed > 0f && dimmed < 1f)
		timer.update("b", playing = true, pausedAtMs = 0L, nowMs = resumeAt, fadeMs = fade)
		assertEquals(dimmed, timer.dimAmount(resumeAt, fade), 1e-4f)
		assertEquals(0f, timer.dimAmount(resumeAt + fade, fade))
	}
}
